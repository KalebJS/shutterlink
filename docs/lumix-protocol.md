# LUMIX Wi-Fi protocol notes used by Shutterlink

These notes summarize the GX85/GX80-compatible behaviour implemented in Shutterlink 2.0. The protocol is undocumented by Panasonic and reverse-engineered by the community. Shutterlink is not affiliated with Panasonic.

Primary references:

- [laurentmmeyer/lumix-gx80](https://github.com/laurentmmeyer/lumix-gx80) and the write-up [“Pulling Photos and Videos off a Panasonic GX80 over WiFi”](https://meyer-laurent.com/pulling-photos-videos-panasonic-gx80-wifi)
- [abichinger/pylumix](https://github.com/abichinger/pylumix)
- [SahajJain01/lumix-local](https://github.com/SahajJain01/lumix-local) — especially `PROTOCOL.md`
- [sapoepsilon/lumix-remote](https://github.com/sapoepsilon/lumix-remote)
- [libgphoto2 issue #409](https://github.com/gphoto/libgphoto2/issues/409)

Implementation is original; where reference repositories have no explicit license, only documented protocol facts were used. Tests use synthetic fixtures.

## Endpoints

| Port | Protocol | Purpose |
|---|---|---|
| 80 | HTTP GET | `cam.cgi` control API |
| 60606 | HTTP/SOAP | UPnP MediaServer device description and ContentDirectory |
| 50001 | HTTP | Thumbnails, previews and original files referenced by DIDL `<res>` |
| 1900 | SSDP | Discovery of the camera MediaServer; advertising the phone as a receiver for live transfer |
| 49152 | HTTP | Phone-side control endpoint for live transfer (descriptor, SOAP control) |
| 49153 | HTTP | Phone-side media upload endpoint for live transfer |

Direct camera Wi-Fi (camera access point) usually uses `192.168.54.1`. When the camera joins a home network it gets a DHCP address and SSDP or manual entry is needed.

## `cam.cgi`

`GET http://<camera>/cam.cgi?mode=<mode>[&type=<type>][&value=<v>][&value2=<v2>]`

Replies are either XML (`<camrply><result>…</result><state>…</state></camrply>`) or CSV (`ok,<name>,remote,…`).

### Pairing / session

- `mode=accctrl&type=req_acc&value=<UUID>&value2=<app name>` requests access. Shutterlink persists a UUID shaped like the Image App's.
- A reply ending in `ok_under_research` means the camera is showing a confirmation prompt. Poll `getstate` until it succeeds (Shutterlink waits up to ~95 s), then send `req_acc` again.
- `mode=setsetting&type=device_name&value=Shutterlink` labels the controller.
- Only one controller is accepted. `err_already_connected` means another app (usually Image App) owns the slot.
- `mode=getstate` is the keepalive. Shutterlink polls it about once a second and treats repeated failures/`err_reject` as a lost connection.
- `mode=camcmd&value=playmode` switches to playback mode, required for DLNA browsing.
- `mode=camcmd&value=recmode`, `capture`, `capture_cancel` are used by the remote shutter.
- Useful result codes observed by the community: `err_already_connected`, `err_busy`, `err_reject`, `err_user_refused`, `err_unsuitable_app`, `err_others_requesting`, `err_non_support`.

All `cam.cgi` and ContentDirectory requests are serialized in `LumixClient` (one control request in flight); `err_busy` is retried with a short delay.

### ContentDirectory

- Device description: `/Server0/ddd`, `/Lumix/Server0/ddd`, or the path from the SSDP `LOCATION` header (for GX80 often `/<MAC>/Server0/ddd`). The descriptor identifies the real `controlURL`.
- Default control URL: `/Server0/CDS_control`; observed variant `/Lumix/Server0/CDS_control`.
- SOAP `Browse`, `ObjectID=0`, `BrowseDirectChildren`, `Filter=*`.
- Namespace order in `<u:Browse>` matters: `xmlns:u` must be declared before `xmlns:pana`, or some bodies answer “UPnP 401 Invalid Action”.
- Shutterlink sends `<pana:X_FromCP>LumixLink2.0</pana:X_FromCP>`; the vendor tag is needed to expose RAW resources.
- `TotalMatches` is the card count; `NumberReturned`/returned items may be less than `RequestedCount` (observed camera cap: 50). Shutterlink loops for the remainder until the requested window is filled or the camera repeats/stops.

### DIDL resources

Items have a `<dc:title>` and multiple `<res>` elements. `protocolInfo` carries `PANASONIC.COM_PN`:

| PN | Role |
|---|---|
| `CAM_TN` | thumbnail (e.g. `DT….JPG`) |
| `CAM_LRGTN` | large preview (e.g. `DL….JPG`) |
| `CAM_ORG` | JPEG original |
| `CAM_RAW_JPG` | JPEG half of RAW+JPEG |
| `CAM_RAW` | RAW/RW2 original |
| `CAM_AVC_*` / `video/*` | MP4 video |

Some RAW entries use `application/octet-stream`; RW2/RAW filenames end in `.RW2`/`.RAW`. Shutterlink selects the primary original by role (JPEG first, then video, then RAW), not by rewriting `DT…` to `DO…`. This handles RAW-only cards and MP4 without relying on a 404 fallback.

### Capture dates

The DLNA catalog has no usable date field.

- JPEG/RW2: EXIF `DateTimeOriginal` (0x9003), fallback `DateTime` (0x0132).
- MP4/MOV: `moov/mvhd` creation time. Panasonic writes **camera-local wall-clock** into the field the QuickTime spec describes as UTC; Shutterlink interprets the value as local time, matching the camera's JPEG dates.
- File serving responses also carry `X-REC_DATE_TIME` (`YYYY-MM-DDTHH:mm:ss`). It is a good JPEG fallback but unreliable for videos.
- Final fallback: download time.

### File downloads

- Files are served from port 50001 using the path of the DIDL `<res>` URL.
- Responses expose `X-FILE_SIZE` even with chunked transfer encoding.
- Range requests return `206` with `Content-Range`; Shutterlink resumes `.part` files, validates that the range starts exactly where the local file stopped, and restarts from zero if the camera answers `200` instead.
- Redirects are never followed.
- JPEG originals may have trailing `FF` padding after the EOI marker; validation allows this. RW2 has an `IIU\0` TIFF header variant; standard TIFF (`II*\0` / `MM\0*`) is also accepted. MP4 starts with an ISO BMFF `ftyp` box.
- Files are only published to MediaStore / queued for Immich after complete size and signature validation.
- The camera's embedded server is fragile: Shutterlink serializes media transfers (one at a time) with bounded retries and backoff.

## Live transfer (camera → phone)

Shutterlink advertises itself as a DLNA MediaServer (`Shutterlink`, model `LUMIX_UP_SERVER_SMP`) over SSDP and runs HTTP listeners on 49152/49153.

1. Camera calls the phone's control endpoint; SOAP action `X_GetDLNAUploadProfiles` returns `JPEG_LRG`.
2. `CreateObject` carries a `<dc:title>`; Shutterlink replies with a DIDL item whose `importUri` points at `http://<phone>:49153/MEDIA-027-i-1`.
3. Camera sends the JPEG to port 49153 (`PUT`, with `Expect: 100-continue`; body may be chunked or Content-Length framed).
4. Shutterlink writes to a `.part` file, validates the JPEG, publishes it to `DCIM/Shutterlink`, records it in the library/upload queue, responds, and deletes the part file.

Receiving runs in a `connectedDevice` foreground service so the listener survives backgrounding. The receiver requires local-network access on Android 17.

## Android networking notes

- Android 17 (API 37) blocks local network sockets for apps targeting 37 unless `ACCESS_LOCAL_NETWORK` is granted at runtime. It covers raw UDP/TCP, multicast/SSDP, and HTTP to local addresses.
- Camera session sockets are bound to the Wi-Fi transport network where possible so cellular data does not take control traffic.
- Live transfer needs `CHANGE_WIFI_MULTICAST_STATE` (also a prerequisite for the `connectedDevice` foreground service type) and a `MulticastLock`.
- `usesCleartextTraffic` is enabled because the camera only speaks HTTP and Immich may be self-hosted on a LAN; the Immich client separately rejects plain HTTP for non-private hosts.

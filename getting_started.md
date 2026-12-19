# Getting Started with Shutterlink 2.0

Shutterlink uses the same Wi-Fi connection style as Panasonic's Image App, but is tuned for the **LUMIX GX85 / GX80**. The camera saves its Wi-Fi settings, so after the first setup you can normally use **Select a Destination from History** on the camera.

## 1. Browse photos on the GX85/GX80

1. On the camera open **Wi-Fi → New Connection → Remote Shooting & View**.
2. The camera creates its own Wi-Fi network. On the phone, join that network from system Wi-Fi settings. If Android asks whether to stay connected despite no internet, choose **Stay connected**.
3. Open Shutterlink. On **Home**, tap **Wi-Fi settings** if you need to jump to the network picker.
4. Tap **Connect**. On Android 17, allow **Local network** access when prompted. This is required for Shutterlink to talk to the camera on your Wi-Fi.
5. If the camera screen shows a connection prompt, press **Yes/Set** on the camera. Shutterlink shows **“Accept on your GX85”** and continues by itself once you accept. Keep the camera awake.
6. When the Home card says **Connected**, tap **Open gallery**.

### Gallery

- The newest 21 items appear first. Wait for the progress indicator on the first load.
- Tap **Older** to go to the next older page, and **Newer** to come back. The buttons disable at the beginning and end of the card.
- Tap a thumbnail to open the preview. The preview uses the camera's large preview resource without downloading the full original.
- Tap **Download** to stream the original into Shutterlink staging, validate it, and save it to **DCIM/Shutterlink** with the real capture date. Videos are saved to the same folder. Open it from the snackbar if your gallery app can display it.
- **Refresh** re-reads the card count and jumps back to the newest page. **X** disconnects.

### Remote shutter

While connected, press **volume up or volume down** to release the camera shutter. Shutterlink shows a toast. Refresh the gallery afterwards to see the new photo. (Volume keys behave normally when no camera is connected.)

### If connection fails

- Confirm the phone is on the camera's Wi-Fi network, not mobile data or home Wi-Fi.
- Close Panasonic Image App on any phone/tablet; only one controller can own a LUMIX camera at a time.
- Make sure the GX85 is still in **Remote Shooting & View** and has not gone to sleep.
- If the camera accepted the connection but discovery still finds nothing, tap **Connect by IP instead**. In direct camera Wi-Fi mode the usual address is `192.168.54.1`. If the camera is joined to your home Wi-Fi, use the address your router assigned to it.
- On Android 17, check **Settings → Apps → Shutterlink → Permissions → Nearby devices / Local network** and allow it.

## 2. Live transfer (send photos while shooting)

1. On the GX85/GX80 open **Wi-Fi → New Connection → Send Images While Recording**.
2. Choose **Smartphone** as the destination and **Direct** as the connection method.
3. Choose **Manual Connection** and join the camera's Wi-Fi network from the phone.
4. In Shutterlink's **Home** tab, find **Live transfer** and tap **Start listening**. Allow Local network access and notifications. The ongoing notification keeps receiving alive when you leave the app.
5. On the camera, choose **Shutterlink** as the destination and confirm the image size/quality settings.
6. Take a photo. The camera sends it to Shutterlink; it appears in **DCIM/Shutterlink** and the Live card shows the last received filename and count.
7. Tap **Stop listening** (or use **Stop** on the notification) when finished.

## 3. Import new photos into Immich

Immich is optional. Shutterlink never uploads unless you configure it.

1. In Immich's web UI create an API key with **`asset.upload`** and **`user.read`** permissions and copy it.
2. In Shutterlink open **Settings → Immich**.
3. Enter the server URL — for example `https://immich.example.com` or, on your LAN, `http://192.168.1.20:2283`. You may paste the URL with or without `/api`.
4. Paste the API key and tap **Test & save connection**. The key is stored encrypted with Android Keystore.
5. Connect to the camera as described above and open **Gallery**.
6. Tap **Import new**. Shutterlink scans the camera card, skips items already in Immich, and downloads unseen originals newest-first into private staging storage while you remain on camera Wi-Fi. You can leave the screen; import runs in a foreground service with a progress notification.
7. When you finish and the phone reconnects to Wi-Fi with internet, Shutterlink uploads the staged originals to your Immich **timeline**. The camera hotspot is never treated as an upload network.

Notes:

- Staged originals stay in app-private storage until Immich returns `created` or `duplicate`; they are then removed. Turn on **Keep imported originals in the gallery** if you also want copies in `DCIM/Shutterlink`.
- By default, photos you download manually or receive via Live transfer are also queued for Immich when auto-upload is enabled. Turn off **Auto-upload downloads and live transfers** in Settings if you only want the manual **Import new** button to upload.
- If you are on camera Wi-Fi with no route to Immich, the Home/Immich cards show a waiting count. Nothing is lost; uploads resume on home Wi-Fi.
- If your home Wi-Fi is marked metered by Android, turn off **Upload only on Wi-Fi with internet** so any validated internet connection is accepted.
- If the API key is rejected, items pause with an “API key rejected” message. Fix the key in Settings and tap **Retry pending uploads**.

## Immich statuses

- **Waiting** — queued; will upload on a validated internet connection.
- **In Immich** — uploaded or detected as a duplicate.
- **Needs attention** — Immich rejected the API key; fix it in Settings.
- **Failed** — the server rejected that file (for example an unsupported format). The staged file is kept; **Retry pending uploads** requeues it.
- **Interrupted** — import stopped mid-way. Partial camera downloads stay in staging for Range resume; reconnect to the camera and use **Retry pending uploads** for items that already have a complete local or staged copy, or run **Import new** again.

# Shutterlink 2.0

An open-source, local-first Android app for moving photos and videos off **Panasonic LUMIX** cameras over Wi-Fi. This rewrite is built and tuned for the **LUMIX GX85 / GX80**, which is the primary target and test workflow. Other Image App-capable LUMIX bodies using the same `cam.cgi` + DLNA protocol can work too, but GX85/GX80 behaviour comes first.

Shutterlink is not affiliated with Panasonic in any way.

## What is new in 2.0

- **Fixed the blank gallery.** Every camera operation now has real loading, waiting-for-prompt, empty, and error-with-retry states. The gallery never turns into an empty grid with dead Newer/Older buttons.
- **Fixed paging.** Page 0 is the newest 21 items, Older/Newer move exactly one page, and the controls disable at both ends. Small cards (0, 1, 20, 21 items) no longer send negative indexes.
- **Thumbnails are no longer wiped on `onStop()`.** Previews and thumbnails live in a managed disk + memory cache and survive backgrounding, opening the viewer, and rotation. The camera session lives in an application-scoped repository, so rotation does not kill it.
- **GX85/GX80-aware protocol parsing.** Resources are chosen by their Panasonic role (`CAM_TN`, `CAM_LRGTN`, `CAM_ORG`, `CAM_RAW_JPG`, `CAM_RAW`, video) instead of brittle filename rewriting. RAW-only, RAW+JPEG, and MP4 items are understood.
- **Real capture dates.** Dates are read from JPEG/RW2 EXIF, MP4 `mvhd` (Panasonic's local-wall-clock quirk), and the `X-REC_DATE_TIME` header fallback. They are stored in the app library and sent to Immich. Best-effort `DATE_TAKEN`/`DATE_MODIFIED` values are also written to MediaStore; Android may derive gallery dates from the file's EXIF instead.
- **Resumable, validated downloads.** Transfers stream to a staging file, resume with HTTP Range, verify `X-FILE_SIZE` / `Content-Length` / `Content-Range`, reject redirects, and validate JPEG (including Panasonic's trailing `FF` padding), RW2/RAW, and MP4 signatures before publishing.
- **Material 3 Compose UI targeting Android 17.** Edge-to-edge, dynamic colour, dark theme, adaptive bottom navigation / navigation rail, and an explicit Android 17 `ACCESS_LOCAL_NETWORK` permission flow.
- **GX85-friendly Wi-Fi routing.** Camera sockets are bound to the Wi-Fi transport network so mobile data does not steal local requests; the default direct-AP address `192.168.54.1` is a fallback when SSDP finds nothing, and manual IP entry is available.
- **Live transfer keeps working in the background.** Receiving from the camera runs in a `connectedDevice` foreground service with a progress notification and Stop action.
- **Optional Immich v3 import.** “Import new” scans the card once, downloads unseen media into private staging on camera Wi-Fi, and uploads to your Immich timeline later when the phone is on Wi-Fi with internet. Camera hotspot traffic is never counted as upload connectivity.

## Features

- Browse the camera card newest-first with thumbnails, 21 items per page, and explicit paging.
- Preview photos/videos and download the original to `DCIM/Shutterlink`; Shutterlink records the capture date and sends it to Immich.
- Remote shutter: press volume up or volume down while connected.
- Live transfer: receive photos as you shoot them; files go to `DCIM/Shutterlink` and are queued for Immich when configured.
- Immich (v3 API):
  - Server URL + API key, tested with `/api/server/ping`, `/api/server/version`, and `/api/users/me`.
  - Timeline-only uploads use `POST /api/assets` with `x-api-key`, SHA-1 deduplication via `x-immich-checksum`, and v3 multipart fields (`assetData`, `filename`, `fileCreatedAt`, `fileModifiedAt`).
  - Uploads run through WorkManager, default to validated Wi-Fi with internet, retry with backoff, and survive app restarts.
  - Pending originals are kept in `filesDir/staging`, not evictable cache, and deleted after Immich returns `created` or `duplicate`.
  - Optional auto-upload for manual downloads and live transfers; optional “keep imported originals in gallery”.

## GX85 quick start

1. On the GX85/GX80: **Wi-Fi → New Connection → Remote Shooting & View**.
2. On the phone: join the camera's Wi-Fi network, then open Shutterlink.
3. Tap **Connect**. On Android 17, allow **Local network** access when asked.
4. If the GX85 shows **“Accept the connection prompt”**, press **Yes/Set** on the camera. Keep the camera awake; Shutterlink continues automatically.
5. Open **Gallery**, then use **Older** / **Newer** to move through pages. Tap a thumbnail for preview and **Download**.

No Wi-Fi network appears or SSDP finds nothing? Use **Connect by IP instead** and enter `192.168.54.1` in direct camera Wi-Fi mode, or the camera's DHCP address on home Wi-Fi.

For Live transfer, choose **Wi-Fi → Send Images While Recording → Smartphone → Direct → Manual Connection** on the camera, start listening in Shutterlink, and choose **Shutterlink** on the camera screen. See [getting_started.md](getting_started.md) for the full walkthrough.

## Immich setup

Open **Settings → Immich**:

1. Enter the server URL, e.g. `https://immich.example.com` or `http://192.168.1.20:2283`. `/api` is optional. HTTP is allowed only for private/LAN/localhost addresses; public servers must use HTTPS.
2. Paste an Immich v3 API key with `asset.upload` and `user.read` permissions.
3. Tap **Test & save connection**. The key is encrypted with Android Keystore and app backups are disabled.

Then connect to the GX85, open **Gallery**, and tap **Import new**:

- Shutterlink scans the card metadata and skips anything already uploaded/duplicate.
- Unseen originals download (newest first) into private staging with Range resume and signature checks. Nothing is uploaded while on the camera hotspot.
- When the phone joins Wi-Fi with validated internet, WorkManager uploads the queue to the Immich timeline. Duplicates reported by Immich still count as success and staged originals are removed.
- If Wi-Fi uploads are disabled in Settings, a validated internet connection of any type is accepted.

If Immich rejects the API key, the queue pauses in `AUTH_REQUIRED`; fix the key and tap **Retry pending uploads**. The Settings screen also shows waiting, failed, interrupted, and completed counts plus staging usage.

## Build and test

Requirements:

- JDK 17
- Android SDK with platform **37.2** (`compileSdk 37.2`, `targetSdk 37`, `minSdk 33`)
- The included Gradle wrapper (Gradle 9.7.1, AGP 9.5.3, Kotlin 2.4.21, Compose BOM 2026.12.00)

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:koverVerifyDebug
./gradlew :app:lintDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

### Coverage gate

Kover enforces a **90% line-coverage floor** on the pure JVM-testable core: LUMIX client/protocol/date parser/transfer validation, Immich client, live HTTP codec, and live SOAP protocol. Current core coverage is **91.6%** across 55 unit tests. The report is written to `app/build/reports/kover/htmlDebug/index.html` (and `reportDebug.xml`).

Android UI, foreground services, MediaStore, SQLite, and socket servers are not counted by the JVM coverage gate; they are exercised by the emulator smoke flow described below and by lint/build checks.

Unit tests cover:

- DLNA/SOAP/CAM reply parsing, DIDL resource roles, and page-window math for 0/1/20/21/22/100/132 items.
- EXIF and MP4 `mvhd` capture-date parsing, including Panasonic's local-time behaviour.
- JPEG padding, RAW/TIFF, and MP4 signature validation.
- Range resume, ignored Range restart, malformed `Content-Range`, redirects, retries, and size changes against a real local HTTP server (MockWebServer).
- Immich URL policy, v3 multipart upload, checksum header, duplicate/auth/permanent/transient responses.
- Live-transfer HTTP head and chunked body decoding, split writes, trailers, truncation, size limits, SOAP action/title parsing, peer policy, and receiver XML.

See [docs/lumix-protocol.md](docs/lumix-protocol.md) for the protocol notes this implementation follows.

## Development checks and releases

Developer tooling is pinned in `pyproject.toml` / `uv.lock` (Commitizen 4.20.1, pre-commit 4.7.0).

```bash
uv sync                                      # install dev tools in .venv (or brew install commitizen pre-commit)
uv run pre-commit install --install-hooks    # pre-commit hooks
uv run pre-commit install --hook-type commit-msg
uv run pre-commit run --all-files
```

Pre-commit hooks:

- trailing whitespace, end-of-file, YAML/TOML/JSON syntax, merge conflicts, case conflicts, large files, private keys, line endings
- Commitizen `commitizen` hook on `commit-msg` to enforce Conventional Commits
- Gradle unit tests + Kover coverage gate (runs when app/build files change)
- Android lint (debug) (runs when app/build files change)

`scripts/precommit-gradle.sh` picks JDK 17 automatically on macOS when `JAVA_HOME` is unset.

### Version bumps with Commitizen

Version metadata lives in `pyproject.toml` (`[tool.commitizen]`) and `app/build.gradle.kts` (`val appVersionName`). `versionCode` is derived from the semantic version, so every bump is monotonic for Android installs.

```bash
uv run cz bump --dry-run     # preview next version/changelog
uv run cz bump               # updates appVersionName, CHANGELOG.md, commits and tags vX.Y.Z
git push --follow-tags       # push the release commit and annotated tags
```

`cz bump` creates a `chore(release): vX.Y.Z` commit, runs the pre-commit and commit-msg hooks, and tags it as `vX.Y.Z`. Use Conventional Commit messages (`feat:`, `fix:`, `chore:`, etc.); `feat` bumps minor, `fix`/`perf` bump patch, and `BREAKING CHANGE` bumps major. The initial release baseline is tag `v2.0.0`.

## Project layout

```text
app/src/main/java/net/cheeseverse/shutterlink/
  data/camera/      LUMIX protocol, HTTP client, discovery, capture-date parser, session repository
  data/live/        Live transfer DLNA/HTTP receiver and controller
  data/media/       Staging store, MediaStore publisher, remote image cache
  data/library/     SQLite media/upload queue and repository
  data/immich/      Immich v3 client, upload worker, import controller
  data/transfer/    Download/import staging workflow
  data/settings/    Preferences + Android Keystore secret store
  service/          Live transfer and camera import foreground services
  ui/               Material 3 Compose screens, view models, theme
```

Important state ownership:

- **Camera session:** `CameraRepository` (application-scoped, keeps the keepalive and serialized control channel).
- **Live receive:** `LiveTransferService` → `LiveTransferController` → `LiveTransferServer`.
- **Import:** `CameraImportService` → `ImportController` → `MediaTransferManager`.
- **Durable media and upload state:** `media_assets` SQLite table exposed through `MediaRepository`.
- **Pending uploads:** `ImmichUploadWorker` draining `QUEUED` rows with WorkManager.
- **Configuration and secrets:** `SettingsRepository` + Keystore-backed `SecretStore`.

## Known limitations

- Live view / remote shooting settings are not part of this release; remote shutter (volume keys) is supported.
- AVCHD clips are not exposed by the camera's DLNA server; only MP4 video appears.
- For RAW+JPEG items, the JPEG original is the primary; RAW-only items are supported and saved as `.RW2` when the camera exposes them. Immich support for RAW formats depends on your Immich server.
- Immich albums, shared links, and browsing your Immich timeline are out of scope; uploads go to the timeline only.
- Immich support targets **Immich v3**. Older v2 servers require an adapter.
- Uploads require the app process/WorkManager to run. WorkManager is constrained to unmetered Wi-Fi by default; if your home Wi-Fi is metered, turn off “Upload only on Wi-Fi with internet” in Settings.
- The protocol implementation is covered by unit tests and local HTTP fixtures, but final GX85/GX80 hardware validation needs a real camera and Immich server.

## Protocol references and credits

Protocol facts were gathered from these open projects and discussions (no third-party code or fixtures were copied):

- [laurentmmeyer/lumix-gx80](https://github.com/laurentmmeyer/lumix-gx80) — capture dates from EXIF/MP4, `X-REC_DATE_TIME`, the handshake prompt, and the GX80 download pipeline.
- [abichinger/pylumix](https://github.com/abichinger/pylumix) — `cam.cgi` + Browse flow, `X_FromCP=LumixLink2.0`, capture/sd-access behaviour.
- [SahajJain01/lumix-local](https://github.com/SahajJain01/lumix-local) — GX80 PROTOCOL.md: DLNA resource roles, RAW handling, Range/size validation, JPEG padding, Android foreground-service precedent.
- [sapoepsilon/lumix-remote](https://github.com/sapoepsilon/lumix-remote) — SSDP discovery, error codes, single-controller sequencing.
- [libgphoto2 issue #409](https://github.com/gphoto/libgphoto2/issues/409) — original community reverse-engineering thread.
- [Immich v3.0.2 OpenAPI](https://raw.githubusercontent.com/immich-app/immich/v3.0.2/open-api/immich-openapi-specs.json) — upload contract.

## License

See [LICENSE](LICENSE).

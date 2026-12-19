<p align="center">
  <img src="docs/assets/banner.png" alt="Shutterlink — Panasonic LUMIX photos and video over Wi-Fi for Android" width="100%">
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-F5BD48?style=flat-square" alt="License: GPL-3.0"></a>
  <img src="https://img.shields.io/badge/Kotlin-2.4.21-4FD8D2?style=flat-square&logo=kotlin&logoColor=0A1010" alt="Kotlin 2.4.21">
  <img src="https://img.shields.io/badge/Android-13%2B%20%C2%B7%20target%2037-7EE2A8?style=flat-square&logo=android&logoColor=0A1010" alt="Android 13+ · target Android 17">
  <img src="https://img.shields.io/badge/LUMIX-GX85%20%2F%20GX80-F5BD48?style=flat-square" alt="Built for LUMIX GX85 / GX80">
  <img src="https://img.shields.io/badge/Immich-v3-2C4F4B?style=flat-square" alt="Immich v3 timeline uploads">
</p>

# Shutterlink

A local-first Android app for moving photos and videos off **Panasonic LUMIX** cameras over Wi-Fi, built and tuned for the **LUMIX GX85 / GX80**. Shutterlink is not affiliated with Panasonic in any way.

<p align="center">
  <img src="docs/screenshots/gallery.png" alt="Shutterlink camera roll connected to a LUMIX GX85: thumbnail grid of photos and a video, an Import new to Immich card, and page controls" width="380">
</p>

<p align="center"><em>Connected camera roll: browse the card newest-first, preview originals, and send unseen shots to Immich.</em></p>

## What it does

- **Browse the camera card over Wi-Fi** — newest-first thumbnails, 21 items per page, explicit Older / Newer paging, and a real preview before downloading.
- **Download originals to `DCIM/Shutterlink`** — streamed and resumable downloads with size and file-signature validation, so partial files never reach your gallery.
- **Receive photos live while shooting** — Shutterlink advertises itself to the GX85/GX80 and receives JPEGs in the background with a progress notification.
- **Remote shutter** — press volume up or volume down while connected to release the camera shutter.
- **Optional Immich v3 timeline import** — download unseen originals into private staging on camera Wi-Fi, then upload them to Immich when the phone is back on Wi-Fi with internet.
- **Android 17 ready** — Material 3 Compose UI, edge-to-edge layout, dark theme, adaptive navigation, and the runtime local-network permission flow.

## What’s new in 2.0

- **Fixed the blank gallery** with real loading, waiting-for-prompt, empty, and error-with-retry states.
- **Fixed paging** so page 0 is the newest 21 items, Older/Newer move exactly one page, and controls disable at both ends.
- **Thumbnails survive `onStop()` and rotation** in a managed disk + memory cache; the camera session lives in an application-scoped repository.
- **GX85/GX80-aware protocol parsing** by Panasonic resource role (`CAM_TN`, `CAM_LRGTN`, `CAM_ORG`, `CAM_RAW_JPG`, `CAM_RAW`, video), including RAW-only, RAW+JPEG, and MP4 items.
- **Real capture dates** from JPEG/RW2 EXIF, MP4 `mvhd` (interpreted as camera-local wall clock), and the `X-REC_DATE_TIME` fallback.
- **Resumable, validated transfers** with HTTP Range, size checks, redirect rejection, and JPEG/RW2/MP4 signature validation before publishing.
- **GX85-friendly Wi-Fi routing** with camera sockets bound to the Wi-Fi transport network, `192.168.54.1` fallback, and manual IP entry.
- **Background live transfer** in a `connectedDevice` foreground service, plus optional Immich v3 import with durable staging and WorkManager uploads.

## Screenshots

The screenshots are captured from the real app on an Android emulator against the mock LUMIX + Immich servers in [`scripts/demo/mock_servers.py`](scripts/demo/mock_servers.py); all photos, credentials, and server addresses are fake demo data.

### Connect to the camera

<p align="center">
  <table>
    <tr>
      <td width="50%" align="center"><img src="docs/screenshots/home-connect.png" alt="Shutterlink Home screen with GX85 Wi-Fi instructions, Connect button, Wi-Fi settings shortcut, and manual IP option" width="100%"><br><sub>Guided connect flow with a manual-IP fallback</sub></td>
      <td width="50%" align="center"><img src="docs/screenshots/home-connected.png" alt="Shutterlink Home screen connected to a LUMIX GX85 / GX80 showing 34 items on the card and an Open gallery button" width="100%"><br><sub>Connected state with card count and quick gallery access</sub></td>
    </tr>
  </table>
</p>

<p align="center">
  <img src="docs/screenshots/settings.png" alt="Shutterlink Settings screen with Immich server URL, API key field, and a saved connection message for Immich v3.0.2" width="340">
</p>

<p align="center"><em>Immich setup tests the server and key, encrypts the API key with Android Keystore, and saves the configuration.</em></p>

### Browse, preview, and page

<p align="center">
  <table>
    <tr>
      <td width="50%" align="center"><img src="docs/screenshots/preview.png" alt="Shutterlink preview bottom sheet for P1000421.JPG showing the large preview image, photo metadata, Download button, and Close button" width="100%"><br><sub>Large preview with download details before fetching the original</sub></td>
      <td width="50%" align="center"><img src="docs/screenshots/gallery-older.png" alt="Shutterlink camera roll page 2 of 2 with the Older button disabled and Newer enabled" width="100%"><br><sub>Explicit paging to the older page; controls disable at the ends</sub></td>
    </tr>
  </table>
</p>

## Install

Download the latest packaged APK from **[GitHub Releases](https://github.com/KalebJS/Shutterlink/releases)**:

- `Shutterlink-vX.Y.Z.apk` — installable APK (Android 13 / API 33 or newer)
- `Shutterlink-vX.Y.Z.apk.sha256` — checksum for the download

Open the APK on the phone and allow installing from the browser or file manager when Android asks. Release APKs are signed with the Shutterlink release key, so new releases install as updates over earlier releases signed with the same key.

To build from source instead, see [Build and test](#build-and-test).

## GX85 quick start

1. On the GX85/GX80: **Wi-Fi → New Connection → Remote Shooting & View**.
2. On the phone: join the camera’s Wi-Fi network, then open Shutterlink.
3. Tap **Connect**. On Android 17, allow **Local network** access when asked.
4. If the GX85 shows **“Accept the connection prompt”**, press **Yes/Set** on the camera. Keep the camera awake; Shutterlink continues automatically.
5. Open **Gallery**, then use **Older** / **Newer** to move through pages. Tap a thumbnail for preview and **Download**.

No Wi-Fi network appears or SSDP finds nothing? Use **Connect by IP instead** and enter `192.168.54.1` in direct camera Wi-Fi mode, or the camera’s DHCP address on home Wi-Fi.

For Live transfer, choose **Wi-Fi → Send Images While Recording → Smartphone → Direct → Manual Connection** on the camera, start listening in Shutterlink, and choose **Shutterlink** on the camera screen. See [getting_started.md](getting_started.md) for the full walkthrough.

## Immich setup

Open **Settings → Immich**:

1. Enter the server URL, e.g. `https://immich.example.com` or `http://192.168.1.20:2283`. `/api` is optional. HTTP is allowed only for private/LAN/localhost addresses; public servers must use HTTPS.
2. Paste an Immich v3 API key with `asset.upload` and `user.read` permissions.
3. Tap **Test & save connection**. The key is encrypted with Android Keystore and app backups are disabled.

Then connect to the GX85, open **Gallery**, and tap **Import new**:

- Shutterlink scans the card metadata newest-first and skips anything already uploaded/duplicate. Later imports stop at the previous complete-scan boundary instead of walking the whole card again.
- If the card’s current photos are already in Immich, tap **Mark all currently on camera as already in Immich** in Gallery to record them without downloading. Staged copies for those items are removed.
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
./gradlew :app:assembleRelease
./gradlew :app:testDebugUnitTest
./gradlew :app:koverVerifyDebug
./gradlew :app:lintDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`; the release APK is written to `app/build/outputs/apk/release/app-release.apk`.

### Coverage gate

Kover enforces a **90% line-coverage floor** on the pure JVM-testable core: LUMIX client/protocol/date parser/transfer validation, Immich client, live HTTP codec, and live SOAP protocol. Current core coverage is **91.6%** across 55 unit tests. The report is written to `app/build/reports/kover/htmlDebug/index.html` (and `reportDebug.xml`).

Android UI, foreground services, MediaStore, SQLite, and socket servers are not counted by the JVM coverage gate; they are exercised by lint/build checks and the mock-camera screenshot capture script below. There are no checked-in instrumented tests.

Unit tests cover:

- DLNA/SOAP/CAM reply parsing, DIDL resource roles, and page-window math for 0/1/20/21/22/100/132 items.
- EXIF and MP4 `mvhd` capture-date parsing, including Panasonic’s local-time behaviour.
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

### GitHub Actions CI and releases

- **CI** (`.github/workflows/ci.yml`) runs on pushes to `main` and pull requests: unit tests, the Kover coverage gate, debug lint, and a debug APK build.
- **Release** (`.github/workflows/release.yml`) runs when a `v*` tag is pushed. It verifies the tag matches `val appVersionName`, runs tests/coverage/lint, builds the release APK, and publishes a GitHub Release with `Shutterlink-vX.Y.Z.apk` and its `.sha256` checksum.
- You can also run the Release workflow manually for an existing tag (`gh workflow run release.yml --ref main -f tag=v2.0.0`); the checked-out ref must have the matching `appVersionName`.

Release signing is required. CI release builds fail before building if any of these repository secrets is missing, and the workflow rejects an APK signed with the debug certificate:

| Secret | Purpose |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded release keystore (`.jks` / `.p12`) |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Key alias |
| `ANDROID_KEY_PASSWORD` | Key password |

For a local signed release build, either export the same values as `ANDROID_KEYSTORE_FILE`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`, or create a gitignored `keystore.properties` at the repo root with `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`, then run `./gradlew :app:assembleRelease`. Without signing config the release build produces an unsigned APK.

### Regenerating screenshots and branding

```bash
./gradlew :app:assembleDebug
# Boot an emulator that supports `adb root` (the google_apis API 36 AVD was used)
python3 scripts/capture_screenshots.py
```

`scripts/capture_screenshots.py` starts the mock LUMIX (`cam.cgi`, UPnP ContentDirectory, media) and Immich servers from `scripts/demo/mock_servers.py`, forwards the ports with `adb reverse`, drives the real app through setup/connect/gallery/preview/paging, and writes `docs/screenshots/*.png`. Fixtures need `rsvg-convert` and `sips` (macOS) to generate the demo photos; no binary fixtures are committed.

Brand assets live in `docs/assets/`: `logo.svg` is the vector mark and `banner.svg` is the 1600×440 source for the README banner. Re-export the PNG at 2× with:

```bash
rsvg-convert -z 2 docs/assets/banner.svg -o docs/assets/banner.png
```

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
.github/workflows/  CI and tagged release packaging
scripts/            Pre-commit helper, mock demo servers, screenshot capture
docs/               Protocol notes, brand assets, screenshots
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
- AVCHD clips are not exposed by the camera’s DLNA server; only MP4 video appears.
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

Shutterlink is free software licensed under the **GNU General Public License v3.0** — see [LICENSE](LICENSE).

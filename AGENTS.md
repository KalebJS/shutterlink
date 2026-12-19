# AGENTS.md

Single-module Android app (Kotlin, Compose, Material 3) for moving photos/videos off Panasonic LUMIX cameras over Wi-Fi. **LUMIX GX85 / GX80 is the primary target.** `compileSdk 37.2`, `targetSdk 37`, `minSdk 33`. Not affiliated with Panasonic.

## Read first

- `Readme.md` — features, workflows, build/release commands, limitations.
- `getting_started.md` — GX85 camera and app flow.
- `docs/lumix-protocol.md` — verified protocol notes and sources; consult before changing camera/live-transfer code.
- `app/src/main/java/net/cheeseverse/shutterlink/AppContainer.kt` — manual DI wiring and state ownership.

## Commands

- JDK 17 is required. If `JAVA_HOME` is unset on macOS, `scripts/precommit-gradle.sh` selects it; otherwise export it: `export JAVA_HOME="$(/usr/libexec/java_home -v 17)"`.
- Build: `./gradlew :app:assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`
- Unit tests: `./gradlew :app:testDebugUnitTest`
- Single test: `./gradlew :app:testDebugUnitTest --tests "net.cheeseverse.shutterlink.data.camera.LumixClientTest"`
- Core coverage gate: `./gradlew :app:testDebugUnitTest :app:koverVerifyDebug` — run both tasks together, as the pre-commit hook does. HTML report: `app/build/reports/kover/htmlDebug/index.html`.
- Lint: `./gradlew :app:lintDebug`
- Dev tools (Commitizen 4.20.1, pre-commit 4.7.0) are in `pyproject.toml` / `uv.lock`: `uv sync`, then `uv run pre-commit run --all-files`. Install hooks once with `uv run pre-commit install --install-hooks` and `uv run pre-commit install --hook-type commit-msg`.
- `pre-commit run --all-files` only sees tracked files; `git add` new files first. Gradle hooks run only when app/build files change; `scripts/precommit-gradle.sh` avoids a missing `JAVA_HOME` under hooks.

## Release and commits

- Conventional Commits are enforced by the commitizen `commit-msg` hook. `cz bump` commits `chore(release): vX.Y.Z`, updates `CHANGELOG.md`, and creates an annotated tag `vX.Y.Z` (baseline: `v2.0.0`).
- Version source of truth for Android is `val appVersionName` in `app/build.gradle.kts` (`cz bump` updates it via `pyproject.toml` `version_files`). `versionCode` is derived as `major*10000 + minor*100 + patch`; never hand-edit it.
- `uv run cz bump --dry-run` previews; `uv run cz bump` releases; push with `git push --follow-tags` (future tags are annotated). `chore` commits alone do not trigger a bump.

## Toolchain and library constraints

- AGP 9.5 uses built-in Kotlin: do **not** add the old `org.jetbrains.kotlin.android` plugin. Compose compiler is `org.jetbrains.kotlin.plugin.compose` 2.4.21; Kover is 0.9.11.
- Deliberately no Hilt, KSP, Room, Navigation Compose, Coil, or kotlinx.serialization. Existing patterns: manual `AppContainer`, raw `SQLiteOpenHelper` (`MediaLibrary.kt`), enum-based navigation in `ui/ShutterlinkApp.kt`, custom `RemoteImageLoader`, OkHttp + `org.json`. Don't add a framework casually.
- Kover's 90% line gate covers only the pure JVM-testable classes listed in `app/build.gradle.kts` (LUMIX client/protocol/date/validator, Immich client, live HTTP codec/live protocol). Android UI, services, MediaStore, SQLite, and socket servers are outside the JVM gate; there are **no checked-in instrumented tests**. Don't weaken the include list to pass the gate.
- `local.properties`, `keystore.properties`, keystore files (`*.jks`, `*.keystore`, `*.p12`), `.gradle/`, `.kotlin/`, `.venv/`, `build/` and APKs are untracked; never commit them.
- Release APKs must be signed with the project release key. CI requires the four `ANDROID_KEYSTORE_*` / `ANDROID_KEY_*` secrets and rejects debug-signed APKs; missing local signing produces an unsigned release, never a debug-signed one.

## Architecture and state ownership

- `CameraRepository` is application-scoped and owns the live camera session, keepalive, and `LumixClient` (`controlLock` serializes all `cam.cgi` and ContentDirectory requests; the camera has one controller slot). Rotation must not drop it.
- `CameraImportService` → `ImportController` → `MediaTransferManager`; `LiveTransferService` → `LiveTransferController` → `LiveTransferServer`. Both services are `connectedDevice` foreground services and start from foreground UI.
- `MediaDao` / `MediaRepository` own the SQLite `media_assets` table: durable source keys, capture dates, staging paths, and Immich states. `AppContainer.init` requeues stale `UPLOADING` rows.
- `ImmichUploadWorker` drains `QUEUED` rows via unique WorkManager work `immich-upload-drain`. `SettingsRepository` holds preferences; API keys live in Keystore-backed `SecretStore` (backups disabled).
- ViewModels hold screen state; Compose screens derive from them. `MainActivity.onKeyDown` implements the volume-key remote shutter while connected.

## GX85 / LUMIX protocol gotchas

- Endpoints: `cam.cgi` port 80, UPnP/SOAP 60606, media files 50001; live receiver uses SSDP 1900 and phone ports 49152/49153. Direct-AP camera address is usually `192.168.54.1`; on home Wi-Fi use SSDP or manual IP. Keep last-IP/manual-IP fallbacks.
- DIDL resources are selected by `PANASONIC.COM_PN` roles in `LumixProtocol.roleFor` (`CAM_TN`, `CAM_LRGTN`, `CAM_ORG`, `CAM_RAW_JPG`, `CAM_RAW`, video), never by rewriting `DT…` filenames to `DO…`. RAW+JPEG uses the JPEG as primary; RAW-only is valid.
- Keep SOAP namespace order `xmlns:u` before `xmlns:pana` and `X_FromCP=LumixLink2.0`; reversing them can produce UPnP 401 or hide RAW resources.
- Cameras cap Browse responses (50 items observed). `LumixClient.browseRange` loops until the requested window is filled, the card total is reached, or the camera repeats/stops. Do not assume one Browse returns `RequestedCount`.
- No capture date exists in the DLNA catalog. Dates come from JPEG/RW2 EXIF, MP4 `mvhd` treated as **camera-local wall clock (not UTC)**, then `X-REC_DATE_TIME`, then download time. MediaStore `datetaken` can be read-only/derived; the authoritative date is in `media_assets` and sent to Immich.
- Downloads stream to `filesDir/staging/parts/*.part` with Range resume, reject redirects, and must pass `TransferValidator` before publishing (JPEG EOI allowing trailing `FF` padding, RW2/TIFF header, MP4 `ftyp`). Never publish partial files or delete caches on `onStop()`.
- Camera media transfers are sequential (camera embedded server chokes under parallel load); don't add parallel downloads.
- Live receiver: SSDP advertising stops after `X_GetDLNAUploadProfiles`; chunked/Length parsing lives in `LiveHttpCodec`; SOAP/XML/name helpers live in `LiveProtocol`. Loopback media is allowed only when it equals the known camera IP or no camera is known yet (used by emulator/adb-forward tests); don't tighten that without updating tests.

## Android 17 / Immich gotchas

- `targetSdk 37` blocks LAN sockets/UDP/local HTTP without runtime `ACCESS_LOCAL_NETWORK`. `HomeScreen` requests it on API 37+ before connect/live start; keep that flow intact.
- Cleartext traffic is enabled app-wide because LUMIX is HTTP and Immich may be LAN HTTP. `ImmichClient.normalizeBaseUrl` independently rejects plain HTTP for public hosts; don't relax that.
- Camera sockets are bound to the Wi-Fi transport network when available. Live transfer needs `CHANGE_WIFI_MULTICAST_STATE` and a `MulticastLock`; both services declare `FOREGROUND_SERVICE_CONNECTED_DEVICE`.
- Immich integration targets **v3, timeline only**: `POST /api/assets` multipart with `filename`, `fileCreatedAt`, `fileModifiedAt`, `duration` for video; `x-api-key` and `x-immich-checksum`; no `deviceId`/`deviceAssetId`; `created` and `duplicate` both count as success. No album endpoints.
- Imports/auto-upload downloads stay in `filesDir/staging/ready` (not `cacheDir`) and are deleted only after Immich returns `created` or `duplicate`. `AUTH_REQUIRED` pauses the queue; retry requeues auth/interrupted/failed rows.
- Uploads default to validated Wi-Fi with internet; the camera hotspot never counts as upload connectivity. When changing `uploadWifiOnly` or retrying, `ImmichUploadWorker.enqueue(..., replace = true)` is required; otherwise `APPEND_OR_REPLACE` can leave old constraints. Live-transferred rows have no staged file and upload from their MediaStore URI.

## Testing and verification

- JVM tests use synthetic DIDL/EXIF/MP4 fixtures and MockWebServer; no real camera or Immich server is needed. Some protocol reference repos have no explicit license: don't copy third-party code or fixtures.
- For app/build changes, the bar is: unit tests + `koverVerifyDebug` + `lintDebug` (pre-commit does this), and `assembleDebug` when packaging/API-level code changes. Run pre-commit on staged changes; hooks re-run Gradle checks.
- Final hardware validation still requires a real GX85/GX80 and Immich server. An API 36 emulator does not exercise Android 17's runtime local-network permission; use a physical Android 17 device or API 37 image. No emulator E2E script is committed to the repo.
- Don't claim hardware/camera compatibility from unit tests alone; state what was verified and what remains hardware-dependent.

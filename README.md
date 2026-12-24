# cooloo Android Client

Native Android client for [cooloo](https://github.com/cooloo-app) (Protocol 3), built with Kotlin, Jetpack Compose, Room, Coroutines, and a thin JNI wrapper over the canonical C `noise_xx.{c,h}` + `monocypher.{c,h}` implementation.

## Features

- **Noise_XX Encryption & TOFU**: Uses `Noise_XX_25519_ChaChaPoly_BLAKE2b` (`cooloo-v2` prologue) with pre-`msg3` server fingerprint verification (`known_servers`) and hard blocking on fingerprint mismatch.
- **Mirror Device Support (`MIRROR`)**: Primary recommended mobile flow — generates an isolated X25519 key in Android Keystore, displays the 64-char public ID + QR code + `cooloo mirror 001 <id> android` command, and automatically activates the main effective identity once bound on desktop.
- **Independent Registration (`HELLO`)**: Register a standalone nick directly on the phone.
- **Messaging & Threads**: Incremental `READ` + live `FOLLOW` per active room, `SENT` DM recovery, idempotent UUIDv4 `SEND` up to 64 KiB, `@thread/1 msg:<uuid>` flat thread grouping with 9-reply soft cap, and shared read-state sync (`FGET/FPUT self read/<generation>/read-state.json`).
- **Private Rooms**: Create rooms, switch `public`/`private` (`ROOMMODE`), send `join-request`, and approve pending applicants (`join-approve`).
- **Notifications**: Foreground live updates + `WorkManager` periodic sync + optional ForegroundService keep-alive mode.

## Build & Verify

1. Build the host JNI shared library for JVM unit/integration tests:
   ```bash
   bash scripts/build_host_jni.sh
   ```
2. Verify C crypto sources match `../client/`:
   ```bash
   bash scripts/check_vendor_sync.sh
   ```
3. Run unit & protocol integration tests:
   ```bash
   ./gradlew testDebugUnitTest --stacktrace
   ```
4. Build APKs & run lint:
   ```bash
   ./gradlew lintDebug assembleDebug assembleRelease --stacktrace
   ```

## Release Signing & Updates

Release builds look for signing credentials via environment variables (`COOLOO_KEYSTORE_FILE`, `COOLOO_KEYSTORE_PASSWORD`, `COOLOO_KEY_ALIAS`, `COOLOO_KEY_PASSWORD`) or a gitignored `keystore.properties` file in the repository root. Never commit keystores or passwords.

Pushing a `v*` tag (e.g. `v0.1.0`) triggers GitHub Actions to sign `cooloo-android-vX.Y.Z.apk`, generate `SHA256SUMS`, and publish a GitHub Release. Installed signed builds can update directly inside **Settings → 应用更新**.

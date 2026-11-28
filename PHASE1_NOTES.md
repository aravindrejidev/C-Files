# Glass Files - Phase 1 (Core Engine + functional shell)

Rust core (`rust-core/`) + Kotlin/Compose shell (`filemanager/`), merged into the
`AndroidLiquidGlass-kmp` repository as a new Gradle module. The existing `:backdrop`, `:app`
and `:androidApp` modules are untouched.

## What is in this ZIP (repo-relative paths)

| Path | New / changed | Purpose |
|---|---|---|
| `rust-core/**` | new | Rust crate `fm_core` (cdylib): listing, copy/move engine, BLAKE3 verify, journal, queue, JNI bridge, tests |
| `filemanager/**` | new | Android application module `com.glassfm.files` (Compose foundation UI, service, SAF) |
| `.github/workflows/build.yml` | new | `workflow_dispatch` + `push` -> builds the debug APK, uploads it as an artifact |
| `settings.gradle.kts` | changed | original file; the UI modules are now included only if their folders exist, plus `include(":filemanager")` |
| `gradle.properties`, `gradlew`, `gradlew.bat`, `gradle/wrapper/*` | new (identical copies from the template) | lets the module build on its own, without the template's UI modules |
| `gradle/libs.versions.toml` | changed | original file + `coroutines = "1.10.2"` and `kotlinx-coroutines-android` |
| `.gitignore` | changed | original file + Rust/jniLibs build output ignores |
| `PHASE1_NOTES.md` | new | this file |

## Merge

1. Unzip into the **root of your Gradle project** (the folder that contains `settings.gradle.kts`, `backdrop/`, `app/`,
   `androidApp/`), answer "yes" to overwrite the three changed files (each change is purely additive).
   `.github/workflows/build.yml` must be at the root of the *git repository*. If the Gradle project lives in a
   sub-folder of the repository, the workflow finds it automatically and copies `rust-core/` and `filemanager/` into it
   (it also adds `include(":filemanager")` and the coroutines catalog entry if they are missing). If `gradlew` is not
   committed, the workflow falls back to Gradle 9.7.1 installed on the runner.
2. `git add -A && git commit -m "Phase 1: Rust core engine + file manager shell" && git push`
3. GitHub -> Actions -> "Build debug APK" runs on push (or press *Run workflow*).
   Download the artifact `glass-files-debug-apk` and install `filemanager-debug.apk`.

## Build locally

Prerequisites: JDK 21, Android SDK (platform 37, build-tools 37.0.0), an Android NDK
(`ANDROID_NDK_HOME`), `rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android`,
`cargo install cargo-ndk --locked`.

```
./gradlew :filemanager:assembleDebug        # compiles Rust (cargo-ndk) then the app
./gradlew :filemanager:assembleDebug -PskipRust   # Kotlin only (the app then reports "native engine not loaded")
cd rust-core && cargo test --no-default-features  # engine tests on the host (no Android needed)
```

## Package / folder mapping

* Gradle module `:filemanager`, namespace and applicationId `com.glassfm.files`, minSdk 23, compile/target 37
  (same SDK/AGP/Kotlin/Compose versions as the reference modules; plugins `android.application` + `kotlin.compose`).
* Kotlin packages under `filemanager/src/main/kotlin/com/glassfm/files/`: `core` (JNI facade, models),
  `fs` (Location / FileBackend / SAF), `storage` (volume detection), `transfer` (store, planner, service,
  notifications), `ui` (Phase 1 Compose shell).
* Phase 2 will add `implementation(project(":backdrop"))` (package `com.kyant.backdrop`) and replace the plain
  panels in `ui/Theme.kt` with the Liquid Glass components. Phase 1 deliberately does not depend on it.
* **Renaming the Kotlin package?** The JNI symbols in `rust-core/src/jni_bridge.rs` are named after
  `com.glassfm.files.core.NativeCore` (`Java_com_glassfm_files_core_NativeCore_*`). Change them together.

## Engine design (rust-core)

* **Listing**: one `read_dir`, parallel `stat` for large folders, natural case-insensitive sort, folders first,
  returned to Kotlin as one packed byte array (no per-entry JNI calls).
* **Copy/Move**: pipelined reader (read + BLAKE3) -> writer (`pwrite`, periodic `fsync`, journal commit), chunk
  size 4 MiB by default (1-16 MiB in Settings). Endpoints are plain paths or `content://` URIs; for URIs the engine
  asks Kotlin for a *fresh raw fd* each time it needs the file (so a retry after an unplug opens a new one).
* **Safe move**: write `name.fmpart` -> fsync -> `fadvise(DONTNEED)` -> re-read destination and compare BLAKE3
  with the source hash -> check the source did not change (size + mtime) -> rename to final name -> only then
  delete the source. Any mismatch keeps the source and restarts the file (`verify_retries`), then reports
  *Checksum mismatch*. Same-volume moves use `rename(2)` (instant, nothing to verify).
* **Resume / retry**: the journal (`filesDir/transfer-journal/job-<id>.fmj`, append-only) stores per-file committed
  offsets. On resume the already-written prefix is compared byte-for-byte with the source before continuing.
  I/O errors that look like a vanished device (EIO, ENODEV, ENXIO, ESHUTDOWN, ETIMEDOUT, ESTALE, EBADF, ...) are
  retried with back-off 1,2,3,5,8,10 s; after 12 attempts without progress the job is parked as
  *Paused (storage disconnected)* with its journal kept. A storage-mounted broadcast resumes parked jobs.
  Jobs interrupted by process death come back as *Paused (recovered)*.
* **Progress**: throttled to one callback per ~100 ms with a smoothed speed estimate; the notification is
  re-posted at most once per second.
* **Errors never crash the app**: every JNI entry point is wrapped in `catch_unwind`; Kotlin callbacks run inside
  JNI local frames; worker threads attach once.

## Shell behaviour (Kotlin)

Storage picker (internal storage, USB/SD volumes found through `getExternalFilesDirs`, and any SAF tree you grant
with "Add storage"), file list with long-press / Select multi-select, copy / move (clipboard + *Paste here*),
rename, new folder, delete, details + on-demand BLAKE3 checksum, sort and hidden-file settings, transfer cards with
pause / resume / cancel, foreground service + notification with the same actions. D-pad: every row and button is
focusable with a visible focus ring; on Android TV focus starts on the first item.

Permissions: Android 11+ *All files access* (`MANAGE_EXTERNAL_STORAGE`), Android 6-10 classic storage permissions
(`requestLegacyExternalStorage` for Android 10), `POST_NOTIFICATIONS` (13+), foreground service (data sync).

## Verification status - please read

* Rust: 4 unit + 13 integration tests passed on a Linux host, including fault injection (device "unplugged"
  mid-copy -> resumes from the committed offset, not from 0), checksum-mismatch keeps the source, journal recovery
  after a simulated restart, SAF-style fd moves, pause/resume/cancel. They were run in an offline sandbox against
  hand-written stand-ins for the `blake3`, `libc` and `jni` crates, so **the first real compile of those crates
  happens in your GitHub Action**.
* Kotlin / Gradle / manifest: parsed by the Kotlin compiler front-end (no syntax errors) but **not compiled or run**
  (no Android SDK or network in the build sandbox). Expect the first CI run to be the first real compile; send me
  the log if anything fails and I will fix it in the next ZIP.
* Never tested on real hardware: USB OTG behaviour, SAF providers, Android TV remotes.

## Known limits (by design for Phase 1)

* SAF *Replace* is not atomic and partial SAF destination files are visible until the copy is verified
  (providers do not allow a hidden `.fmpart` name). Path destinations use `.fmpart` and are atomic.
* After a process kill, "remove emptied source folders" for SAF/mixed Move jobs is not restored (files are safe).
* Verification re-reads through the OS page cache as far as `fsync` + `fadvise(DONTNEED)` can force it.
* FAT32: a file over the 4 GiB limit fails (only that file) with a clear "file too large for the destination" message when the write is refused. Free space is checked before a job starts.
* Android 10 (API 29) without *All files access*: use "Add storage" (SAF) - the platform has no all-files permission there.
* No "open file with app" and no thumbnails yet; TV banner/leanback polish arrives in Phase 2.

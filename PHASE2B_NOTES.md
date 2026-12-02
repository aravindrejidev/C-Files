# Phase 2B - C-Files redesign (pure black, Home / Gallery, Settings, Search)

Version 0.3.0 (versionCode 3). The Rust engine, the copy / move service and all file-system code are unchanged except
for the JNI function names (package rename, see below). This ZIP replaces the UI layer of Phase 2.

## How to merge

1. Unzip `Phase2B-C-Files-Redesign.zip` into the repository root and overwrite when asked.
2. **Delete the old source folder** `filemanager/src/main/kotlin/com/glassfm` if it exists in your repository. A ZIP
   cannot delete files, and two copies of the same classes break the build. The GitHub Action contains a step that
   removes it automatically, so a push is safe even if you forget.
3. The application id is now `com.cfiles.app`, so Android installs it **next to** the old "Glass Files" app. Uninstall
   the old one when you no longer need it.

## Name change (including the package)

* App name **C-Files** (`app_name`, launcher label, TV banner label, notifications, About page).
* Kotlin package `com.glassfm.files` -> `com.cfiles.app`, folder `com/glassfm/files` -> `com/cfiles/app`.
* `namespace` / `applicationId` = `com.cfiles.app`; theme `Theme.CFiles`; prefs file `cfiles_prefs`.
* Rust JNI functions renamed to `Java_com_cfiles_app_core_NativeCore_*` (all 13 match the `external fun`s of `NativeCore.kt`).
* Debug APK artifact in CI: `c-files-debug-apk`.

## Design

* **Pure black** background, neutral greys, **white is the only accent**. Red appears only for destructive actions
  (Delete, Cancel). No coloured file-type chips, no gradients, no aurora.
* Rows are flat and solid (no glass, no per-row borders) so long folders scroll at full speed in every quality mode.
  Glass is used only where it earns its place: the navigation pill, the top buttons, the toast, sheets and dialogs.
* **Navigation bar**: only *Home* and *Gallery*, a small pill centred at the bottom (212 x 58 dp, icon + label). The
  pill has a light white wash inside the glass ("white exposure") plus a thin highlight edge, so it stays visible on
  black content and on bright photos alike. Tap the active *Home* tab inside a folder to jump to the storage list.
* **Top bar**: large "C-Files" title with round **Search** and **Settings** buttons on the right (Home and Gallery).
  Inside a folder: back, folder name + path, Search, Select. A black fade under the bar keeps rows from running
  through the title.
* **Android TV**: left rail with Home, Gallery, Search, Settings; the remote's Menu key opens Settings.

## Settings (sections, one page each)

* **Appearance** - glass quality (Full / Lite / Off, with a device-support note), row size (Comfortable / Compact).
* **Browsing** - show hidden files, folders first, sort by, order.
* **File operations** - verify every copy, if a file already exists (Skip / Replace / Keep both), copy chunk size.
* **Permissions** - all-files access, add USB / SD through the picker, photos and videos, notifications, shortcut to the
  Android app settings.
* **About** - name, version, engine status, libraries.

## Search

Search button in the top bar. Searches by name, in the folder you came from, or in all device storage when opened from
Home / Gallery. Tap a folder to open it, tap a file for its details, long-press to jump to the folder that contains it.
Limits: normal storage only (not folders added through the Android picker), at most 300 results, name match only.

## Gallery

All photos and videos through MediaStore, newest first, filter All / Photos / Videos, square thumbnails with a small
cache. Tap opens the item in the user's own viewer. Needs the media permission (READ_MEDIA_IMAGES / READ_MEDIA_VIDEO
on Android 13+, READ_EXTERNAL_STORAGE before); the tab shows an "Allow access" button until it is granted.

## "Transfers" removed

There is no Transfers tab, screen or sheet any more. A copy / move shows a compact progress strip above the navigation
pill (title, speed / ETA, Pause / Resume, Cancel) and the usual notification. When it ends you get a toast
("Copy complete", "Finished with N error(s)", ...), the folder refreshes, and failed / cancelled entries are cleared.
The word is gone from notifications and messages too.

## Known limits (honest list)

* Not compiled here (no Android SDK in the build sandbox): only a Kotlin syntax pass, an import check and a symbol check
  were run. The GitHub Action is the first real compile; send the log if anything is red.
* Dark only. Glass blur needs Android 12, lens refraction Android 13; *Full* falls back to *Lite* below that.
* Opening a file from the folder browser still shows its details (no "open with" yet). Gallery items do open.
* Quick access / recent files were not added.

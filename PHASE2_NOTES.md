# Phase 2 - Liquid Glass UI (phone + Android TV)

Built on top of the Phase 1 core engine. The Rust engine, the transfer service and all file-system code are
unchanged; this phase replaces the UI layer and adds the glass rendering stack.

## How to merge

Unzip `Phase2-Liquid-Glass-UI.zip` into the repository root (the folder that contains `filemanager/` and
`rust-core/`) and **overwrite when asked**. The ZIP contains the complete project tree, so it is also correct if some
of the Phase 1 fix ZIPs were never applied. Nothing has to be deleted by hand: every Phase 1 UI file that Phase 2
replaces is overwritten at the same path (`ui/Theme.kt`, `ui/Screens.kt`, `ui/Overlays.kt`).

New: `backdrop-android/` (module), `filemanager/.../ui/glass/*`, `filemanager/.../ui/Lists.kt`, this file.

## CI fix (included in this ZIP)

The previous CI run compiled everything (Rust tests, cargo-ndk for 3 ABIs, `compileDebugKotlin`, APK packaging) and
failed on one thing only: Gradle's configuration cache could not serialize the `cargoNdkBuild` task because it
captured the build script (`onlyIf { ... }`). It now uses `enabled = !skipRust` (a plain boolean). This was **not**
caused by a missing Phase 2.

## What is in the UI

* **Liquid Glass** - the vendored backdrop library of the AndroidLiquidGlass template (Apache-2.0, sources copied
  verbatim into `backdrop-android/`, Android-only build): real backdrop blur, vibrancy, lens refraction, specular
  highlights, shadows. Glass controls nested in a glass sheet refract the sheet itself.
* **Water-like motion** - springs everywhere: press "squish" with a moving highlight on buttons, draggable liquid tab
  bar and liquid switches, sheets that spring up and settle, dialogs with a slight overshoot, progress bars that chase
  the real value, animated list/toolbar insets.
* **Phone (touch)** - floating glass top bar (back / title / select), floating liquid tab bar
  (Storage, Files, Transfers, Settings), action pill for copy / move / paste / rename / delete, bottom sheets for
  Settings, Transfers and Details (drag the grabber down to close), glass dialogs for short prompts.
* **Android TV (D-pad)** - left glass rail, top bar with folder tools, bottom action bar while something is
  selected, safe area 48 x 27 dp, crisp white focus ring + gentle scale-up on every focusable item, focus restored
  to the row you came from after a folder change or a dialog, focus kept inside an open dialog. The remote's **Menu**
  key opens / closes Settings. Leanback launcher entry and a new glass banner are in place.
* **Performance toggle** - Settings -> *Glass quality*: **Full** (blur + refraction + live highlights), **Lite**
  (frosted translucent panels, no backdrop sampling at all) and **Off** (solid panels, no deformation animations).
  Default: Full on phones with Android 12+, Lite on TVs, low-RAM devices and older Android. *Full* on a device
  without blur support (below Android 12) quietly runs as *Lite*.
* File rows are deliberately plain translucent rows, not glass: hundreds of backdrop-sampling rows would make long
  folders stutter. The glass lives in the bars, buttons, cards and sheets around the list.

## Device support of the effects

| Android | Blur | Lens refraction / shader highlights |
|---|---|---|
| 12+ (API 31+) | yes | needs 13+ |
| 13+ (API 33+) | yes | yes |
| below 12 | no -> Lite | no |

## Verification status - please read

* Rust code is unchanged since Phase 1 (its tests passed on a Linux host and in your last CI run).
* Kotlin / Gradle: the new sources were parsed by the Kotlin compiler front-end (no syntax errors) and cross-checked
  by hand against the Compose, backdrop and project APIs, but **were not compiled** (no Android SDK or network in the
  build sandbox). The first real compile is your GitHub Action. If it fails, send me the log (or the failing step's
  screenshot) and I will fix it in the next ZIP.
* Nothing was run on a phone or a TV. Glass quality, frame rate and D-pad feel need your eyes.

## Known limits

* Dark theme only; the aurora wallpaper is static (no animation, to save battery and GPU).
* The liquid tab bar reports a tab change possibly more than once; the handlers are idempotent on purpose - keep
  them that way when changing them.
* TV focus restoration is best effort (focus requests are delayed a little so lists have laid out).
* Transfers and Settings are sheet-style destinations (they open over the current folder instead of replacing it).
* Still not in this phase: storage analyzer, search / filter, ZIP / 7z archives (Phase 3).

## Credits

Glass rendering: Kyant0 / AndroidLiquidGlass (Apache-2.0), see `backdrop-android/LICENSE` and `NOTICE.md`.

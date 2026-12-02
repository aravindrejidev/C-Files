# Backdrop (Android build)

The sources under `src/commonMain` and `src/androidMain` are copied **unchanged** from the
`backdrop` module of the AndroidLiquidGlass template by Kyant (https://github.com/Kyant0/AndroidLiquidGlass),
licensed under the Apache License 2.0 (see `LICENSE`).

Only the build file differs: this module builds the Android target only (no desktop / web / Apple
targets), so it compiles quickly on CI. If you later add the original multiplatform `backdrop` module
next to it, simply switch the dependency in `filemanager/build.gradle.kts`.

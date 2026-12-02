# The Rust library looks these up by name through JNI - R8 must not rename or strip them.
-keep class com.cfiles.app.core.NativeCore { *; }
-keep interface com.cfiles.app.core.HostCallbacks { *; }
-keep class * implements com.cfiles.app.core.HostCallbacks { *; }
-keepclasseswithmembernames class * { native <methods>; }

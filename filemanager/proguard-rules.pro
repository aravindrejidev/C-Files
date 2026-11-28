# The Rust library looks these up by name through JNI - R8 must not rename or strip them.
-keep class com.glassfm.files.core.NativeCore { *; }
-keep interface com.glassfm.files.core.HostCallbacks { *; }
-keep class * implements com.glassfm.files.core.HostCallbacks { *; }
-keepclasseswithmembernames class * { native <methods>; }

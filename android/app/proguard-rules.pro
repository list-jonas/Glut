# JNI entry points are looked up by name.
-keep class dev.listjonas.glut.source.UsbNative { *; }
-assumenosideeffects class android.util.Log { public static int v(...); public static int d(...); }

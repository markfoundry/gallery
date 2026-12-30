# Release shrinking uses the default Android rules plus the libraries' own consumer rules.

# ONNX Runtime's native library finds its Java classes and methods by name (TensorInfo, OnnxTensor, ...). If R8 renames or
# strips them, OrtSession.run aborts the whole process with "JNI DETECTED ERROR: java_class == null in GetMethodID".
-keep class ai.onnxruntime.** { *; }

# Debug and verbose logging does not exist in a release build, the libraries' calls included (the app's own `log/Log.kt` already
# stays silent for them unless the build is debuggable).
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# The Rust format layer reaches its native library through JNA (:cloudcore-rust). JNA's native side finds com.sun.jna classes and fields by
# name, and reads the bindings' structures (@Structure.FieldOrder), callbacks and native methods by reflection and by name: renamed or
# stripped, the first call on a phone fails, and a debug build is not shrunk, so only a release build on a device would show it.
-dontwarn java.awt.**
# INTERIM (decision D1): JNA is not in the app yet, so R8 cannot see com.sun.jna. The commit that adds the aar deletes the -dontwarn line only:
# the -keep stays (verify-release.sh checks com.sun.jna.Native and Structure keep their names).
-dontwarn com.sun.jna.**
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-keep class com.markfoundry.sealedbucket.ffi.** { *; }

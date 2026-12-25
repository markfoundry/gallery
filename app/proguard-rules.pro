# Release shrinking uses the default Android rules plus the libraries' own consumer rules.

# ONNX Runtime's native library finds its Java classes and methods by name (TensorInfo, OnnxTensor, ...). If R8 renames or
# strips them, OrtSession.run aborts the whole process with "JNI DETECTED ERROR: java_class == null in GetMethodID".
-keep class ai.onnxruntime.** { *; }

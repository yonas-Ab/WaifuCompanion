# Keep Sherpa-ONNX and custom speech engine JNI wrappers if R8 is enabled later.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class com.sae.speech.api.** { *; }

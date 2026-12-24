# Keep VOXYN core models, capabilities, and Koin-resolved classes
-keep class com.voxyn.** { *; }

# Offline wake-word (Vosk / JNA native bindings)
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.Structure { *; }

# Command STT (Sherpa-ONNX / ONNX Runtime JNI)
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class ai.onnxruntime.** { *; }

# On-device LLM (MediaPipe GenAI Tasks)
-keep class com.google.mediapipe.** { *; }
-keep class com.google.protobuf.** { *; }

# Keep native method names for JNI resolution
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Preserve line numbers for readable crash reports
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

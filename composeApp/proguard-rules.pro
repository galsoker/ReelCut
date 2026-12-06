# JNI bridge to whisper.cpp: native code looks these up by name.
-keep class il.reelcut.app.whisper.WhisperLib { *; }
-keep interface il.reelcut.app.whisper.WhisperProgressListener { *; }
-keepclassmembers class * implements il.reelcut.app.whisper.WhisperProgressListener { *; }

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class il.reelcut.app.model.**$$serializer { *; }

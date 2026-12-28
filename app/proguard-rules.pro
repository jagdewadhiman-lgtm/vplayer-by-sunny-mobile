# Keep LibVLC classes and JNI callbacks intact
-keep class org.videolan.libvlc.** { *; }
-keep interface org.videolan.libvlc.** { *; }
-dontwarn org.videolan.libvlc.**

# Keep AndroidX MediaSession / NotificationCompat
-keep class androidx.media.** { *; }

# Keep Vplayer models
-keep class com.sunnymobile.vplayer.model.** { *; }

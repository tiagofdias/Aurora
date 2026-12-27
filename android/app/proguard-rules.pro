# libVLC and the FFmpeg decoder are called from native code by name.
-keep class org.videolan.libvlc.** { *; }
-keep class androidx.media3.decoder.ffmpeg.** { *; }
# Named in the manifest and created by Google Play services.
-keep class app.aurora.cast.CastOptions { *; }
-dontwarn org.conscrypt.**

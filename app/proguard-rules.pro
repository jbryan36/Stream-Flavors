# --- Media3 / ExoPlayer & FFmpeg (Reflexión) ---
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer {
    public <init>(android.os.Handler, androidx.media3.exoplayer.audio.AudioRendererEventListener, androidx.media3.exoplayer.audio.AudioSink);
}
-keep class androidx.media3.decoder.ffmpeg.FfmpegLibrary { *; }

# --- libmpv / mpv-android-lib (Llamadas nativas JNI) ---
-keep class is.xyz.mpv.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# --- OkHttp (Evita advertencias de R8 en release) ---
-dontwarn okhttp3.**
-dontwarn okio.**

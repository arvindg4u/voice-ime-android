# Voice IME release rules. R8 full-mode handles the rest (kotlinx.serialization
# not used; org.json is Android framework and needs no rules).

# IME + Accessibility entry points + activities referenced from AndroidManifest.xml.
-keep public class com.voiceime.VoiceImeService
-keep public class com.voiceime.FloatingMicAccessibilityService { *; }
-keep public class com.voiceime.SettingsActivity
-keep public class com.voiceime.MicPermissionActivity
-keep public class com.voiceime.ClipboardHistoryActivity
-dontwarn android.accessibilityservice.InputMethod*

# Custom views inflated from XML by name. A class the layout names as a string is
# invisible to R8's reachability analysis: without a keep rule it is renamed or
# stripped, and inflation throws ClassNotFoundException at runtime. Debug builds do
# not minify, so `assembleDebug` will never catch a missing rule here — only a
# release build will.
-keep public class com.voiceime.WaveformView {
    public <init>(...);
}
-keep public class com.voiceime.NodalPlateView {
    public <init>(...);
}
-keep public class com.voiceime.NodalCaptionView {
    public <init>(...);
}
# The app surface's switch (ADR 0014). Namespaced `ui` on purpose: it is the
# first view in this project that is chrome rather than the instrument, and it
# sits on the Activity side of the app/IME split.
-keep public class com.voiceime.ui.SwitchView {
    public <init>(...);
}

# EncryptedSharedPreferences / Tink reflection used by androidx.security.
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**

# OkHttp / Okio service files + platform detection.
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**

# Coroutines debug/production helpers.
-keep class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**

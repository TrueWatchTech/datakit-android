# Compose probes this marker when running with different Replay AAR versions.
-keepclassmembers class com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper {
    static final boolean CAPTURES_BITMAP_BEFORE_RETURN;
}

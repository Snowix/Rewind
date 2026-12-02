package app.rewind.tm;

/** arm64-v8a JNI: character-level diff used by the replay highlighter. */
public final class NativeDiff {
    private static boolean sAvailable = false;

    static {
        try {
            System.loadLibrary("tmdiff");
            sAvailable = true;
        } catch (Throwable t) {
            sAvailable = false;
        }
    }

    private NativeDiff() {}

    public static boolean available() { return sAvailable; }

    /** Returns escaped HTML, or null when the native library is unavailable. */
    public static String safeDiff(String prev, String cur) {
        if (!sAvailable) return null;
        try { return diffHtml(prev, cur); } catch (Throwable t) { return null; }
    }

    public static String info() {
        if (!sAvailable) return "unavailable";
        try { return nativeInfo(); } catch (Throwable t) { return "unavailable"; }
    }

    private static native String diffHtml(String prev, String cur);
    private static native String nativeInfo();
}

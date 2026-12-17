package dev.sandpaper.nativecore;

// The version 1 status codes of the shared native ABI.
public final class NativeStatus {
    public static final int OK = 0;
    public static final int ERR_INVALID_ARG = 1;
    public static final int ERR_LIMIT_EXCEEDED = 2;
    public static final int ERR_RATIO_EXCEEDED = 3;
    public static final int ERR_TRUNCATED = 4;
    public static final int ERR_MALFORMED = 5;
    public static final int ERR_INTERNAL = 6;

    private NativeStatus() {
    }

    public static String nameOf(int code) {
        return switch (code) {
            case OK -> "LC_OK";
            case ERR_INVALID_ARG -> "LC_ERR_INVALID_ARG";
            case ERR_LIMIT_EXCEEDED -> "LC_ERR_LIMIT_EXCEEDED";
            case ERR_RATIO_EXCEEDED -> "LC_ERR_RATIO_EXCEEDED";
            case ERR_TRUNCATED -> "LC_ERR_TRUNCATED";
            case ERR_MALFORMED -> "LC_ERR_MALFORMED";
            case ERR_INTERNAL -> "LC_ERR_INTERNAL";
            default -> "UNKNOWN(" + code + ")";
        };
    }

    public static boolean isFailure(int code) {
        return code != OK;
    }
}

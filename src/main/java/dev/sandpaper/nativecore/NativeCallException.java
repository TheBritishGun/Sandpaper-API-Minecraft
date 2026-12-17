package dev.sandpaper.nativecore;

// A native call returned a non-zero status code.
public class NativeCallException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final int statusCode;

    public NativeCallException(int statusCode, String message) {
        super(label(statusCode) + String.valueOf(message));
        this.statusCode = statusCode;
    }

    public NativeCallException(int statusCode, String message, Throwable cause) {
        super(label(statusCode) + String.valueOf(message), cause);
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return statusCode;
    }

    private static String label(int statusCode) {
        return NativeStatus.nameOf(statusCode) + "(" + statusCode + "): ";
    }
}

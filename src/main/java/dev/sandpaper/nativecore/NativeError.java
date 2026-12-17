package dev.sandpaper.nativecore;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

public final class NativeError {
    public static final int MIN_BYTES = 1;

    public static final int MAX_BYTES = 65536;

    public static final String TRUNCATED_TAG = " (truncated)";

    // lc_last_error descriptor: out pointer, 32-bit capacity.
    public static final FunctionDescriptor LAST_ERROR_DESCRIPTOR = FunctionDescriptor.of(
            ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT);

    private static final ThreadLocal<String> THREAD_ERROR = new ThreadLocal<>();

    private NativeError() {
    }

    public static String readLastError(MethodHandle lastErrorFn, int maxBytes) {
        Objects.requireNonNull(lastErrorFn, "lastErrorFn");
        if (maxBytes < MIN_BYTES || maxBytes > MAX_BYTES) {
            throw new IllegalArgumentException("maxBytes must be " + MIN_BYTES + " to " + MAX_BYTES
                    + ": " + maxBytes);
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buffer = arena.allocate(maxBytes, 1L);
            int status = (int) lastErrorFn.invokeExact(buffer, maxBytes);
            Decoded decoded = decode(buffer, maxBytes);
            if (status == NativeStatus.ERR_TRUNCATED) {
                return decoded.text + TRUNCATED_TAG;
            }
            if (status == NativeStatus.OK) {
                return decoded.nulFound ? decoded.text : decoded.text + TRUNCATED_TAG;
            }
            String body = decoded.nulFound ? decoded.text : decoded.text + TRUNCATED_TAG;
            String name = NativeStatus.nameOf(status);
            return body.isEmpty() ? name : body + " (" + name + ")";
        } catch (NativeCallException e) {
            throw e;
        } catch (Throwable t) {
            throw new NativeCallException(NativeStatus.ERR_INTERNAL, "could not read the last error", t);
        }
    }

    public static void setThreadError(String message) {
        if (message == null || message.isBlank()) {
            THREAD_ERROR.remove();
        } else {
            THREAD_ERROR.set(message);
        }
    }

    // The message this thread recorded, or null.
    public static String lastThreadError() {
        return THREAD_ERROR.get();
    }

    public static void clearThreadError() {
        THREAD_ERROR.remove();
    }

    private static Decoded decode(MemorySegment buffer, int maxBytes) {
        int length = 0;
        boolean nulFound = false;
        while (length < maxBytes) {
            if (buffer.get(ValueLayout.JAVA_BYTE, length) == 0) {
                nulFound = true;
                break;
            }
            length++;
        }
        if (length == 0) {
            return new Decoded("", nulFound);
        }
        byte[] bytes = new byte[length];
        MemorySegment.copy(buffer, ValueLayout.JAVA_BYTE, 0L, bytes, 0, length);
        return new Decoded(new String(bytes, StandardCharsets.UTF_8), nulFound);
    }

    private static final class Decoded {
        final String text;
        final boolean nulFound;
        Decoded(String text, boolean nulFound) {
            this.text = text;
            this.nulFound = nulFound;
        }
        String text() { return text; }
        boolean nulFound() { return nulFound; }
    }
}

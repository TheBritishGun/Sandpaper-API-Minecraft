package dev.sandpaper.client.font;

import dev.sandpaper.font.FontSafetyGate;
import dev.sandpaper.font.FontSafetyGate.Policy;
import dev.sandpaper.font.FontSafetyGate.Result;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FontGuard {
    static final String SAFE_FONT = "/assets/sandpaper/font/sandpaper-safe.ttf";
    private static final int SAFE_BYTES = 13_604;
    private static final String SAFE_SHA256 = "32ee7f958bfb9c121092b451c8b0c4a929909b99346ea94621e595d30b8445d5";
    private static final int INITIAL_BYTES = 8192;
    private static final int CHUNK_BYTES = 1 << 20;
    private static final int CACHE_BYTES = 16 * 1024 * 1024;
    private static final Logger LOGGER = LoggerFactory.getLogger("sandpaper");

    interface Memory {
        ByteBuffer alloc(int bytes);

        void free(ByteBuffer buffer);
    }

    private static final class Lwjgl implements Memory {
        private final MethodHandle allocate;
        private final MethodHandle release;

        Lwjgl() {
            try {
                Class<?> memoryUtil = Class.forName("org.lwjgl.system.MemoryUtil");
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                allocate = lookup.findStatic(memoryUtil, "memAlloc",
                        MethodType.methodType(ByteBuffer.class, int.class));
                release = lookup.findStatic(memoryUtil, "memFree",
                        MethodType.methodType(void.class, Buffer.class));
            } catch (ReflectiveOperationException missing) {
                throw new IllegalStateException("LWJGL memory is not available", missing);
            }
        }

        @Override
        public ByteBuffer alloc(int bytes) {
            try {
                return (ByteBuffer) allocate.invokeExact(bytes);
            } catch (Throwable failed) {
                throw new IllegalStateException("could not allocate " + bytes + " bytes", failed);
            }
        }

        @Override
        public void free(ByteBuffer buffer) {
            try {
                Buffer base = buffer;
                release.invokeExact(base);
            } catch (Throwable failed) {
                throw new IllegalStateException("could not free a font buffer", failed);
            }
        }
    }

    // Gate passes keyed by raw content digest, never by path.
    private static final class Admitted {
        final byte[] canonical;
        final String detail;
        Admitted(byte[] canonical, String detail) {
            this.canonical = canonical;
            this.detail = detail;
        }
        byte[] canonical() { return canonical; }
        String detail() { return detail; }
    }

    private static final LinkedHashMap<ByteBuffer, Admitted> ADMITTED = new LinkedHashMap<>(16, 0.75f, true);
    private static long admittedHeld;
    private static volatile byte[] safeFont;
    private static volatile Memory lwjgl;

    private FontGuard() {
    }

    // Caller closes and frees. Null stream selects safe typeface.
    public static ByteBuffer admit(InputStream in) throws IOException {
        return admit(in, FontSafetyGate.maxFileBytes(), FontGuard::lwjgl, FontGuard::safeFont);
    }

    // Canonical face or safe typeface; content, not size hint, decides.
    static byte[] admitBytes(InputStream in, long sizeHint) throws IOException {
        return admittedBytes(in, FontSafetyGate.maxFileBytes(), sizeHint, FontGuard::safeFont);
    }

    static ByteBuffer admit(InputStream in, int cap, Supplier<Memory> memories, Supplier<byte[]> safes)
            throws IOException {
        byte[] admitted = admittedBytes(in, cap, 0L, safes);
        Memory memory = memories.get();
        ByteBuffer buffer = memory.alloc(admitted.length);
        if (buffer == null) {
            throw new IllegalStateException("could not allocate " + admitted.length + " bytes");
        }
        try {
            buffer.put(admitted).flip();
            return buffer;
        } catch (RuntimeException | Error failed) {
            freeAfterFailure(memory, buffer, failed);
            throw failed;
        }
    }

    // The cache shares this array: never write to it.
    private static byte[] admittedBytes(InputStream in, int cap, long sizeHint, Supplier<byte[]> safes)
            throws IOException {
        byte[] bytes;
        try {
            bytes = in == null ? null : readBounded(in, cap, sizeHint);
        } catch (IOException unreadable) {
            return replacement(safes, "resource could not be read");
        } catch (OutOfMemoryError tooBig) {
            return replacement(safes, "out of memory while reading resource");
        }
        if (in == null || bytes == null || bytes.length == 0) {
            return replacement(safes, bytes == null && in != null ? "resource exceeds the byte limit"
                    : "resource is missing or empty");
        }
        ByteBuffer key = ByteBuffer.wrap(digest(bytes));
        Admitted known = recall(key);
        if (known == null) {
            Result result = FontSafetyGate.check(bytes, Policy.STRIP_ALL_BYTECODE);
            if (!result.allowed()) {
                return replacement(safes, result.verdict() + ": " + result.detail());
            }
            known = new Admitted(result.sanitized(), result.detail());
            remember(key, known);
        }
        LOGGER.info("Sandpaper canonicalized a TrueType font ({}).", known.detail());
        return known.canonical();
    }

    private static Admitted recall(ByteBuffer key) {
        synchronized (ADMITTED) {
            return ADMITTED.get(key);
        }
    }

    private static void remember(ByteBuffer key, Admitted admitted) {
        int size = admitted.canonical().length;
        if (size > CACHE_BYTES) {
            return;
        }
        synchronized (ADMITTED) {
            Admitted raced = ADMITTED.put(key, admitted);
            admittedHeld += size - (raced == null ? 0 : raced.canonical().length);
            var eldest = ADMITTED.values().iterator();
            while (admittedHeld > CACHE_BYTES) {
                admittedHeld -= eldest.next().canonical().length;
                eldest.remove();
            }
        }
    }

    private static byte[] readBounded(InputStream in, int cap, long sizeHint) throws IOException {
        if (cap < 0) {
            return null;
        }
        byte[] chunk = new byte[(int) Math.min(sizeHint > 0L ? sizeHint : INITIAL_BYTES, cap)];
        ArrayList<byte[]> filled = new ArrayList<>();
        int held = 0;
        int count = 0;
        while (held + count < cap) {
            if (count == chunk.length) {
                int next = in.read();
                if (next < 0) {
                    return join(filled, held, chunk, count);
                }
                filled.add(chunk);
                held += count;
                chunk = new byte[Math.min(Math.max(INITIAL_BYTES, Math.min(held, CHUNK_BYTES)), cap - held)];
                chunk[0] = (byte) next;
                count = 1;
            }
            if (held + count == cap) {
                break;
            }
            int got = in.read(chunk, count, chunk.length - count);
            if (got < 0) {
                return join(filled, held, chunk, count);
            }
            if (got == 0) {
                int next = in.read();
                if (next < 0) {
                    return join(filled, held, chunk, count);
                }
                chunk[count++] = (byte) next;
            } else {
                count += got;
            }
        }
        return in.read() < 0 ? join(filled, held, chunk, count) : null;
    }

    private static byte[] join(ArrayList<byte[]> filled, int held, byte[] last, int count) {
        if (filled.isEmpty()) {
            return count == last.length ? last : Arrays.copyOf(last, count);
        }
        byte[] all = new byte[held + count];
        int at = 0;
        for (byte[] chunk : filled) {
            System.arraycopy(chunk, 0, all, at, chunk.length);
            at += chunk.length;
        }
        System.arraycopy(last, 0, all, at, count);
        return all;
    }

    private static byte[] replacement(Supplier<byte[]> safes, String reason) throws IOException {
        byte[] safe = safes.get();
        if (safe == null) {
            throw new IOException("Sandpaper refused a font (" + reason + ") and has no safe typeface");
        }
        LOGGER.warn("Sandpaper refused a font ({}) and used its safe typeface.", reason);
        return safe;
    }

    private static void freeAfterFailure(Memory memory, ByteBuffer buffer, Throwable failed) {
        try {
            buffer.clear();
            memory.free(buffer);
        } catch (RuntimeException | Error alsoFailed) {
            if (alsoFailed != failed) {
                failed.addSuppressed(alsoFailed);
            }
        }
    }

    static Memory lwjgl() {
        Memory known = lwjgl;
        if (known == null) {
            known = new Lwjgl();
            lwjgl = known;
        }
        return known;
    }

    private static byte[] safeFont() {
        byte[] known = safeFont;
        if (known == null) {
            known = loadSafeFont(FontGuard.class.getResourceAsStream(SAFE_FONT));
            known = known == null ? new byte[0] : known;
            safeFont = known;
        }
        return known.length == 0 ? null : known;
    }

    // Null means the bundled asset could not be opened.
    static byte[] loadSafeFont(InputStream in) {
        if (in == null) {
            LOGGER.error("Sandpaper's safe typeface is missing from the mod.");
            return null;
        }
        try (in) {
            byte[] bytes = readBounded(in, SAFE_BYTES, SAFE_BYTES);
            if (bytes == null || bytes.length != SAFE_BYTES
                    || !SAFE_SHA256.equals(HexFormat.of().formatHex(digest(bytes)))) {
                LOGGER.error("Sandpaper's safe typeface does not match its packaged size and digest.");
                return null;
            }
            return bytes;
        } catch (IOException unreadable) {
            LOGGER.error("Sandpaper's safe typeface could not be verified.", unreadable);
            return null;
        }
    }

    private static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is not available", missing);
        }
    }
}

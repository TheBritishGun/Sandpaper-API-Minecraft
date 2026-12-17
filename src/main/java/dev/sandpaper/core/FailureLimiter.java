package dev.sandpaper.core;

import java.util.concurrent.TimeUnit;

// One key's lines; later calls inside the window are counted.
public final class FailureLimiter {

    public static final long WINDOW_NANOS = TimeUnit.SECONDS.toNanos(60);

    private final String key;
    private long lastWrittenNanos;
    private long suppressed;
    private boolean written;

    public FailureLimiter(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    // 0 writes, -1 suppresses, a count releases that many.
    public synchronized long admit(long nowNanos) {
        if (!written) {
            written = true;
            lastWrittenNanos = nowNanos;
            return 0L;
        }
        if (nowNanos - lastWrittenNanos < WINDOW_NANOS) {
            suppressed++;
            return -1L;
        }
        long released = suppressed;
        suppressed = 0L;
        lastWrittenNanos = nowNanos;
        return released;
    }
}

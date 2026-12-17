package dev.sandpaper.client.gui.theme;

import java.nio.ByteBuffer;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

// Hands a sheet compose to a worker; drops stale sheets.
final class SandedHandoff {

    static final long LOST_NS = 1_000_000_000L;

    interface Lane {
        boolean submit(Supplier<ByteBuffer> compute, Consumer<ByteBuffer> apply, Runnable dropped,
                Consumer<ByteBuffer> computedDropped);
    }

    // The worker lane; null keeps every compose inline.
    private static volatile Lane shared;

    static void useLane(Lane lane) {
        shared = lane;
    }

    static Lane sharedLane() {
        return shared;
    }

    private final IntSupplier liveEpoch;
    private int generation;
    private int job;
    // Newest sheet applied; a later job supersedes a lost one.
    private int appliedJob;
    private boolean inFlight;
    private long startedAt;

    SandedHandoff(IntSupplier liveEpoch) {
        this.liveEpoch = liveEpoch;
    }

    // Any sheet still on a worker is stale after this.
    void invalidate() {
        generation++;
    }

    boolean busy(long now) {
        if (inFlight && now - startedAt >= LOST_NS) {
            inFlight = false;
        }
        return inFlight;
    }

    // False means the caller composes inline. Done: buffer is free.
    boolean submit(Lane lane, long now, Supplier<ByteBuffer> compute, Consumer<ByteBuffer> apply, Runnable done) {
        if (lane == null) {
            return false;
        }
        int mine = ++job;
        int gen = generation;
        int epoch = liveEpoch.getAsInt();
        Consumer<ByteBuffer> landed = sheet -> {
            if (mine == job) {
                inFlight = false;
            }
            // A newer sheet wins; this frees a lost job's buffer.
            if (sheet != null && mine - appliedJob > 0 && gen == generation
                    && epoch == liveEpoch.getAsInt()) {
                appliedJob = mine;
                apply.accept(sheet);
            }
            done.run();
        };
        Runnable dropped = () -> {
            if (mine == job) {
                inFlight = false;
            }
            done.run();
        };
        inFlight = true;
        startedAt = now;
        boolean queued;
        try {
            queued = lane.submit(compute, landed, dropped, sheet -> dropped.run());
            if (!queued) {
                done.run();
            }
        } catch (RuntimeException refused) {
            queued = false;
            // A lane that throws owns nothing; free the buffer once.
            done.run();
        }
        if (!queued && mine == job) {
            inFlight = false;
        }
        return queued;
    }
}

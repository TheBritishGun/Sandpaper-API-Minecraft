package dev.sandpaper.client.gui.theme;

import dev.sandpaper.Sandpaper;
import dev.sandpaper.api.theme.TritiumLight;
import dev.sandpaper.config.SandpaperConfig;
import dev.sandpaper.core.Handle;
import dev.sandpaper.core.JobSpec;
import dev.sandpaper.core.Lane;
import dev.sandpaper.core.Scheduler;
import dev.sandpaper.core.WorkPool;
import java.util.Objects;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SpecialWorkbench {

    private static final Logger LOGGER = LoggerFactory.getLogger(Sandpaper.MOD_ID);
    private static final String WORK_OWNER = "sandpaper-workbench";
    // Compose results land after drawing; the next frame shows them.
    public static final String SANDED_OWNER = "sandpaper-sanded";
    private static final SandedHandoff.Lane COMPOSE_LANE = (compute, apply, dropped, computedDropped) -> {
        WorkPool pool = readyPool();
        return pool != null && pool.submit(SANDED_OWNER, compute, apply, null, dropped, computedDropped);
    };
    private static final long RETRY_WINDOW_NS = 2_000_000_000L;
    private static final JobSpec RETRY_SAVE = JobSpec.everyMillis(Lane.TICK, 50)
            .withOwner(WORK_OWNER).withLabel("retry sanding trail save");
    private static Persistence livePersistence;
    private static SpecialWorkbench liveRead;
    private static String liveReadTrail;
    private static long builds;

    private final SandingBlock block = new SandingBlock();
    private final SandingMask mask;
    private final TritiumLight light = new TritiumLight();
    private final Persistence persistence;
    private boolean strokeCommitted;
    private boolean trailSeen;

    public SpecialWorkbench(SandpaperConfig config) {
        this(bindConfig(config));
    }

    SpecialWorkbench(SandpaperConfig config, WorkPool pool) {
        this(config == null ? null : new Persistence(config, false, pool));
    }

    private SpecialWorkbench(Persistence persistence) {
        builds++;
        SandedHandoff.useLane(COMPOSE_LANE);
        this.persistence = persistence;
        mask = persistence == null ? new SandingMask() : persistence.mask;
        strokeCommitted = !mask.isClear();
        trailSeen = persistence == null || persistence.pendingTrail == null;
        if (persistence != null) {
            persistence.restorePosition(block);
        }
    }

    public static SpecialWorkbench forLiveConfig() {
        SandpaperConfig live = currentLiveConfig();
        Persistence bound = bindLive(live);
        String trail = live == null ? null : live.sandingTrail;
        SpecialWorkbench held = liveRead;
        if (held != null && held.persistence == bound && Objects.equals(trail, liveReadTrail)) {
            return held;
        }
        SpecialWorkbench built = new SpecialWorkbench(bound);
        liveRead = built;
        liveReadTrail = trail;
        return built;
    }

    public static void flushPendingLive() {
        if (livePersistence != null) {
            livePersistence.flushPending();
        }
    }

    static long builds() {
        return builds;
    }

    private static Persistence bindConfig(SandpaperConfig config) {
        if (config == null) {
            return null;
        }
        return config == currentLiveConfig() ? bindLive(config) : new Persistence(config, false);
    }

    private static Persistence bindLive(SandpaperConfig live) {
        if (livePersistence != null && (livePersistence.config != live || livePersistence.retired)) {
            livePersistence.retire();
            livePersistence = null;
        }
        if (live != null && livePersistence == null) {
            livePersistence = new Persistence(live, true);
        }
        return livePersistence;
    }

    private static WorkPool readyPool() {
        try {
            return Sandpaper.isReady() ? Sandpaper.workPool() : null;
        } catch (LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    private static SandpaperConfig currentLiveConfig() {
        try {
            return Sandpaper.config();
        } catch (LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    public SandingBlock block() {
        return block;
    }

    public SandingMask mask() {
        return mask;
    }

    public TritiumLight light() {
        return light;
    }

    // Set at stroke release; a loaded trail also counts.
    boolean strokeCommitted() {
        if (!trailSeen && persistence.pendingTrail == null) {
            trailSeen = true;
            strokeCommitted |= !mask.isClear();
        }
        return strokeCommitted;
    }

    // Called on the drag release that ends a stroke.
    void noteStrokeReleased() {
        strokeCommitted = true;
    }

    public void persist() {
        if (Sandpaper.isReady()) {
            persist(Sandpaper.workPool(), Sandpaper.scheduler(), () -> Sandpaper.saveInBackground(() -> { }));
        } else {
            persist(null, null, () -> { });
        }
    }

    void persist(WorkPool pool, Scheduler scheduler, Runnable save) {
        if (persistence != null) {
            persistence.request(block.x(), block.y(), pool, scheduler, save);
        }
    }

    public void clearSanding() {
        if (persistence != null) {
            persistence.discardLoad();
        }
        trailSeen = true;
        mask.clear();
        strokeCommitted = false;
        persist();
    }

    private record Snapshot(double x, double y, int maskVersion, byte[] bytes, Runnable save) {
        String encode() {
            return SandingMask.encode(bytes);
        }
    }

    private static final class Persistence {
        private final SandpaperConfig config;
        private final SandingMask mask = new SandingMask();
        private final boolean liveBound;
        private Snapshot latest;
        private boolean encoding;
        private boolean retired;
        private long requestedAt;
        private Handle retry;
        // Set while the saved trail decodes on a worker.
        private String pendingTrail;

        private Persistence(SandpaperConfig config, boolean liveBound) {
            this(config, liveBound, readyPool());
        }

        private Persistence(SandpaperConfig config, boolean liveBound, WorkPool pool) {
            this.config = config;
            this.liveBound = liveBound;
            String trail = config.sandingTrail;
            if (trail == null || trail.isEmpty() || pool == null) {
                mask.decode(trail);
                return;
            }
            pendingTrail = trail;
            boolean queued = pool.submit(WORK_OWNER, () -> SandingMask.load(trail), this::landTrail, null,
                    this::loadNow, this::landTrail);
            if (!queued) {
                // Inline decode; a listener here would re-enter the live bind.
                pendingTrail = null;
                mask.decode(trail);
            }
        }

        private void landTrail(SandingMask.Loaded decoded) {
            if (pendingTrail == null) {
                return;
            }
            pendingTrail = null;
            if (decoded != null) {
                mask.adopt(decoded);
            }
            if (!mask.isClear()) {
                // The rule was asked before this trail landed; ask again.
                SpecialCenterpiece.savedTrailLanded();
            }
        }

        // Decodes here when the worker has not landed.
        private void loadNow() {
            String trail = pendingTrail;
            if (trail != null) {
                landTrail(SandingMask.load(trail));
            }
        }

        private void discardLoad() {
            pendingTrail = null;
        }

        private void restorePosition(SandingBlock block) {
            if (latest != null) {
                block.moveTo(latest.x(), latest.y());
            } else {
                block.moveTo(config.sandingBlockX, config.sandingBlockY);
            }
        }

        private boolean active() {
            if (liveBound && !retired && config != currentLiveConfig()) {
                retire();
            }
            return !retired;
        }

        private void retire() {
            retired = true;
            latest = null;
            stopRetry();
        }

        private void request(double x, double y, WorkPool pool, Scheduler scheduler, Runnable save) {
            if (!active()) {
                return;
            }
            loadNow();
            latest = new Snapshot(x, y, mask.version(), mask.snapshot(), save);
            requestedAt = System.nanoTime();
            if (pool == null) {
                adopt(latest, latest.encode());
            } else if (!encoding && !submit(pool, scheduler)) {
                retryOrReport(pool, scheduler);
            }
        }

        private boolean submit(WorkPool pool, Scheduler scheduler) {
            Snapshot snapshot = latest;
            Consumer<String> finished = trail -> complete(snapshot, trail, pool, scheduler);
            encoding = true;
            boolean accepted = pool.submit(WORK_OWNER, snapshot::encode, finished, null,
                    () -> complete(snapshot, null, pool, scheduler), finished);
            if (encoding) {
                if (accepted) {
                    stopRetry();
                } else {
                    encoding = false;
                }
            }
            return accepted;
        }

        private void complete(Snapshot snapshot, String trail, WorkPool pool, Scheduler scheduler) {
            encoding = false;
            if (latest == null || !active()) {
                return;
            }
            if (trail != null && latest == snapshot) {
                adopt(snapshot, trail);
            } else if (trail == null || !submit(pool, scheduler)) {
                retryOrReport(pool, scheduler);
            }
        }

        private void retryOrReport(WorkPool pool, Scheduler scheduler) {
            if (latest == null || !active()) {
                stopRetry();
            } else if (scheduler == null || System.nanoTime() - requestedAt >= RETRY_WINDOW_NS) {
                stopRetry();
                LOGGER.warn("The work pool could not finish the sanding trail save.");
            } else if (retry == null || retry.isCancelled()) {
                retry = scheduler.register(RETRY_SAVE, tick -> {
                    if (latest == null || !active()) {
                        stopRetry();
                    } else if (System.nanoTime() - requestedAt >= RETRY_WINDOW_NS) {
                        stopRetry();
                        LOGGER.warn("The work pool could not finish the sanding trail save.");
                    } else {
                        submit(pool, scheduler);
                    }
                });
            }
        }

        private void flushPending() {
            if (active() && latest != null) {
                stopRetry();
                adopt(latest, latest.encode());
            }
        }

        private void stopRetry() {
            if (retry != null) {
                retry.cancel();
                retry = null;
            }
        }

        private void adopt(Snapshot snapshot, String trail) {
            stopRetry();
            if (trail.length() > SandingMask.MAX_ENCODED_LENGTH) {
                // Keep any strokes drawn while this snapshot was encoding.
                if (mask.version() == snapshot.maskVersion()) {
                    mask.decode(config.sandingTrail);
                }
                latest = null;
                LOGGER.warn("The sanding trail exceeds the settings store limit.");
                return;
            }
            config.sandingBlockX = snapshot.x();
            config.sandingBlockY = snapshot.y();
            config.sandingTrail = trail;
            latest = null;
            snapshot.save().run();
        }
    }
}

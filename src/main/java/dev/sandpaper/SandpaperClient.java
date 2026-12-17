package dev.sandpaper;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.sandpaper.client.SandpaperKeys;
import dev.sandpaper.client.font.SandpaperFonts;
import dev.sandpaper.client.gui.theme.SpecialWorkbench;
import dev.sandpaper.client.vk.LiveBridge;
import dev.sandpaper.client.vk.VkBridgeInstall;
import dev.sandpaper.client.vk.port263.PearlFramePort;
import dev.sandpaper.config.SandpaperConfig;
import dev.sandpaper.core.FrameBudget;
import dev.sandpaper.core.Handle;
import dev.sandpaper.core.JobSpec;
import dev.sandpaper.core.Lane;
import dev.sandpaper.core.MenuFrame;
import dev.sandpaper.core.RenderCoreGuard;
import dev.sandpaper.core.Priority;
import dev.sandpaper.core.Scheduler;
import dev.sandpaper.core.WorkPool;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.LongConsumer;
import java.util.stream.Collectors;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
public final class SandpaperClient implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger(Sandpaper.MOD_ID);
    private static final String BUILD_RECORD = "/sandpaper-build.json";
    private static final int BUILD_RECORD_BYTES = 1024;
    private static final int APPLIES_PER_SLICE = 4;
    private static final int REFRESH_RATE_POLL_FRAMES = 300;
    private static final int RENDER_CORE_SAMPLE_FRAMES = 60;
    private static volatile SandpaperClient frameClient;
    private final Scheduler scheduler = Sandpaper.scheduler();
    private WorkPool workPool;
    private Handle applyResults;
    private FrameBudget renderBudget;
    private FrameBudget tickBudget;
    // Menu pump runs unless the property turns it off.
    private static final boolean MENU_PUMP_ENABLED =
            !"off".equals(System.getProperty("sandpaper.menuPump", ""));
    private final FrameBudget menuFrames = new FrameBudget(MenuFrame.TARGET_NANOS, 1.0, 0L, 0L);
    private long tickStartNanos;
    private long tickPumpNanos;
    private int framesSinceRefreshRatePoll = REFRESH_RATE_POLL_FRAMES;
    private int framesSinceCoreSample = RENDER_CORE_SAMPLE_FRAMES;
    private int lastFramerateLimit = -1;
    private int lastRefreshRate = -1;
    private boolean lastVsync;
    private long applyTick;
    private static final SandpaperConfig SCHEDULING = new SandpaperConfig().normalise();
    static SandpaperConfig scheduling() {
        return SCHEDULING;
    }
    private long nextApplyTick() {
        // Stops at the last safe tick id.
        if (applyTick < Long.MAX_VALUE - 1L) {
            applyTick++;
        }
        return applyTick;
    }
    @Override
    public void onInitializeClient() {
        LOGGER.info("Sandpaper is up: {}.",
                buildIdentity());
        // Installs the Vulkan bridge once, on the render thread.
        if (RenderSystem.isOnRenderThread()) {
            VkBridgeInstall.install(new LiveBridge(PearlFramePort.INSTANCE));
        }
        Sandpaper.loadConfig(FabricLoader.getInstance().getConfigDir().resolve("sandpaper.json"));
        RenderCoreGuard.install(RenderCoreGuard.forThisMachine(message -> LOGGER.warn(message)));
        SandpaperConfig config = scheduling();
        workPool = config.workerThreads > 0
                ? new WorkPool(config.workerThreads, config.queueCapacity)
                : new WorkPool(WorkPool.defaultThreads(), config.queueCapacity);
        tickBudget = tickBudgetFor(config);
        renderBudget = budgetFor(0, 0, 0, config);
        Sandpaper.install(workPool);
        Sandpaper.warmInBackground(workPool, SandpaperFonts::warm);
        SandpaperKeys.register();
        // Pauses itself when there is nothing to apply.
        applyResults = registerDrain(scheduler,
                JobSpec.everyPump(Lane.TICK)
                        .withPriority(Priority.HIGH)
                        .neverDrop()
                        .withLabel("sandpaper-apply-results"),
                remaining -> {
                    long deadline = System.nanoTime() + remaining;
                    long tickId = nextApplyTick();
                    int appliesLeft = scheduling().applyPerTick;
                    do {
                        int slice = Math.min(APPLIES_PER_SLICE, appliesLeft);
                        int drained = workPool.drainCompleted(slice, tickId);
                        if (drained == 0) {
                            break;
                        }
                        appliesLeft -= drained;
                    } while (appliesLeft > 0 && workPool.hasPending() && System.nanoTime() - deadline < 0L);
                    while (appliesLeft > 0 && workPool.hasPendingDrops() && System.nanoTime() - deadline < 0L) {
                        int slice = Math.min(APPLIES_PER_SLICE, appliesLeft);
                        int drainedDrops = workPool.drainDropped(slice);
                        if (drainedDrops == 0) {
                            break;
                        }
                        appliesLeft -= drainedDrops;
                    }
                    if (!workPool.hasPending()) {
                        applyResults.setPaused(true);
                        if (workPool.hasPending()) {
                            applyResults.setPaused(false);
                        }
                    }
                });
        workPool.wakeOnResult(this::resumeApplyResults);
        // Opted-in results drain on RENDER; tick keeps the rest.
        workPool.applyOnRenderBudgeted("sandpaper-render");
        var renderDrain = workPool.applyOnRenderBudgeted(SpecialWorkbench.SANDED_OWNER);
        registerDrain(scheduler,
                JobSpec.everyPump(Lane.RENDER)
                        .withPriority(Priority.HIGH)
                        .neverDrop()
                        .withLabel("sandpaper-apply-results-render"),
                renderDrain);
        ClientTickEvents.START_CLIENT_TICK.register(this::onStartTick);
        ClientTickEvents.END_CLIENT_TICK.register(this::onEndTick);
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            frameClient = null;
            drainShutdownWork();
            SpecialWorkbench.flushPendingLive();
            try {
                Sandpaper.flushBackgroundSave();
            } finally {
                try {
                    // One 1000 ms bound: close waits once, then interrupts.
                    workPool.close();
                    drainShutdownWork();
                } finally {
                    Sandpaper.flushBackgroundSave();
                }
            }
        });
        SandpaperDebugHud.register(scheduler, workPool, this);
        frameClient = this;
    }
    static Handle registerDrain(Scheduler scheduler, JobSpec spec, LongConsumer drain) {
        return scheduler.registerValues(spec, (since, pumps, catchUp, remaining, runs) -> drain.accept(remaining));
    }

    private void drainShutdownWork() {
        for (int i = 0; i < 64 && workPool.hasPending(); i++) {
            workPool.drainCompleted(Integer.MAX_VALUE);
        }
    }
    private void resumeApplyResults() {
        if (applyResults.isPaused()) {
            applyResults.setPaused(false);
        }
    }
    private void onStartTick(Minecraft client) {
        tickStartNanos = System.nanoTime();
    }
    private void onEndTick(Minecraft client) {
        long tickEndNanos = System.nanoTime();
        if (tickStartNanos != 0L) {
            tickBudget.sample(tickEndNanos - tickStartNanos + tickPumpNanos);
        }
        scheduler.pump(Lane.TICK, tickBudget.budgetNanos());
        tickPumpNanos = System.nanoTime() - tickEndNanos;
        Sandpaper.retryBackgroundSave();
    }
    public static void onRenderedFrame(Minecraft client) {
        SandpaperClient ready = frameClient;
        if (ready != null) {
            ready.onFrame(client);
        }
    }
    private void onFrame(Minecraft client) {
        sampleRenderCoreIfDue();
        boolean worldLoaded = client.level != null;
        if (!worldLoaded && !MenuFrame.shouldPump(worldLoaded, MENU_PUMP_ENABLED)) {
            return;
        }
        long budget;
        if (worldLoaded) {
            retargetIfFramerateChanged(client);
            renderBudget.sample(client.getFrameTimeNs());
            budget = renderBudget.budgetNanos();
        } else {
            budget = menuBudgetNanos(client.getFrameTimeNs());
        }
        scheduler.pump(Lane.RENDER, budget);
    }
    private void sampleRenderCoreIfDue() {
        if (framesSinceCoreSample < RENDER_CORE_SAMPLE_FRAMES) {
            framesSinceCoreSample++;
            return;
        }
        framesSinceCoreSample = 0;
        RenderCoreGuard.sample();
    }
    private long menuBudgetNanos(long frameNanos) {
        menuFrames.sample(frameNanos);
        SandpaperConfig config = scheduling();
        long floor = config.floorNanos();
        long ceiling = Math.max(floor, config.renderCeilingNanos());
        return MenuFrame.budgetNanos(menuFrames.smoothedFrameNanos(), config.renderShare, floor, ceiling);
    }
    private void retargetIfFramerateChanged(Minecraft client) {
        if (framesSinceRefreshRatePoll < REFRESH_RATE_POLL_FRAMES) {
            framesSinceRefreshRatePoll++;
            return;
        }
        Window window = client.getWindow();
        if (client.options == null || window == null) {
            return;
        }
        framesSinceRefreshRatePoll = 1;
        VideoMode mode = window.getActiveVideoMode();
        if (mode == null) {
            Monitor monitor = window.findBestMonitor();
            mode = monitor == null ? null : monitor.currentMode();
        }
        int refreshRateHz = refreshRateOf(mode);
        int limit = client.options.framerateLimit().get();
        boolean vsync = client.options.enableVsync().get();
        if (limit != lastFramerateLimit || refreshRateHz != lastRefreshRate || vsync != lastVsync) {
            lastFramerateLimit = limit;
            lastRefreshRate = refreshRateHz;
            lastVsync = vsync;
            renderBudget = budgetFor(pacedFramerate(limit, vsync, refreshRateHz),
                    limit, refreshRateHz, scheduling());
        }
    }
    private static boolean isRealCap(int limit, int cutoff) {
        return limit > 0 && limit < cutoff;
    }
    static int refreshRateOf(VideoMode mode) {
        if (mode == null) {
            return 0;
        }
        return Math.round(mode.getRefreshRate());
    }
    // Paced framerate from limit, vsync and refresh.
    private static int pacedFramerate(int limit, boolean vsync, int refreshRateHz) {
        if (refreshRateHz <= 0) {
            return limit;
        }
        boolean limited = isRealCap(limit, Options.UNLIMITED_FRAMERATE_CUTOFF);
        if (!limited) {
            return refreshRateHz;
        }
        return vsync ? Math.min(limit, refreshRateHz) : limit;
    }
    // Never throws; the result is for printing, not parsing.
    private static String buildIdentity() {
        try (InputStream in = SandpaperClient.class.getResourceAsStream(BUILD_RECORD)) {
            if (in == null) {
                return "no " + BUILD_RECORD + " on the classpath ("
                        + "source checkout, not a built jar)";
            }
            return new String(in.readNBytes(BUILD_RECORD_BYTES), StandardCharsets.UTF_8)
                    .lines()
                    .map(String::strip)
                    .collect(Collectors.joining(" "));
        } catch (IOException | RuntimeException unreadable) {
            return BUILD_RECORD + " on the classpath, unreadable: "
                    + unreadable;
        }
    }
    private static FrameBudget budgetFor(int pacedLimit, int limit, int refreshRateHz,
            SandpaperConfig config) {
        boolean capped = isRealCap(limit, Options.UNLIMITED_FRAMERATE_CUTOFF);
        long target;
        if (capped) {
            target = 1_000_000_000L / pacedLimit;
        } else if (refreshRateHz > 0) {
            target = 1_000_000_000L / refreshRateHz;
        } else {
            target = 16_666_666L;
        }
        long ceiling = Math.max(config.floorNanos(), config.renderCeilingNanos());
        return new FrameBudget(target, config.renderShare, config.floorNanos(), ceiling);
    }
    private static FrameBudget tickBudgetFor(SandpaperConfig config) {
        long ceiling = Math.max(config.floorNanos(), config.tickCeilingNanos());
        return new FrameBudget(50_000_000L, config.tickShare, config.floorNanos(), ceiling);
    }
    FrameBudget renderBudget() {
        return renderBudget;
    }
    FrameBudget tickBudget() {
        return tickBudget;
    }
}

package dev.sandpaper;
import dev.sandpaper.core.Scheduler;
import dev.sandpaper.config.SandpaperConfig;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import dev.sandpaper.core.StartupWarmup;
import dev.sandpaper.core.WorkPool;
public final class Sandpaper {
    public static final String MOD_ID = "sandpaper";
    private static final org.slf4j.Logger LOGGER =
            org.slf4j.LoggerFactory.getLogger(MOD_ID);
    static {
        dev.sandpaper.core.CoreLog.install(
                (message, thrown) -> LOGGER.error(message, thrown));
        dev.sandpaper.core.CoreLog.installVerbose(LOGGER::info);
    }
    private static final Object CONFIG_LOCK = new Object();
    private static volatile SandpaperConfig config = new SandpaperConfig();
    private static volatile Path configPath;
    private static final Scheduler SCHEDULER = new Scheduler();
    private static volatile WorkPool workPool;
    private static Thread installWatchdog;
    private static boolean watchdogRearmNeeded;
    private static final long INSTALL_DEADLINE_MILLIS = 30_000L;
    private Sandpaper() {
    }
    public static Scheduler scheduler() {
        if (workPool == null) {
            armInstallWatchdog();
        }
        return SCHEDULER;
    }
    public static WorkPool workPool() {
        WorkPool p = workPool;
        if (p == null) {
            throw new IllegalStateException(
                    "Sandpaper's work pool is not installed yet. "
                            + "Submit from a scheduled job "
                            + "or a screen, "
                            + "not mod init.");
        }
        return p;
    }
    public static dev.sandpaper.config.SandpaperConfig config() {
        return config;
    }
    public static boolean save() {
        Path path;
        SandpaperConfig live;
        synchronized (CONFIG_LOCK) {
            path = configPath;
            live = config;
        }
        if (path == null) {
            LOGGER.error("No settings path is set yet; "
                    + "nothing was saved.");
            return false;
        }
        dev.sandpaper.core.CoreLog.setVerbose(live.verboseLogging);
        if (live.unreadable != null) {
            LOGGER.error("{} could not be read "
                    + "at startup ({}); "
                    + "move or fix it and restart "
                    + "to save.", path, live.unreadable);
            return false;
        }
        BackgroundSave superseded = null;
        BackgroundSave completed = null;
        boolean retry = false;
        boolean quiet;
        long deadline = System.nanoTime() + BACKGROUND_SAVE_WAIT_NANOS;
        synchronized (backgroundSaveOut) {
            quiet = awaitSaveTurn(deadline);
            if (quiet) {
                backgroundSaveFlushing = true;
                quiet = awaitBackgroundWrite(deadline);
                if (quiet) {
                    backgroundSaveBarrier++;
                    superseded = takeLatestBackgroundSave();
                    backgroundSaveActive = null;
                } else {
                    BackgroundSave active = backgroundSaveActive;
                    if (active != null && active.finished && !active.writing) {
                        completed = active;
                        backgroundSaveActive = null;
                        if (backgroundSaveWaiting.get() == null) {
                            backgroundSaveResult = active.succeeded;
                            backgroundSaveOut.set(false);
                        }
                    }
                    retry = backgroundSaveActive == null && backgroundSaveWaiting.get() != null;
                    releaseSaveTurn();
                }
            }
        }
        if (!quiet) {
            LOGGER.error("Timed out or interrupted while waiting to save settings to {}.", path);
            if (retry) {
                retryBackgroundSave();
            } else if (completed != null && !completed.succeeded) {
                completed.onFailure.run();
            }
            return false;
        }
        boolean saved = false;
        try {
            reportSaveCorrections(path, live.normaliseAndListCorrections());
            live.save(path);
            saved = true;
        } catch (java.io.IOException | RuntimeException failed) {
            LOGGER.error("could not write its settings to {}.", path, failed);
        } finally {
            synchronized (backgroundSaveOut) {
                if (superseded != null) {
                    backgroundSaveResult = saved;
                }
                backgroundSaveOut.set(false);
                releaseSaveTurn();
            }
        }
        if (!saved && superseded != null) {
            superseded.onFailure.run();
        }
        return saved;
    }
    private static void reportSaveCorrections(java.nio.file.Path path,
            java.util.List<String> corrections) {
        for (String corrected : corrections) {
            LOGGER.warn("Changed an invalid setting before saving to {}: "
                    + "{}.", path, corrected);
        }
    }
    private static final long BACKGROUND_SAVE_WAIT_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final int MAX_BACKGROUND_SAVE_RETRIES = 20;
    private static final AtomicBoolean backgroundSaveOut = new AtomicBoolean();
    private static final AtomicReference<BackgroundSave> backgroundSaveWaiting = new AtomicReference<>();
    private static BackgroundSave backgroundSaveActive;
    private static boolean backgroundSaveFlushing;
    private static long backgroundSaveBarrier;
    private static volatile boolean backgroundSaveResult = true;
    private static volatile java.util.function.UnaryOperator<Runnable>
            backgroundSaveFailureCarrier = java.util.function.UnaryOperator.identity();

    private static final class BackgroundSave {
        final SandpaperConfig copy;
        final Path path;
        final Runnable onFailure;
        final WorkPool pool;
        boolean writing;
        boolean finished;
        boolean succeeded;
        boolean abandoned;
        int retries;

        BackgroundSave(SandpaperConfig copy, Path path, Runnable onFailure, WorkPool pool) {
            this.copy = copy;
            this.path = path;
            this.onFailure = onFailure;
            this.pool = pool;
        }
    }

    public static void carryBackgroundSaveFailures(
            java.util.function.UnaryOperator<Runnable> backToTheSaveThatStartedThem) {
        backgroundSaveFailureCarrier = backToTheSaveThatStartedThem == null
                ? java.util.function.UnaryOperator.identity() : backToTheSaveThatStartedThem;
    }
    public static boolean hasPendingBackgroundSave() {
        return backgroundSaveOut.get();
    }
    public static boolean lastBackgroundSaveSucceeded() {
        return backgroundSaveResult;
    }
    public static boolean saveInBackground(Runnable onFailure) {
        Objects.requireNonNull(onFailure, "onFailure");
        return saveInBackground(onFailure, workPool());
    }
    static boolean saveInBackground(Runnable onFailure, WorkPool pool) {
        Objects.requireNonNull(onFailure, "onFailure");
        Objects.requireNonNull(pool, "pool");
        Runnable carried = backgroundSaveFailureCarrier.apply(onFailure);
        Runnable failed = carried == null ? onFailure : carried;
        Path path;
        SandpaperConfig live;
        synchronized (CONFIG_LOCK) {
            path = configPath;
            live = config;
        }
        if (path == null) {
            LOGGER.error("No settings path is set yet; nothing was saved.");
            failed.run();
            return false;
        }
        dev.sandpaper.core.CoreLog.setVerbose(live.verboseLogging);
        if (live.unreadable != null) {
            LOGGER.error("Background save: {} could not be read at startup ({}); move or fix it and restart to save.",
                    path, live.unreadable);
            failed.run();
            return false;
        }
        long barrier;
        boolean accepting;
        synchronized (backgroundSaveOut) {
            barrier = backgroundSaveBarrier;
            accepting = !backgroundSaveFlushing;
        }
        if (!accepting) {
            failed.run();
            return false;
        }
        reportSaveCorrections(path, live.normaliseAndListCorrections());
        SandpaperConfig copy = new SandpaperConfig();
        copy.copyFrom(live);
        boolean accepted;
        synchronized (backgroundSaveOut) {
            accepted = !backgroundSaveFlushing && barrier == backgroundSaveBarrier;
            if (accepted) {
                if (!backgroundSaveOut.get()) {
                    backgroundSaveResult = true;
                }
                backgroundSaveWaiting.set(new BackgroundSave(copy, path, failed, pool));
                backgroundSaveOut.set(true);
            }
        }
        if (accepted) {
            retryBackgroundSave();
        } else {
            failed.run();
        }
        return accepted;
    }
    static void retryBackgroundSave() {
        while (true) {
            if (!backgroundSaveOut.get()) {
                return;
            }
            BackgroundSave save;
            synchronized (backgroundSaveOut) {
                if (backgroundSaveFlushing || backgroundSaveActive != null) {
                    return;
                }
                save = backgroundSaveWaiting.getAndSet(null);
                if (save == null) {
                    return;
                }
                backgroundSaveActive = save;
            }
            boolean skipSubmit = save.retries > 0 && save.pool.isStopping();
            boolean queued = !skipSubmit && save.pool.submit(
                    () -> writeSubmittedSave(save),
                    result -> backgroundSaveFinished(save, result),
                    () -> backgroundSaveFinished(save, false),
                    result -> backgroundSaveFinished(save, result));
            if (queued) {
                return;
            }
            boolean giveUp = false;
            boolean retryNext = false;
            synchronized (backgroundSaveOut) {
                if (backgroundSaveActive != save) {
                    return;
                }
                boolean exhausted = skipSubmit || ++save.retries >= MAX_BACKGROUND_SAVE_RETRIES;
                if (!exhausted) {
                    backgroundSaveWaiting.compareAndSet(null, save);
                    backgroundSaveActive = null;
                    return;
                }
                backgroundSaveActive = null;
                retryNext = backgroundSaveWaiting.get() != null;
                if (!retryNext) {
                    backgroundSaveResult = false;
                    backgroundSaveOut.set(false);
                    giveUp = true;
                }
            }
            if (giveUp) {
                LOGGER.error("Could not queue background settings write to {}; giving up.", save.path);
                save.onFailure.run();
                return;
            }
            if (!retryNext) {
                return;
            }
        }
    }
    private static boolean writeSubmittedSave(BackgroundSave save) {
        synchronized (backgroundSaveOut) {
            if (backgroundSaveActive != save || backgroundSaveFlushing) {
                return false;
            }
            save.writing = true;
        }
        boolean result = false;
        try {
            result = writeBackgroundCopy(save);
            return result;
        } finally {
            boolean retry = false;
            synchronized (backgroundSaveOut) {
                save.succeeded = result;
                save.finished = true;
                save.writing = false;
                if (save.abandoned) {
                    backgroundSaveActive = null;
                    retry = backgroundSaveWaiting.get() != null;
                }
                if (backgroundSaveFlushing) {
                    backgroundSaveOut.notifyAll();
                }
            }
            if (retry) {
                retryBackgroundSave();
            }
        }
    }
    private static boolean writeBackgroundCopy(BackgroundSave save) {
        try {
            save.copy.save(save.path);
            return true;
        } catch (java.io.IOException | RuntimeException failed) {
            LOGGER.error("could not write its settings to {}.", save.path, failed);
            return false;
        }
    }
    private static void backgroundSaveFinished(BackgroundSave save, boolean result) {
        boolean retry;
        synchronized (backgroundSaveOut) {
            if (backgroundSaveActive != save || backgroundSaveFlushing) {
                return;
            }
            backgroundSaveActive = null;
            retry = backgroundSaveWaiting.get() != null;
            if (!retry) {
                backgroundSaveResult = result;
                backgroundSaveOut.set(false);
            }
        }
        if (retry) {
            retryBackgroundSave();
        } else if (!result) {
            save.onFailure.run();
        }
    }
    static void flushBackgroundSave() {
        long deadline = System.nanoTime() + BACKGROUND_SAVE_WAIT_NANOS;
        boolean turn;
        synchronized (backgroundSaveOut) {
            turn = awaitSaveTurn(deadline);
            if (turn) {
                if (!backgroundSaveOut.get() && backgroundSaveActive == null) {
                    return;
                }
                backgroundSaveFlushing = true;
                backgroundSaveBarrier++;
            }
        }
        if (!turn) {
            LOGGER.error("Timed out or interrupted while waiting for a settings write at shutdown.");
            return;
        }
        BackgroundSave finalSave = null;
        boolean result = false;
        try {
            boolean quiet;
            synchronized (backgroundSaveOut) {
                quiet = awaitBackgroundWrite(deadline);
                finalSave = takeLatestBackgroundSave();
                BackgroundSave active = backgroundSaveActive;
                if (quiet || (active != null && active.finished && !active.writing)) {
                    backgroundSaveActive = null;
                } else if (active != null) {
                    active.abandoned = true;
                }
            }
            if (finalSave != null && finalSave.finished) {
                result = finalSave.succeeded;
            } else if (quiet && finalSave != null) {
                result = writeBackgroundCopy(finalSave);
            } else if (!quiet) {
                LOGGER.error("Timed out or interrupted while waiting for a settings write at shutdown.");
            }
        } finally {
            synchronized (backgroundSaveOut) {
                if (finalSave != null) {
                    backgroundSaveResult = result;
                }
                backgroundSaveOut.set(false);
                releaseSaveTurn();
            }
        }
        if (!result && finalSave != null) {
            finalSave.onFailure.run();
        }
    }
    private static BackgroundSave takeLatestBackgroundSave() {
        BackgroundSave waiting = backgroundSaveWaiting.getAndSet(null);
        if (waiting != null) {
            return waiting;
        }
        return backgroundSaveActive != null && !backgroundSaveActive.abandoned ? backgroundSaveActive : null;
    }
    private static boolean awaitSaveTurn(long deadline) {
        while (backgroundSaveFlushing) {
            if (!awaitSaveSignal(deadline)) {
                return false;
            }
        }
        return true;
    }
    private static void releaseSaveTurn() {
        backgroundSaveFlushing = false;
        backgroundSaveOut.notifyAll();
    }
    private static boolean awaitBackgroundWrite(long deadline) {
        while (backgroundSaveActive != null && backgroundSaveActive.writing) {
            if (!awaitSaveSignal(deadline)) {
                return false;
            }
        }
        return true;
    }
    private static boolean awaitSaveSignal(long deadline) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0L) {
            return false;
        }
        try {
            TimeUnit.NANOSECONDS.timedWait(backgroundSaveOut, remaining);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
    static void loadConfig(java.nio.file.Path path) {
        SandpaperConfig loaded = SandpaperConfig.load(path);
        for (String corrected : loaded.corrections) {
            LOGGER.warn("Changed an invalid value in {}: "
                    + "{}.",
                    path, corrected);
        }
        if (loaded.unreadable != null) {
            LOGGER.error("{} could not be used ("
                    + "{}). Running on default settings; saving is "
                    + "refused until it is fixed or moved.", path, loaded.unreadable);
        }
        synchronized (CONFIG_LOCK) {
            config = loaded;
            configPath = path;
        }
        dev.sandpaper.core.CoreLog.setVerbose(loaded.verboseLogging);
    }
    // Warms first-use costs off-thread; a full queue skips.
    static boolean warmInBackground(WorkPool pool, Runnable more) {
        return StartupWarmup.enqueue(pool, () -> {
            SandpaperConfig.warmSerializer();
            more.run();
        });
    }
    public static boolean isReady() {
        return workPool != null;
    }
    static synchronized void install(WorkPool p) {
        if (workPool != null) {
            LOGGER.warn("Already installed; ignoring the second install");
            return;
        }
        workPool = p;
        watchdogRearmNeeded = false;
        Thread watchdog = installWatchdog;
        if (watchdog != null) {
            watchdog.interrupt();
            installWatchdog = null;
        }
    }
    private static synchronized void armInstallWatchdog() {
        if (workPool != null) {
            return;
        }
        if (installWatchdog != null) {
            watchdogRearmNeeded = true;
            return;
        }
        watchdogRearmNeeded = false;
        Thread t = new Thread(Sandpaper::reportIfNeverInstalled, "sandpaper-install-watchdog");
        t.setDaemon(true);
        installWatchdog = t;
        t.start();
    }
    private static void reportIfNeverInstalled() {
        try {
            while (true) {
                Thread.sleep(INSTALL_DEADLINE_MILLIS);
                synchronized (Sandpaper.class) {
                    int jobs = workPool == null ? SCHEDULER.registrations() : 0;
                    if (!checkInstallWatchdog(jobs)) {
                        return;
                    }
                }
            }
        } catch (InterruptedException installed) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (Sandpaper.class) {
                clearInstallWatchdog();
            }
        }
    }
    private static boolean checkInstallWatchdog(int jobs) {
        if (workPool == null) {
            if (jobs != 0) {
                LOGGER.error("{} job(s) registered but the work pool was not installed "
                        + "after {} ms; nothing runs. Check that "
                        + "dev.sandpaper.SandpaperClient is a client entrypoint in "
                        + "sandpaper's fabric.mod.json.", jobs, INSTALL_DEADLINE_MILLIS);
            } else if (watchdogRearmNeeded) {
                watchdogRearmNeeded = false;
                return true;
            }
        }
        clearInstallWatchdog();
        return false;
    }
    private static void clearInstallWatchdog() {
        if (installWatchdog == Thread.currentThread()) {
            installWatchdog = null;
        }
    }
}

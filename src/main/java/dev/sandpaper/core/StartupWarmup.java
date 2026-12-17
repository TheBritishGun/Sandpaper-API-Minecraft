package dev.sandpaper.core;

// Internal entry point for client startup.
public final class StartupWarmup {
    private StartupWarmup() {
    }

    public static boolean enqueue(WorkPool pool, Runnable work) {
        return pool.submitWarmup(work);
    }
}

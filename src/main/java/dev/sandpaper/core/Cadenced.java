package dev.sandpaper.core;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
public final class Cadenced<T> {
    private static final AtomicLong UNNAMED = new AtomicLong();
    private static final VarHandle VALUE;
    static {
        try {
            VALUE = MethodHandles.lookup().findVarHandle(Cadenced.class, "value", Object.class);
        } catch (ReflectiveOperationException missing) {
            throw new ExceptionInInitializerError(missing);
        }
    }
    private volatile T value;
    private volatile Handle handle;
    private Cadenced(T initial) {
        this.value = initial;
    }
    public static <T> Cadenced<T> register(Scheduler scheduler, JobSpec spec,
                                           T initial, Supplier<T> compute) {
        Objects.requireNonNull(scheduler, "scheduler");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(compute, "compute");
        Cadenced<T> cadenced = new Cadenced<>(initial);
        cadenced.handle = scheduler.registerValues(spec,
                (since, pumps, catchUp, remaining, runIndex) -> cadenced.publish(compute.get()));
        return cadenced;
    }
    public static <T> Cadenced<T> everyOtherFrame(Scheduler scheduler, T initial,
                                                  Supplier<T> compute) {
        return everyOtherFrame(scheduler, initial, compute,
                "cadenced-hud-" + Long.toUnsignedString(UNNAMED.incrementAndGet()));
    }
    public static <T> Cadenced<T> everyOtherFrame(Scheduler scheduler, T initial,
                                                  Supplier<T> compute, String label) {
        return register(scheduler, JobSpec.everyPumps(Lane.RENDER, 2)
                .withLabel(label), initial, compute);
    }
    // Release pairs with the volatile read in get().
    void publish(T next) {
        VALUE.setRelease(this, next);
    }
    public T get() {
        return value;
    }
    public boolean isStopped() {
        return handle.isCancelled();
    }
    public Handle handle() {
        return handle;
    }
}

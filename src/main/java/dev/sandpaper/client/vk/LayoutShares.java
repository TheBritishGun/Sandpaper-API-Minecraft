package dev.sandpaper.client.vk;

import dev.sandpaper.api.vk.DescriptorLayout;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

// Equal layouts share one set layout and one pipeline layout.
public final class LayoutShares {

    public record Made(int result, long set, long pipelineLayout) {
    }

    public static final class Lease {
        private final DescriptorLayout key;
        private final Made made;
        private int refs = 1;

        private Lease(DescriptorLayout key, Made made) {
            this.key = key;
            this.made = made;
        }

        public int result() {
            return made.result();
        }

        public long set() {
            return made.set();
        }

        public long pipelineLayout() {
            return made.pipelineLayout();
        }
    }

    private final Map<DescriptorLayout, Lease> live = new HashMap<>();

    // Keys whose driver call runs outside the monitor.
    private final Set<DescriptorLayout> making = new HashSet<>();

    // Result zero is success; only success is kept.
    public Lease acquire(DescriptorLayout key, Supplier<Made> maker) {
        Lease found = reserve(key);
        if (found != null) {
            return found;
        }
        Lease lease = null;
        try {
            lease = new Lease(key, maker.get());
            return lease;
        } finally {
            publish(key, lease);
        }
    }

    // Null reserves the key for the caller.
    private synchronized Lease reserve(DescriptorLayout key) {
        boolean interrupted = false;
        while (making.contains(key)) {
            try {
                wait();
            } catch (InterruptedException stopped) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        Lease found = live.get(key);
        if (found != null) {
            found.refs++;
        } else {
            making.add(key);
        }
        return found;
    }

    private synchronized void publish(DescriptorLayout key, Lease lease) {
        making.remove(key);
        if (lease != null && lease.result() == 0 && live.size() < PipelinePort.MAX_LIVE_PIPELINES) {
            live.put(key, lease);
        }
        notifyAll();
    }

    // True for the last holder; that caller destroys the handles.
    public synchronized boolean release(Lease lease) {
        if (--lease.refs > 0) {
            return false;
        }
        live.remove(lease.key, lease);
        return true;
    }
}

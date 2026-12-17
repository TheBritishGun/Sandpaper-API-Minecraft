package dev.sandpaper.core;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.LinkedHashSet;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

final class WorkPoolWorkerThread extends Thread {
    private static final VarHandle OWNER;
    static {
        try {
            OWNER = MethodHandles.lookup().findVarHandle(WorkPoolWorkerThread.class, "activeOwner", String.class);
        } catch (ReflectiveOperationException missing) {
            throw new ExceptionInInitializerError(missing);
        }
    }
    private final Factory factory;
    private WorkPoolWorkerThread next;
    private volatile String activeOwner;
    // Only this thread reads or writes it.
    RenderCoreGuard.WorkerLimit limit;

    private WorkPoolWorkerThread(Runnable run, String name, Factory factory) {
        super(run, name);
        this.factory = factory;
        setDaemon(true);
        Background.setBackgroundPriority(this);
    }

    @Override
    public void run() {
        factory.attach(this);
        try {
            super.run();
        } finally {
            factory.detach(this);
        }
    }

    void begin(String owner) {
        OWNER.setRelease(this, owner);
    }

    void end() {
        OWNER.setRelease(this, (String) null);
    }

    static final class Factory implements ThreadFactory {
        private final AtomicInteger nextNumber = new AtomicInteger();
        private final String prefix;
        private WorkPoolWorkerThread first;

        Factory(String prefix) {
            this.prefix = prefix;
        }

        @Override
        public Thread newThread(Runnable run) {
            return new WorkPoolWorkerThread(run, prefix + nextNumber.incrementAndGet(), this);
        }

        // Track live workers through thread start and exit.
        private synchronized void attach(WorkPoolWorkerThread worker) {
            worker.next = first;
            first = worker;
        }

        private synchronized void detach(WorkPoolWorkerThread worker) {
            if (first == worker) {
                first = worker.next;
            } else {
                for (WorkPoolWorkerThread previous = first; previous != null; previous = previous.next) {
                    if (previous.next == worker) {
                        previous.next = worker.next;
                        break;
                    }
                }
            }
            worker.next = null;
        }

        synchronized String unfinishedOwners() {
            LinkedHashSet<String> owners = new LinkedHashSet<>();
            for (WorkPoolWorkerThread worker = first; worker != null; worker = worker.next) {
                String owner = worker.activeOwner;
                if (owner != null) {
                    owners.add(owner);
                }
            }
            return owners.isEmpty() ? "" : " Unfinished running task owners: " + String.join(", ", owners) + ".";
        }
    }
}

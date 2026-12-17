package dev.sandpaper.nativecore;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

public final class LoadedLibrary implements AutoCloseable {
    private record Binding(String name, FunctionDescriptor descriptor, List<Linker.Option> options) {
    }

    private final ConcurrentHashMap<Binding, MethodHandle> bound = new ConcurrentHashMap<>();
    private final NativeLibraryHost.SharedMapping mapping;
    private final ReentrantReadWriteLock handleLock = new ReentrantReadWriteLock();
    private boolean closed;
    private boolean unmapPending;

    LoadedLibrary(NativeLibraryHost.SharedMapping mapping) {
        this.mapping = Objects.requireNonNull(mapping, "mapping");
    }

    public Path path() {
        return mapping.normalizedPath;
    }

    public String sha256() {
        return mapping.sha256;
    }

    // The ABI version the handshake proved.
    public int abiVersion() {
        return mapping.abiVersion;
    }

    public boolean isClosed() {
        handleLock.readLock().lock();
        try {
            return closed;
        } finally {
            handleLock.readLock().unlock();
        }
    }

    public Optional<MemorySegment> find(String symbol) {
        handleLock.readLock().lock();
        try {
            requireOpen();
            return mapping.lookup.find(requireSymbol(symbol));
        } finally {
            handleLock.readLock().unlock();
        }
    }

    public MemorySegment findOrThrow(String symbol) {
        handleLock.readLock().lock();
        try {
            requireOpen();
            String name = requireSymbol(symbol);
            return mapping.lookup.find(name).orElseThrow(
                    () -> new NativeLoadException("library " + path() + " has no symbol " + name));
        } finally {
            handleLock.readLock().unlock();
        }
    }

    public MethodHandle downcall(String symbol, FunctionDescriptor descriptor, Linker.Option... options) {
        handleLock.readLock().lock();
        try {
            requireOpen();
            Objects.requireNonNull(descriptor, "descriptor");
            Objects.requireNonNull(options, "options");
            String name = requireSymbol(symbol);
            Binding binding = new Binding(name, descriptor, Arrays.asList(options.clone()));
            MethodHandle known = bound.get(binding);
            if (known != null) {
                return known;
            }
            MemorySegment symbolAddress = mapping.lookup.find(name).orElseThrow(
                    () -> new NativeLoadException("library " + path() + " has no symbol " + name));
            try {
                MethodHandle made = Linker.nativeLinker().downcallHandle(symbolAddress, descriptor, options);
                MethodHandle first = bound.putIfAbsent(binding, made);
                return first == null ? made : first;
            } catch (RuntimeException e) {
                throw new NativeLoadException("could not bind downcall " + name + " in " + path(), e);
            }
        } finally {
            handleLock.readLock().unlock();
        }
    }

    public MemorySegment.Scope scope() {
        handleLock.readLock().lock();
        try {
            requireOpen();
            return mapping.arena.scope();
        } finally {
            handleLock.readLock().unlock();
        }
    }

    @Override
    public void close() {
        boolean release = false;
        boolean retry = false;
        handleLock.writeLock().lock();
        try {
            if (!closed) {
                closed = true;
                release = true;
            } else if (unmapPending) {
                retry = true;
            }
        } finally {
            handleLock.writeLock().unlock();
        }
        if (release) {
            try {
                NativeLibraryHost.release(mapping);
            } catch (Throwable thrown) {
                setUnmapPending(true);
                throw thrown;
            }
        } else if (retry) {
            // A second close tries the unmap again.
            NativeLibraryHost.retryUnmap(mapping);
            setUnmapPending(false);
        }
    }

    private void setUnmapPending(boolean pending) {
        handleLock.writeLock().lock();
        try {
            unmapPending = pending;
        } finally {
            handleLock.writeLock().unlock();
        }
    }

    @Override
    public String toString() {
        return "LoadedLibrary[" + path().getFileName() + ", abi=" + abiVersion() + ", closed=" + isClosed() + "]";
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("library " + path() + " is closed.");
        }
    }

    private static String requireSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("symbol is blank.");
        }
        return symbol;
    }
}

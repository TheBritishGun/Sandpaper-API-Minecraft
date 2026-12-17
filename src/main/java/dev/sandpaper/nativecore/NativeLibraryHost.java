package dev.sandpaper.nativecore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

public final class NativeLibraryHost {
    public static final long MAX_NATIVE_BYTES = 64L * 1024 * 1024;
    private static final int IO_BYTES = 128 * 1024;

    public static final String CACHE_DIR_PROPERTY = "sandpaper.nativeCacheDir";

    // The default ABI version symbol of the shared C ABI.
    public static final String DEFAULT_ABI_SYMBOL = "lc_abi_version";

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");
    private static final Linker LINKER = Linker.nativeLinker();
    private static final LibraryOpener PLATFORM_OPENER = LibraryOpener.platform();
    private static final Set<OpenOption> READ_NOFOLLOW =
            Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    private static final Set<OpenOption> READ_NOFOLLOW_WINDOWS = windowsReadNoFollow();
    private static final boolean WINDOWS_NOSHARE_AVAILABLE =
            READ_NOFOLLOW_WINDOWS.size() > READ_NOFOLLOW.size();
    private static final boolean IS_WINDOWS = isWindowsOs(System.getProperty("os.name", ""));
    private static final ConcurrentHashMap<Path, PathLock> PATH_LOCKS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Target, SharedMapping> OPEN = new ConcurrentHashMap<>();

    private NativeLibraryHost() {
    }

    public static LoadedLibrary load(Class<?> ownerClass, String modJarResource, String libName,
                                     int expectedAbi, String expectedSha256) {
        return load(ownerClass, modJarResource, libName, expectedAbi, expectedSha256, null,
                DEFAULT_ABI_SYMBOL, AbiHandshake.OUT_PARAM_INT32, MAX_NATIVE_BYTES, PLATFORM_OPENER);
    }

    public static LoadedLibrary load(Class<?> ownerClass, String modJarResource, String libName,
                                     int expectedAbi, String expectedSha256, Path cacheDir) {
        return load(ownerClass, modJarResource, libName, expectedAbi, expectedSha256, cacheDir,
                DEFAULT_ABI_SYMBOL, AbiHandshake.OUT_PARAM_INT32, MAX_NATIVE_BYTES, PLATFORM_OPENER);
    }

    public static LoadedLibrary load(Class<?> ownerClass, String modJarResource, String libName,
                                     int expectedAbi, String expectedSha256, Path cacheDir,
                                     String abiVersionSymbol, AbiHandshake handshake) {
        return load(ownerClass, modJarResource, libName, expectedAbi, expectedSha256, cacheDir,
                abiVersionSymbol, handshake, MAX_NATIVE_BYTES, PLATFORM_OPENER);
    }

    static LoadedLibrary load(Class<?> ownerClass, String modJarResource, String libName,
                              int expectedAbi, String expectedSha256, Path cacheDir,
                              String abiVersionSymbol, AbiHandshake handshake,
                              long maxBytes, LibraryOpener opener) {
        return load(ownerClass, modJarResource, libName, expectedAbi, expectedSha256, cacheDir,
                abiVersionSymbol, handshake, maxBytes, opener, runtimePosixSeam(),
                System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
    }

    static LoadedLibrary load(Class<?> ownerClass, String modJarResource, String libName,
                              int expectedAbi, String expectedSha256, Path cacheDir,
                              String abiVersionSymbol, AbiHandshake handshake,
                              long maxBytes, LibraryOpener opener, PosixFdSeam fdSeam,
                              String posixOs, String posixArch) {
        Objects.requireNonNull(ownerClass, "ownerClass");
        String resource = resourcePath(modJarResource);
        String name = libraryName(libName);
        String symbol = abiSymbol(abiVersionSymbol);
        AbiHandshake mode = Objects.requireNonNull(handshake, "handshake");
        String digest = sha256Hex(expectedSha256);
        LibraryOpener seam = Objects.requireNonNull(opener, "opener");
        if (expectedAbi <= 0) {
            throw new NativeLoadException("expectedAbi must be positive: " + expectedAbi);
        }
        if (maxBytes <= 0) {
            throw new NativeLoadException("maxBytes must be positive: " + maxBytes);
        }
        Path root = cacheRoot(cacheDir);
        Path destination = cachePathIn(root, name, digest);
        Target key = new Target(destination, digest, expectedAbi, symbol, mode);
        PathLock gate = acquirePathLock(destination);
        try {
            SharedMapping existing = OPEN.get(key);
            if (existing != null) {
                if (!existing.isClosed()) {
                    existing.refCount++;
                    return new LoadedLibrary(existing);
                }
                OPEN.remove(key, existing);
            }
            Path realRoot = prepareCacheRoot(root);
            prepareCacheDirectory(destination.getParent(), realRoot);
            if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                extract(ownerClass, resource, destination, digest, maxBytes, realRoot);
            }
            requireConfinedFile(destination, realRoot);
            SharedMapping fresh;
            if (fdSeam != null) {
                fresh = openPosix(destination, key, digest, expectedAbi, symbol, mode, seam, fdSeam,
                        realRoot, maxBytes, posixOs, posixArch);
            } else {
                Set<OpenOption> options = openOptions(System.getProperty("os.name", ""));
                fresh = null;
                try (FileChannel pinned = FileChannel.open(destination, options)) {
                    requireSize(pinned.size(), maxBytes, destination);
                    requireDigest(pinned, digest, maxBytes, destination);
                    fresh = open(destination, key, digest, expectedAbi, symbol, mode, seam,
                            options, realRoot, maxBytes);
                } catch (IOException e) {
                    // Non null only when pinned close failed after good open.
                    if (fresh != null) {
                        closeQuietly(fresh.arena);
                    }
                    throw new NativeLoadException("could not read " + destination, e);
                }
            }
            OPEN.put(key, fresh);
            return new LoadedLibrary(fresh);
        } finally {
            releasePathLock(destination, gate);
        }
    }

    // Windows NOSHARE blocks write, rename and delete while pinned.
    static Set<OpenOption> openOptions(String osName) {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (os.contains("win") && !os.contains("darwin")) {
            return READ_NOFOLLOW_WINDOWS;
        }
        return READ_NOFOLLOW;
    }

    public static String platformFileName(String libName) {
        return platformFileName(libName, System.getProperty("os.name", ""));
    }

    static String platformFileName(String libName, String osName) {
        String base = stripLibPrefix(libraryName(libName));
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (os.contains("mac") || os.contains("darwin") || os.contains("os x")) {
            return "lib" + base + ".dylib";
        }
        if (os.contains("win")) {
            return base + ".dll";
        }
        return "lib" + base + ".so";
    }

    public static Path cachePath(String libName, String sha) {
        return cachePath(libName, sha, null);
    }

    static Path cachePath(String libName, String sha, Path cacheDir) {
        String name = libraryName(libName);
        String digest = sha256Hex(sha);
        return cachePathIn(cacheRoot(cacheDir), name, digest);
    }

    private static Path cachePathIn(Path root, String name, String digest) {
        return root.resolve(name + "-" + digest).resolve(platformFileName(name))
                .toAbsolutePath().normalize();
    }

    public static Path cacheRoot(Path explicit) {
        String configured = System.getProperty(CACHE_DIR_PROPERTY);
        if (configured != null) {
            String trimmed = configured.strip();
            if (trimmed.isEmpty()) {
                throw new NativeLoadException(CACHE_DIR_PROPERTY + " is blank.");
            }
            if (hasControl(trimmed)) {
                throw new NativeLoadException(CACHE_DIR_PROPERTY + " holds control characters.");
            }
            try {
                return Path.of(trimmed).toAbsolutePath().normalize();
            } catch (InvalidPathException e) {
                throw new NativeLoadException(CACHE_DIR_PROPERTY + " is not a path: " + trimmed, e);
            }
        }
        if (explicit != null) {
            return explicit.toAbsolutePath().normalize();
        }
        return Path.of(System.getProperty("user.dir", "."), "cache", "sandpaper-natives")
                .toAbsolutePath().normalize();
    }

    static void release(SharedMapping mapping) {
        PathLock gate = acquirePathLock(mapping.normalizedPath);
        try {
            if (mapping.closed) {
                return;
            }
            mapping.refCount--;
            if (mapping.refCount == 0) {
                unmap(mapping);
            }
        } finally {
            releasePathLock(mapping.normalizedPath, gate);
        }
    }

    static void retryUnmap(SharedMapping mapping) {
        PathLock gate = acquirePathLock(mapping.normalizedPath);
        try {
            if (mapping.closed || mapping.refCount != 0) {
                return;
            }
            unmap(mapping);
        } finally {
            releasePathLock(mapping.normalizedPath, gate);
        }
    }

    private static void unmap(SharedMapping mapping) {
        mapping.arena.close();
        OPEN.remove(mapping.target, mapping);
        mapping.closed = true;
    }

    private static SharedMapping open(Path destination, Target key, String digest, int expectedAbi,
                                      String symbol, AbiHandshake mode, LibraryOpener opener,
                                      Set<OpenOption> options, Path realRoot, long maxBytes) {
        Arena arena = Arena.ofShared();
        try {
            SymbolLookup lookup = opener.open(destination, arena);
            if (lookup == null) {
                throw new NativeLoadException("opener returned no lookup for " + destination);
            }
            requireConfinedFile(destination, realRoot);
            if (!hasNoShare(options)) {
                try (FileChannel fresh = FileChannel.open(destination, options)) {
                    requireSize(fresh.size(), maxBytes, destination);
                    requireDigest(fresh, digest, maxBytes, destination);
                }
            }
            SharedMapping mapping = new SharedMapping(key, destination, digest, expectedAbi, arena, lookup);
            handshake(mapping, symbol, expectedAbi, mode);
            return mapping;
        } catch (NativeLoadException e) {
            closeQuietly(arena);
            throw e;
        } catch (RuntimeException e) {
            closeQuietly(arena);
            throw new NativeLoadException("could not open " + destination, e);
        } catch (IOException e) {
            closeQuietly(arena);
            throw new NativeLoadException("could not re-verify " + destination, e);
        } catch (LinkageError e) {
            closeQuietly(arena);
            throw new NativeLoadException("could not open " + destination, e);
        } catch (Error e) {
            closeQuietly(arena);
            throw e;
        }
    }

    // One descriptor serves digest and dlopen, so swaps cannot win.
    private static SharedMapping openPosix(Path destination, Target key, String digest, int expectedAbi,
                                           String symbol, AbiHandshake mode, LibraryOpener opener,
                                           PosixFdSeam fdSeam, Path realRoot, long maxBytes,
                                           String osName, String osArch) {
        posixOpenFlags(osName, osArch);
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new NativeLoadException("SHA-256 is not available", e);
        }
        ByteBuffer buffer = ByteBuffer.allocateDirect(IO_BYTES);
        int fd = -1;
        try {
            try {
                fd = fdSeam.openNoFollow(destination);
            } catch (IOException e) {
                throw new NativeLoadException("could not open " + destination, e);
            }
            if (fd < 0) {
                throw new NativeLoadException("POSIX open refused " + destination);
            }
            long total = 0L;
            while (true) {
                buffer.clear();
                int read;
                try {
                    read = fdSeam.read(fd, buffer);
                } catch (IOException e) {
                    throw new NativeLoadException("could not read " + destination, e);
                }
                if (read < 0) {
                    throw new NativeLoadException("POSIX read refused " + destination);
                }
                if (read == 0) {
                    break;
                }
                total += read;
                if (total > maxBytes) {
                    throw new NativeLoadException("cached file " + destination + " is larger than "
                            + maxBytes);
                }
                buffer.position(0);
                buffer.limit(read);
                sha.update(buffer);
            }
            if (total == 0L) {
                throw new NativeLoadException("cached file " + destination + " is empty.");
            }
            String seen = HexFormat.of().formatHex(sha.digest());
            if (!seen.equals(digest)) {
                throw new NativeLoadException("cached file " + destination + " has digest " + seen
                        + ", expected " + digest);
            }
            Path pinnedPath = fdProcPath(fd, osName);
            Arena arena = Arena.ofShared();
            try {
                SymbolLookup lookup = opener.open(pinnedPath, arena);
                if (lookup == null) {
                    throw new NativeLoadException("opener returned no lookup for " + pinnedPath);
                }
                requireConfinedFile(destination, realRoot);
                SharedMapping mapping = new SharedMapping(key, destination, digest, expectedAbi, arena,
                        lookup);
                handshake(mapping, symbol, expectedAbi, mode);
                return mapping;
            } catch (NativeLoadException e) {
                closeQuietly(arena);
                throw e;
            } catch (RuntimeException e) {
                closeQuietly(arena);
                throw new NativeLoadException("could not open " + pinnedPath, e);
            } catch (LinkageError e) {
                closeQuietly(arena);
                throw new NativeLoadException("could not open " + pinnedPath, e);
            } catch (Error e) {
                closeQuietly(arena);
                throw e;
            }
        } finally {
            if (fd >= 0) {
                fdSeam.close(fd);
            }
        }
    }

    // Linux and macOS: O_RDONLY, O_NOFOLLOW, O_CLOEXEC, O_NONBLOCK.
    static int posixOpenFlags(String osName, String osArch) {
        String os = normalized(osName);
        String arch = normalized(osArch);
        if (os.contains("linux")) {
            if (arch.equals("amd64") || arch.equals("x86_64")) {
                return 0xA0800;
            }
            if (arch.equals("aarch64")) {
                return 0x88800;
            }
        } else if (os.contains("mac") || os.contains("darwin") || os.contains("os x")) {
            if (arch.equals("aarch64") || arch.equals("x86_64") || arch.equals("amd64")) {
                return 0x1000104;
            }
        }
        throw new IllegalStateException("unsupported POSIX open flags for " + osName + "/" + osArch);
    }

    static Path fdProcPath(int fd, String osName) {
        String os = normalized(osName);
        if (os.contains("linux")) {
            return Path.of("/proc/self/fd/" + fd);
        }
        if (os.contains("mac") || os.contains("darwin") || os.contains("os x")) {
            return Path.of("/dev/fd/" + fd);
        }
        throw new IllegalStateException("unsupported POSIX descriptor path for " + osName);
    }

    private static String normalized(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static boolean isWindowsOs(String osName) {
        String os = normalized(osName);
        return os.contains("win") && !os.contains("darwin");
    }

    private static PosixFdSeam runtimePosixSeam() {
        return IS_WINDOWS ? null : RealSeam.INSTANCE;
    }

    // The holder keeps libc symbol lookup off Windows.
    private static final class RealSeam {
        static final PosixFdSeam INSTANCE = new FfmPosixFdSeam();
    }

    private static final class FfmPosixFdSeam implements PosixFdSeam {
        // EINTR is 4 on Linux and macOS.
        private static final int EINTR = 4;
        private static final StructLayout CAPTURED = Linker.Option.captureStateLayout();
        private static final long ERRNO_OFFSET =
                CAPTURED.byteOffset(MemoryLayout.PathElement.groupElement("errno"));
        // open is variadic in C; no variadic arguments are passed.
        private static final MethodHandle OPEN = downcall("open",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT),
                Linker.Option.firstVariadicArg(2));
        // The first argument is the captured state segment.
        private static final MethodHandle READ = downcall("read",
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.JAVA_LONG),
                Linker.Option.captureCallState("errno"));
        private static final MethodHandle CLOSE = downcall("close",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));

        private static MethodHandle downcall(String name, FunctionDescriptor descriptor,
                                             Linker.Option... options) {
            MemorySegment address = LINKER.defaultLookup().find(name)
                    .orElseThrow(() -> new NativeLoadException("libc has no symbol " + name));
            return LINKER.downcallHandle(address, descriptor, options);
        }

        @Override
        public int openNoFollow(Path path) throws IOException {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.isSymbolicLink() || attributes.isOther()) {
                throw new IOException("not a regular file: " + path);
            }
            int flags = posixOpenFlags(System.getProperty("os.name", ""),
                    System.getProperty("os.arch", ""));
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment cPath = arena.allocateFrom(path.toString());
                return (int) OPEN.invokeExact(cPath, flags);
            } catch (Throwable e) {
                throw new IOException("could not open " + path, e);
            }
        }

        // Advances dst; 0 is end of file. Heap stages off-heap.
        @Override
        public int read(int fd, ByteBuffer dst) throws IOException {
            int length = dst.remaining();
            if (length == 0) {
                return 0;
            }
            boolean direct = dst.isDirect();
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment state = arena.allocate(CAPTURED);
                MemorySegment target = direct ? MemorySegment.ofBuffer(dst) : arena.allocate(length);
                while (true) {
                    long read;
                    try {
                        read = (long) READ.invokeExact(state, fd, target, (long) length);
                    } catch (Throwable e) {
                        throw new IOException("could not read descriptor " + fd, e);
                    }
                    if (read >= 0) {
                        int count = (int) read;
                        if (direct) {
                            dst.position(dst.position() + count);
                        } else {
                            dst.put(target.asSlice(0L, count).asByteBuffer());
                        }
                        return count;
                    }
                    int errno = state.get(ValueLayout.JAVA_INT, ERRNO_OFFSET);
                    if (errno != EINTR) {
                        throw new IOException("could not read descriptor " + fd + ", errno=" + errno);
                    }
                }
            }
        }

        @Override
        public void close(int fd) {
            try {
                int closed = (int) CLOSE.invokeExact(fd);
            } catch (Throwable failure) {
                // Ignores non-fatal descriptor close errors.
            }
        }
    }

    private static void handshake(SharedMapping mapping, String symbol, int expectedAbi, AbiHandshake mode) {
        MemorySegment address = mapping.lookup.find(symbol).orElseThrow(
                () -> new NativeLoadException("library " + mapping.normalizedPath + " has no symbol " + symbol));
        try (Arena arena = Arena.ofConfined()) {
            int reported;
            if (mode == AbiHandshake.OUT_PARAM_INT32) {
                MethodHandle fn = LINKER.downcallHandle(address,
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
                MemorySegment out = arena.allocate(ValueLayout.JAVA_INT, 4L);
                int status = (int) fn.invokeExact(out);
                if (status != NativeStatus.OK) {
                    throw new NativeLoadException(symbol + " returned " + NativeStatus.nameOf(status));
                }
                reported = out.get(ValueLayout.JAVA_INT, 0L);
            } else {
                MethodHandle fn = LINKER.downcallHandle(address,
                        FunctionDescriptor.of(ValueLayout.JAVA_INT));
                reported = (int) fn.invokeExact();
            }
            if (reported != expectedAbi) {
                throw new NativeLoadException(symbol + " reported ABI " + reported
                        + ", expected " + expectedAbi + " for " + mapping.normalizedPath);
            }
        } catch (NativeLoadException e) {
            throw e;
        } catch (Throwable t) {
            throw new NativeLoadException("ABI handshake failed for " + symbol + " in "
                    + mapping.normalizedPath, t);
        }
    }

    private static void extract(Class<?> ownerClass, String resource, Path destination,
                                String digest, long maxBytes, Path realRoot) {
        Path directory = destination.getParent();
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            throw new NativeLoadException("could not create " + directory, e);
        }
        requireConfinedDirectory(directory, realRoot);
        Path temporary = null;
        try (InputStream stream = ownerClass.getResourceAsStream(resource)) {
            if (stream == null) {
                throw new NativeLoadException("resource " + resource + " is not on the class path of "
                        + ownerClass.getName());
            }
            temporary = Files.createTempFile(directory, ".sandpaper-native", ".tmp");
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            long total = 0L;
            byte[] buffer = new byte[IO_BYTES];
            try (OutputStream out = Files.newOutputStream(temporary, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                int read;
                while ((read = stream.readNBytes(buffer, 0, buffer.length)) > 0) {
                    total += read;
                    if (total > maxBytes) {
                        throw new NativeLoadException("resource " + resource + " exceeds " + maxBytes
                                + " bytes");
                    }
                    sha.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                }
            }
            String seen = HexFormat.of().formatHex(sha.digest());
            if (!seen.equals(digest)) {
                throw new NativeLoadException("resource " + resource + " has digest " + seen
                        + ", expected " + digest);
            }
            move(temporary, destination);
            if (!Files.exists(temporary)) {
                temporary = null;
            }
        } catch (NoSuchAlgorithmException e) {
            throw new NativeLoadException("SHA-256 is not available", e);
        } catch (IOException e) {
            throw new NativeLoadException("could not extract " + resource, e);
        } finally {
            if (temporary != null) {
                deleteQuietly(temporary);
            }
        }
    }

    static void move(Path temporary, Path destination) throws IOException {
        move(temporary, destination, true);
    }

    static void move(Path temporary, Path destination, boolean useLink) throws IOException {
        if (useLink) {
            try {
                Files.createLink(destination, temporary);
                return;
            } catch (FileAlreadyExistsException exists) {
                return;
            } catch (UnsupportedOperationException | IOException refused) {
                // Fall back to Files.move when hard links are unsupported.
            }
        }
        try {
            Files.move(temporary, destination);
        } catch (FileAlreadyExistsException exists) {
            return;
        }
    }

    // Creates the cache root that confines every load.
    private static Path prepareCacheRoot(Path root) {
        try {
            Files.createDirectories(root);
            return root.toRealPath();
        } catch (IOException e) {
            throw new NativeLoadException("could not prepare cache root " + root, e);
        }
    }

    private static void prepareCacheDirectory(Path directory, Path realRoot) {
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            throw new NativeLoadException("could not create " + directory, e);
        }
        requireConfinedDirectory(directory, realRoot);
    }

    // Refuses links, junctions, non directories and escapes from the root.
    private static void requireConfinedDirectory(Path directory, Path realRoot) {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(directory, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            throw new NativeLoadException("could not read " + directory, e);
        }
        if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther()) {
            throw new NativeLoadException("cache directory " + directory + " is a link or not a directory.");
        }
        requireInsideRoot(directory, realRoot);
    }

    // Refuses links, junctions, non regular files and escapes from root.
    private static void requireConfinedFile(Path file, Path realRoot) {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            throw new NativeLoadException("could not read " + file, e);
        }
        if (!attributes.isRegularFile() || attributes.isSymbolicLink() || attributes.isOther()) {
            throw new NativeLoadException("cached file " + file + " is a link or not a regular file.");
        }
        requireInsideRoot(file, realRoot);
    }

    private static void requireInsideRoot(Path path, Path realRoot) {
        try {
            if (!path.toRealPath().startsWith(realRoot)) {
                throw new NativeLoadException(path + " resolves outside the cache root " + realRoot);
            }
        } catch (IOException e) {
            throw new NativeLoadException("could not resolve " + path, e);
        }
    }

    private static void requireSize(long size, long maxBytes, Path file) {
        if (size > maxBytes) {
            throw new NativeLoadException("cached file " + file + " is " + size
                    + " bytes, larger than " + maxBytes);
        }
    }

    // SHA-256 of the channel from zero, at most maxBytes.
    private static void requireDigest(FileChannel channel, String digest, long maxBytes, Path file)
            throws IOException {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new NativeLoadException("SHA-256 is not available", e);
        }
        channel.position(0L);
        ByteBuffer buffer = ByteBuffer.allocate(IO_BYTES);
        long total = 0L;
        while (true) {
            int read = channel.read(buffer);
            if (read < 0) {
                break;
            }
            total += read;
            if (total > maxBytes) {
                throw new NativeLoadException("cached file " + file + " is larger than " + maxBytes);
            }
            buffer.flip();
            sha.update(buffer);
            buffer.clear();
        }
        String seen = HexFormat.of().formatHex(sha.digest());
        if (!seen.equals(digest)) {
            throw new NativeLoadException("cached file " + file + " has digest " + seen
                    + ", expected " + digest);
        }
    }

    private static String resourcePath(String resource) {
        if (resource == null || resource.isBlank()) {
            throw new NativeLoadException("modJarResource is blank.");
        }
        String trimmed = resource.strip();
        if (hasControl(trimmed)) {
            throw new NativeLoadException("modJarResource holds control characters.");
        }
        if (trimmed.indexOf('\\') >= 0 || trimmed.indexOf(':') >= 0) {
            throw new NativeLoadException("modJarResource holds a separator it cannot use: " + trimmed);
        }
        String relative = trimmed.startsWith("/") ? trimmed.substring(1) : trimmed;
        if (relative.isEmpty()) {
            throw new NativeLoadException("modJarResource names the root: " + resource);
        }
        for (String segment : relative.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new NativeLoadException("modJarResource holds a segment it cannot use: "
                        + resource);
            }
        }
        return "/" + relative;
    }

    private static String libraryName(String libName) {
        if (libName == null || libName.isBlank()) {
            throw new NativeLoadException("libName is blank.");
        }
        String trimmed = libName.strip();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            boolean plain = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
            if (!plain) {
                throw new NativeLoadException("libName holds a character it cannot use: " + libName);
            }
        }
        if (trimmed.startsWith(".") || trimmed.endsWith(".") || trimmed.contains("..")) {
            throw new NativeLoadException("libName holds a traversal segment: " + libName);
        }
        if (isReservedDevice(trimmed) || isReservedDevice(stripLibPrefix(trimmed))) {
            throw new NativeLoadException("libName is a reserved device name: " + libName);
        }
        return trimmed;
    }

    private static boolean isReservedDevice(String name) {
        int dot = name.indexOf('.');
        String stem = (dot < 0 ? name : name.substring(0, dot)).toUpperCase(Locale.ROOT);
        if (stem.equals("CON") || stem.equals("PRN") || stem.equals("AUX") || stem.equals("NUL")) {
            return true;
        }
        if (stem.length() == 4 && (stem.startsWith("COM") || stem.startsWith("LPT"))) {
            char digit = stem.charAt(3);
            return digit >= '1' && digit <= '9';
        }
        return false;
    }

    private static String abiSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            throw new NativeLoadException("abiVersionSymbol is blank.");
        }
        String trimmed = symbol.strip();
        if (hasControl(trimmed)) {
            throw new NativeLoadException("abiVersionSymbol holds control characters.");
        }
        return trimmed;
    }

    private static String sha256Hex(String expected) {
        if (expected == null || expected.isBlank()) {
            throw new NativeLoadException("expectedSha256 is blank.");
        }
        String lower = expected.strip().toLowerCase(Locale.ROOT);
        if (!SHA256_HEX.matcher(lower).matches()) {
            throw new NativeLoadException("expectedSha256 is not 64 lower case hex characters: "
                    + expected);
        }
        return lower;
    }

    private static String stripLibPrefix(String name) {
        if (name.length() > 3 && name.startsWith("lib")) {
            return name.substring(3);
        }
        return name;
    }

    private static boolean hasControl(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                return true;
            }
        }
        return false;
    }

    private static Set<OpenOption> windowsReadNoFollow() {
        try {
            Class<?> type = Class.forName("com.sun.nio.file.ExtendedOpenOption");
            OpenOption noShareWrite = null;
            OpenOption noShareDelete = null;
            for (Object constant : type.getEnumConstants()) {
                String name = ((Enum<?>) constant).name();
                if ("NOSHARE_WRITE".equals(name)) {
                    noShareWrite = (OpenOption) constant;
                } else if ("NOSHARE_DELETE".equals(name)) {
                    noShareDelete = (OpenOption) constant;
                }
            }
            if (noShareWrite != null && noShareDelete != null) {
                return Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS,
                        noShareWrite, noShareDelete);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Fall back to standard READ + NOFOLLOW_LINKS without ExtendedOpenOption.
        }
        return READ_NOFOLLOW;
    }

    private static boolean hasNoShare(Set<OpenOption> options) {
        return WINDOWS_NOSHARE_AVAILABLE && options == READ_NOFOLLOW_WINDOWS;
    }

    private static PathLock acquirePathLock(Path destination) {
        Path normalized = destination.toAbsolutePath().normalize();
        PathLock entry = PATH_LOCKS.compute(normalized, (ignored, current) -> {
            PathLock gate = current == null ? new PathLock() : current;
            gate.waiters++;
            return gate;
        });
        entry.lock.lock();
        return entry;
    }

    private static void releasePathLock(Path destination, PathLock entry) {
        Path normalized = destination.toAbsolutePath().normalize();
        try {
            entry.lock.unlock();
        } finally {
            PATH_LOCKS.computeIfPresent(normalized, (ignored, current) -> {
                if (current != entry) {
                    return current;
                }
                current.waiters--;
                return current.waiters == 0 ? null : current;
            });
        }
    }

    private static final class PathLock {
        final ReentrantLock lock = new ReentrantLock();
        int waiters;
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // Ignores temporary file cleanup errors.
        }
    }

    private static void closeQuietly(Arena arena) {
        try {
            arena.close();
        } catch (RuntimeException ignored) {
            // Ignores off-heap arena cleanup errors.
        }
    }

    static final class SharedMapping {
        final Target target;
        final Path normalizedPath;
        final String sha256;
        final int abiVersion;
        final Arena arena;
        final SymbolLookup lookup;
        int refCount;
        boolean closed;

        SharedMapping(Target target, Path normalizedPath, String sha256, int abiVersion,
                      Arena arena, SymbolLookup lookup) {
            this.target = target;
            this.normalizedPath = normalizedPath;
            this.sha256 = sha256;
            this.abiVersion = abiVersion;
            this.arena = arena;
            this.lookup = lookup;
            this.refCount = 1;
            this.closed = false;
        }

        boolean isClosed() {
            return closed;
        }
    }

    record Target(Path path, String sha256, int expectedAbi, String abiVersionSymbol,
                  AbiHandshake handshake) {
    }
}


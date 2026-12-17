package dev.sandpaper.client.vk;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.Consumer;

public final class PipelineCacheStore {
    private static final int MAGIC = 0x31435053;
    private static final int HEADER_BYTES = 32;
    private static final int SHA_BYTES = 32;
    private static final int ENVELOPE_BYTES = 3 * Integer.BYTES + SHA_BYTES;
    static final int MAX_FILE_BYTES = 16 * 1024 * 1024;
    public static final int MAX_DATA_BYTES = MAX_FILE_BYTES - ENVELOPE_BYTES;
    private static final byte[] EMPTY = new byte[0];

    private final Path file;
    private final DriverKey key;
    private final Disk disk;

    public record DriverKey(int vendor, int device, int version, byte[] uuid) {
        public DriverKey {
            if (uuid.length != 16) {
                throw new IllegalArgumentException("Invalid pipeline cache UUID length");
            }
            uuid = uuid.clone();
        }

        @Override
        public byte[] uuid() {
            return uuid.clone();
        }
    }

    interface Disk {
        InputStream read(Path file) throws IOException;
        Path temporary(Path file) throws IOException;
        void write(Path file, ByteBuffer envelope, ByteBuffer data) throws IOException;
        void replace(Path source, Path target) throws IOException;
        void discard(Path file) throws IOException;
    }

    interface Owner extends PipelinePort.BuildGate {
        void onCacheClose(Consumer<PipelinePort.BuildGate> cleanup);
    }

    interface Closing extends PipelinePort.BuildGate {
        void afterDeviceCalls(Runnable write);
    }

    public static boolean canOwn(PipelinePort.BuildGate gate) {
        return gate instanceof Owner;
    }

    public static void onClose(PipelinePort.BuildGate gate, Consumer<PipelinePort.BuildGate> cleanup) {
        if (gate instanceof Owner owner) {
            owner.onCacheClose(cleanup);
        }
    }

    // Disk work waits until every device call ended.
    public static void persistAfterDevice(PipelinePort.BuildGate gate, Runnable write) {
        if (gate instanceof Closing closing) {
            closing.afterDeviceCalls(write);
        } else {
            write.run();
        }
    }

    public PipelineCacheStore(Path file, DriverKey key) {
        this(file, key, new FileDisk());
    }

    PipelineCacheStore(Path file, DriverKey key, Disk disk) {
        this.file = file;
        this.key = key;
        this.disk = disk;
    }

    public byte[] load() {
        try (InputStream input = disk.read(file)) {
            return decode(key, input);
        } catch (IOException | SecurityException | OutOfMemoryError refused) {
            return EMPTY;
        }
    }

    public boolean save(byte[] data) {
        return save(ByteBuffer.wrap(data));
    }

    // Writes the remaining bytes; never moves the caller's position.
    public boolean save(ByteBuffer data) {
        ByteBuffer payload = data.slice();
        int length = payload.remaining();
        if (length > MAX_DATA_BYTES || !headerMatches(key, payload)) {
            return false;
        }
        ByteBuffer envelope = ByteBuffer.allocate(ENVELOPE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(MAGIC).putInt(key.version()).putInt(length).put(hash(payload)).flip();
        Path temp = null;
        try {
            temp = disk.temporary(file);
            disk.write(temp, envelope, payload);
            disk.replace(temp, file);
            return true;
        } catch (IOException | SecurityException refused) {
            discard(temp);
            return false;
        }
    }

    private void discard(Path temp) {
        if (temp != null) {
            try {
                disk.discard(temp);
            } catch (IOException | SecurityException refused) {
                System.getLogger(PipelineCacheStore.class.getName())
                        .log(System.Logger.Level.DEBUG, "Could not discard pipeline cache temp", refused);
            }
        }
    }

    // One payload read; a short or long file publishes nothing.
    static byte[] decode(DriverKey key, InputStream input) throws IOException {
        byte[] envelope = input.readNBytes(ENVELOPE_BYTES);
        if (envelope.length != ENVELOPE_BYTES) {
            return EMPTY;
        }
        ByteBuffer fields = ByteBuffer.wrap(envelope).order(ByteOrder.LITTLE_ENDIAN);
        if (fields.getInt() != MAGIC || fields.getInt() != key.version()) {
            return EMPTY;
        }
        int length = fields.getInt();
        if (length < HEADER_BYTES || length > MAX_DATA_BYTES) {
            return EMPTY;
        }
        byte[] data = new byte[length];
        if (input.readNBytes(data, 0, length) != length || input.read() != -1) {
            return EMPTY;
        }
        ByteBuffer payload = ByteBuffer.wrap(data);
        return headerMatches(key, payload) && ByteBuffer.wrap(hash(payload)).equals(fields)
                ? data : EMPTY;
    }

    private static boolean headerMatches(DriverKey key, ByteBuffer data) {
        if (data.remaining() < HEADER_BYTES) {
            return false;
        }
        ByteBuffer header = data.slice().order(ByteOrder.LITTLE_ENDIAN);
        if (header.getInt() != HEADER_BYTES || header.getInt() != 1
                || header.getInt() != key.vendor() || header.getInt() != key.device()) {
            return false;
        }
        return header.limit(HEADER_BYTES).equals(ByteBuffer.wrap(key.uuid));
    }

    private static byte[] hash(ByteBuffer data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(data.duplicate());
            return digest.digest();
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }

    private static final class FileDisk implements Disk {
        @Override
        public InputStream read(Path file) throws IOException {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Pipeline cache is not a regular file");
            }
            return Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
        }

        @Override
        public Path temporary(Path file) throws IOException {
            return Files.createTempFile(file.toAbsolutePath().getParent(), "sandpaper-vk-", ".tmp");
        }

        @Override
        public void write(Path file, ByteBuffer envelope, ByteBuffer data) throws IOException {
            try (FileChannel out = FileChannel.open(file, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                ByteBuffer[] parts = {envelope.duplicate(), data.duplicate()};
                while (parts[0].hasRemaining() || parts[1].hasRemaining()) {
                    out.write(parts);
                }
            }
        }

        @Override
        public void replace(Path source, Path target) throws IOException {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }

        @Override
        public void discard(Path file) throws IOException {
            Files.deleteIfExists(file);
        }
    }
}

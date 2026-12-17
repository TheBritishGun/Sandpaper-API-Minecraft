package dev.sandpaper.nativecore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

// Open refuses links; close drops exactly one descriptor.
interface PosixFdSeam {
    int openNoFollow(Path path) throws IOException;

    int read(int fd, ByteBuffer dst) throws IOException;

    void close(int fd);
}

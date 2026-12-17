package dev.sandpaper.api.vk;

import java.util.List;
import java.util.Objects;

public record BufferDesc(
        long sizeBytes,
        List<BufferUse> uses,
        SharingMode sharing,
        int familyA,
        int familyB) {

    public BufferDesc {
        uses = List.copyOf(Objects.requireNonNull(uses, "uses"));
    }
}

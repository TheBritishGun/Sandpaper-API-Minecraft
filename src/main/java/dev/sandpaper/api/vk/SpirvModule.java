package dev.sandpaper.api.vk;

import java.util.Objects;

public record SpirvModule(byte[] littleEndianWords) {
    public SpirvModule {
        littleEndianWords = Objects.requireNonNull(littleEndianWords, "littleEndianWords").clone();
    }

    @Override
    public byte[] littleEndianWords() {
        return littleEndianWords.clone();
    }

    public int byteLength() {
        return littleEndianWords.length;
    }
}

package dev.sandpaper.api.vk;

import java.util.Objects;

public final class ClientId {

    private final String modId;

    public ClientId(String modId) {
        this.modId = Objects.requireNonNull(modId, "modId");
    }

    public String modId() {
        return modId;
    }

    @Override
    public String toString() {
        return "ClientId[" + modId + "]";
    }
}

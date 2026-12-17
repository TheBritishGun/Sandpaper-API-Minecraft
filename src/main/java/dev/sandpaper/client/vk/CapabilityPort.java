package dev.sandpaper.client.vk;

import dev.sandpaper.api.vk.Capability;
import dev.sandpaper.api.vk.FeatureAsk;

// The port half a create-device hook fills.
public interface CapabilityPort extends PortHost {

    Capability capability();

    boolean granted(FeatureAsk ask);

    // False after a hook failure, which leaves the bridge NOT_AVAILABLE.
    default boolean available() {
        return true;
    }
}

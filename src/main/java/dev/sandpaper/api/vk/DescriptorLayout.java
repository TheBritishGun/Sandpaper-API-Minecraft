package dev.sandpaper.api.vk;

import java.util.List;

public record DescriptorLayout(List<DescriptorBinding> bindings) {
    public DescriptorLayout {
        bindings = List.copyOf(bindings);
    }
}

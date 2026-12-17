package dev.sandpaper.client.gui.theme;

import java.lang.ref.WeakReference;
import java.util.function.Supplier;

// Decoded birch palette, kept until the next reload.
final class BirchPalette {

    private static volatile Held held;

    private static final class Held {
        final WeakReference<Object> resources;
        final WeakReference<Object> language;
        final int[] palette;
        Held(WeakReference<Object> resources, WeakReference<Object> language, int[] palette) {
            this.resources = resources;
            this.language = language;
            this.palette = palette;
        }
        WeakReference<Object> resources() { return resources; }
        WeakReference<Object> language() { return language; }
        int[] palette() { return palette; }
    }

    private BirchPalette() {
    }

    // Loads once per reload; lock free for the render thread.
    static void load(Object resourceKey, Object languageKey, int[] target, Supplier<int[]> loader) {
        Held seen = held;
        if (seen == null || seen.resources.get() != resourceKey || seen.language.get() != languageKey) {
            seen = new Held(new WeakReference<>(resourceKey), new WeakReference<>(languageKey), loader.get().clone());
            held = seen;
        }
        System.arraycopy(seen.palette, 0, target, 0, Math.min(seen.palette.length, target.length));
    }
}

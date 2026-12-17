package dev.sandpaper.api.theme;

// Optional frame hints shared by every theme painter.
public interface ThemePainterHints {

    // Called once per frame before paint.
    default void step() {
    }

    // False lets the menu reuse a cached frame.
    default boolean isAnimating() {
        return true;
    }
}

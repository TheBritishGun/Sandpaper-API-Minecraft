package dev.sandpaper.api.theme;

public interface WoodOverlay {
    int size();

    int version();

    boolean isClear();

    int valueAt(int x, int y);
}

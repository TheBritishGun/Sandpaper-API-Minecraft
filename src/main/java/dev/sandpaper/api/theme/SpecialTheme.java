package dev.sandpaper.api.theme;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

public final class SpecialTheme {

    public static final ThemePalette PALETTE = new ThemePalette(
            0xFF39271C, 0xFF271B15, 0xFF15100D,
            0xFF59402B, 0xFF2E2017,
            0xFFC99648, 0xFF71502D, 0xFFF0CE84,
            0xE0251A12, 0xEC493221, 0xCC211912, 0xE65B3D21, 0xF0714B26,
            0x62FFE6A8, 0xAAFFD783,
            0xFFC99648, 0xFFF0CE84, 0xFFFFDB8F, 0xB08A765D,
            0xEB20170F, 0xFFC99648, 0x68F0CE84,
            0xFFF0CE84, 0xA8C99648, 0xFFF0CE84,
            0xFFF5EDE0, 0xFFE0CEB7, 0xFFB2A28E, 0xFFFFD783, 0xFFFFA283,
            0xFFC99648, 0xFFF0CE84);

    public static final ThemeChrome VINE = new ThemeChrome(texture("vine_9slice.png"),
            texture("vine_9slice_hover.png"), 264, 112, 24, 4, 7);

    public static final ThemeBanner CORNERS = new ThemeBanner(texture("ornate_corners.png"), 320, 160,
            0.095F, 0.03F, 0.86F, null, 0, 0, null, 0, 0, false);

    public static final ThemeSounds SOUNDS = new ThemeSounds(
            menuSound("hover"), menuSound("step_forward"), menuSound("step_back"),
            menuSound("reset_default"), menuSound("slider_settle"), menuSound("section_change"),
            menuSound("apply"), menuSound("cancel"), menuSound("special_toggle"),
            menuSound("foam_squish"), menuSound("sanding_stroke"), menuSound("clear_sanding"));

    private SpecialTheme() {
    }

    public static MenuTheme create(Identifier id, Component name, WoodOverlay overlay,
            ThemeCenterpiece.CenterpiecePainter toy) {
        return create(id, name, overlay, toy, SOUNDS);
    }

    public static MenuTheme create(Identifier id, Component name, WoodOverlay overlay,
            ThemeCenterpiece.CenterpiecePainter toy, ThemeSounds sounds) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        ThemeCenterpiece centerpiece = toy == null ? new ThemeCenterpiece.None() : new ThemeCenterpiece.Custom(toy);
        return new MenuTheme(id, name, PALETTE, VINE, CORNERS, new ThemeBackdrop.WorkbenchWood(overlay),
                centerpiece, null, sounds);
    }

    public static MenuTheme create(Identifier id, Component name, ThemePalette palette,
            ThemeBackdrop.BackdropPainter deskOverlay, ThemeCenterpiece.CenterpiecePainter toy,
            ThemeSounds sounds, BooleanSupplier tritiumInk) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        ThemeCenterpiece centerpiece = toy == null ? new ThemeCenterpiece.None() : new ThemeCenterpiece.Custom(toy);
        return new MenuTheme(id, name, palette == null ? PALETTE : palette, VINE, CORNERS,
                new ThemeBackdrop.WorkbenchWood(null, deskOverlay), centerpiece, null,
                sounds == null ? SOUNDS : sounds, tritiumInk);
    }

    private static Identifier menuSound(String key) {
        return Identifier.fromNamespaceAndPath("sandpaper", "menu." + key);
    }

    private static Identifier texture(String file) {
        return Identifier.fromNamespaceAndPath("sandpaper", "textures/gui/theme/" + file);
    }
}

package dev.sandpaper.client.gui.theme;

import dev.sandpaper.api.theme.MenuTheme;
import dev.sandpaper.api.theme.SpecialTheme;
import dev.sandpaper.api.theme.ThemeBackdrop;
import dev.sandpaper.api.theme.ThemeContributor;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

public final class ThemeWorkbenchSkeleton implements ThemeContributor {

    public static final Identifier WORKBENCH_ID = Identifier.fromNamespaceAndPath("sandpaper", "workbench");
    public static final Identifier DEFAULT_ID = Identifier.fromNamespaceAndPath("sandpaper", "default_workbench");

    public ThemeWorkbenchSkeleton() {
    }

    public static MenuTheme workbenchTheme() {
        return specialTheme(SpecialWorkbench.forLiveConfig(), MenuAudio.create());
    }

    static MenuTheme specialTheme(SpecialWorkbench bench, MenuAudio audio) {
        return SpecialTheme.create(WORKBENCH_ID, Component.translatable("sandpaper.theme.workbench"),
                bench.mask(), new SpecialCenterpiece(bench, audio, SpecialTheme.SOUNDS));
    }

    static MenuTheme engineTheme(MenuTheme offered) {
        if (offered.backdrop() instanceof ThemeBackdrop.WorkbenchWood wood) {
            return new MenuTheme(offered.id(), offered.displayName(), offered.palette(), offered.chrome(),
                    offered.banner(),
                    new ThemeBackdrop.Custom(new SpecialBackdrop(wood.overlay(), wood.deskOverlay())),
                    offered.centerpiece(), offered.ambient(), offered.sounds(), offered.tritiumInk());
        }
        return offered;
    }

    public static MenuTheme defaultTheme() {
        return engineTheme(SpecialTheme.create(DEFAULT_ID,
                Component.translatable("sandpaper.theme.workbench"), null, null));
    }

    @Override
    public List<MenuTheme> themes() {
        return List.of(workbenchTheme());
    }

    @Override
    public Identifier defaultThemeId() {
        return WORKBENCH_ID;
    }
}

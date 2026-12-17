package dev.sandpaper.client.gui.theme;

import dev.sandpaper.api.theme.MenuTheme;
import dev.sandpaper.api.theme.ThemeAmbient;
import dev.sandpaper.api.theme.ThemeBackdrop;
import dev.sandpaper.api.theme.ThemeCenterpiece;
import dev.sandpaper.api.theme.ThemeContributor;
import dev.sandpaper.api.theme.ThemeSurface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ThemeRegistry implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(ThemeRegistry.class);
    private static final String HOST_MOD_ID = "sandpaper";
    private static final float MIN_BACKDROP_ALPHA = 0.01f;
    private static final Comparator<Supplied> DISCOVERY_ORDER = Comparator
            .<Supplied>comparingInt(entry -> HOST_MOD_ID.equals(entry.modId()) ? 0 : 1)
            .thenComparing(Supplied::modId);

    record Supplied(String modId, Supplier<ThemeContributor> supplier) {
        Supplied {
            Objects.requireNonNull(modId, "modId");
            Objects.requireNonNull(supplier, "supplier");
        }
    }

    private static final class Contribution {
        final List<MenuTheme> themes;
        final Identifier defaultId;
        final Map<Identifier, Identifier> pages;
        Contribution(List<MenuTheme> themes, Identifier defaultId, Map<Identifier, Identifier> pages) {
            this.themes = themes;
            this.defaultId = defaultId;
            this.pages = pages;
        }
        List<MenuTheme> themes() { return themes; }
        Identifier defaultId() { return defaultId; }
        Map<Identifier, Identifier> pages() { return pages; }
    }

    private static final class Bindings {
        private final Map<Identifier, Identifier> pages = new HashMap<>();
        private Identifier defaultId = null;
    }

    private static final class Registered {
        private final MenuTheme theme;
        private boolean backdropDisabled = false;
        private boolean centerpieceDisabled = false;
        private boolean ambientDisabled = false;

        private Registered(MenuTheme theme) {
            this.theme = theme;
        }
    }

    private final Registered fallback;
    private final Map<Identifier, Registered> registered = new HashMap<>();
    private final Map<String, Bindings> bindings = new HashMap<>();
    // Raw painters still held across later register calls.
    private final Set<AutoCloseable> offeredPainters =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private int engaged = 0;
    private boolean closed = false;

    private ThemeRegistry(MenuTheme fallbackTheme) {
        fallback = new Registered(Objects.requireNonNull(fallbackTheme, "fallbackTheme"));
    }

    public static ThemeRegistry gather(MenuTheme fallbackTheme) {
        return gatherFrom(discover(), fallbackTheme);
    }

    public MenuTheme resolve(String modId, Identifier pageId) {
        if (closed || modId == null) {
            return fallback.theme;
        }
        Bindings mod = bindings.get(modId);
        if (mod == null) {
            return fallback.theme;
        }
        Registered match = pageId == null ? null : registered.get(mod.pages.get(pageId));
        if (match == null) {
            match = registered.get(mod.defaultId);
        }
        if (match != null && engaged < Integer.MAX_VALUE) {
            engaged++;
        }
        return match == null ? fallback.theme : match.theme;
    }

    public int engagedCount() {
        return engaged;
    }

    public int registeredCount() {
        return registered.size();
    }

    public boolean paintBackdrop(MenuTheme theme, ThemeSurface surface, ThemeBackdrop.BackdropContext ctx) {
        Registered state = activeState(theme);
        if (surface == null || ctx == null || state == null || state.backdropDisabled
                || !(theme.backdrop() instanceof ThemeBackdrop.Custom custom)
                || ctx.blendAlpha() < MIN_BACKDROP_ALPHA) {
            return false;
        }
        boolean painted = false;
        try {
            custom.painter().paint(surface, ctx);
            painted = true;
        } catch (Throwable broken) {
            disableBackdrop(state, broken);
        }
        return painted;
    }

    boolean backdropUsable(MenuTheme theme) {
        Registered state = activeState(theme);
        return state != null && !state.backdropDisabled && theme.backdrop() instanceof ThemeBackdrop.Custom;
    }

    void backdropFailed(MenuTheme theme, Throwable broken) {
        Registered state = activeState(theme);
        if (state != null) {
            disableBackdrop(state, broken);
        }
    }

    public boolean paintCenterpiece(MenuTheme theme, ThemeSurface surface, ThemeCenterpiece.CenterpieceContext ctx) {
        Registered state = activeState(theme);
        if (surface == null || ctx == null || state == null || state.centerpieceDisabled
                || !(theme.centerpiece() instanceof ThemeCenterpiece.Custom custom)) {
            return false;
        }
        boolean painted = false;
        try {
            custom.painter().paint(surface, ctx);
            painted = true;
        } catch (Throwable broken) {
            disableCenterpiece(state, broken);
        }
        return painted;
    }

    public boolean pointerDownCenterpiece(MenuTheme theme, double mouseX, double mouseY,
            ThemeCenterpiece.CenterpieceContext ctx) {
        Registered state = activeState(theme);
        if (ctx == null || state == null || state.centerpieceDisabled
                || !(theme.centerpiece() instanceof ThemeCenterpiece.Custom custom)) {
            return false;
        }
        boolean handled = false;
        try {
            handled = custom.painter().pointerDown(mouseX, mouseY, ctx);
        } catch (Throwable broken) {
            disableCenterpiece(state, broken);
        }
        return handled;
    }

    public boolean pointerDraggedCenterpiece(MenuTheme theme, double mouseX, double mouseY,
            ThemeCenterpiece.CenterpieceContext ctx) {
        return routePointer(theme, ctx, painter -> painter.pointerDragged(mouseX, mouseY, ctx));
    }

    public boolean pointerUpCenterpiece(MenuTheme theme, double mouseX, double mouseY,
            ThemeCenterpiece.CenterpieceContext ctx) {
        return routePointer(theme, ctx, painter -> painter.pointerUp(mouseX, mouseY, ctx));
    }

    private boolean routePointer(MenuTheme theme, ThemeCenterpiece.CenterpieceContext ctx,
            java.util.function.Predicate<ThemeCenterpiece.CenterpiecePainter> call) {
        Registered state = activeState(theme);
        if (ctx == null || state == null || state.centerpieceDisabled
                || !(theme.centerpiece() instanceof ThemeCenterpiece.Custom custom)) {
            return false;
        }
        boolean handled = false;
        try {
            handled = call.test(custom.painter());
        } catch (Throwable broken) {
            disableCenterpiece(state, broken);
        }
        return handled;
    }

    public boolean paintAmbient(MenuTheme theme, ThemeSurface surface, ThemeBackdrop.BackdropContext ctx) {
        Registered state = activeState(theme);
        if (surface == null || ctx == null || state == null || state.ambientDisabled) {
            return false;
        }
        ThemeAmbient painter = theme.ambient();
        if (painter == null) {
            return false;
        }
        boolean painted = false;
        try {
            painter.paint(surface, ctx);
            painted = true;
        } catch (Throwable broken) {
            disableAmbient(state, broken);
        }
        return painted;
    }

    // Steps each live painter once, skipping those done stepped.
    void stepPainters(MenuTheme theme, MenuTheme done) {
        Registered state = activeState(theme);
        if (state == null) {
            return;
        }
        Registered before = activeState(done);
        ThemeAmbient ambient = theme.ambient();
        if (ambient != null && !state.ambientDisabled && !holdsLive(before, ambient)) {
            try {
                ambient.step();
            } catch (Throwable broken) {
                disableAmbient(state, broken);
            }
        }
        if (!state.backdropDisabled && theme.backdrop() instanceof ThemeBackdrop.Custom custom
                && !holdsLive(before, custom.painter())
                && (state.ambientDisabled || custom.painter() != (Object) ambient)) {
            try {
                custom.painter().step();
            } catch (Throwable broken) {
                disableBackdrop(state, broken);
            }
        }
        if (!state.centerpieceDisabled && theme.centerpiece() instanceof ThemeCenterpiece.Custom custom
                && !holdsLive(before, custom.painter())
                && (state.ambientDisabled || custom.painter() != (Object) ambient)
                && (state.backdropDisabled || !(theme.backdrop() instanceof ThemeBackdrop.Custom back)
                        || custom.painter() != (Object) back.painter())) {
            try {
                custom.painter().step();
            } catch (Throwable broken) {
                disableCenterpiece(state, broken);
            }
        }
    }

    private static boolean holdsLive(Registered state, Object painter) {
        if (state == null) {
            return false;
        }
        MenuTheme theme = state.theme;
        return !state.ambientDisabled && theme.ambient() == painter
                || !state.backdropDisabled && theme.backdrop() instanceof ThemeBackdrop.Custom back
                        && back.painter() == painter
                || !state.centerpieceDisabled && theme.centerpiece() instanceof ThemeCenterpiece.Custom hero
                        && hero.painter() == painter;
    }

    // A throwing isAnimating disables its layer, like a paint throw.
    boolean painterAnimating(MenuTheme theme) {
        Registered state = activeState(theme);
        if (state == null) {
            return false;
        }
        ThemeAmbient ambient = theme.ambient();
        if (ambient != null && !state.ambientDisabled) {
            try {
                if (ambient.isAnimating()) {
                    return true;
                }
            } catch (Throwable broken) {
                disableAmbient(state, broken);
            }
        }
        if (!state.backdropDisabled && theme.backdrop() instanceof ThemeBackdrop.Custom custom) {
            try {
                if (custom.painter().isAnimating()) {
                    return true;
                }
            } catch (Throwable broken) {
                disableBackdrop(state, broken);
            }
        }
        if (!state.centerpieceDisabled && theme.centerpiece() instanceof ThemeCenterpiece.Custom custom) {
            try {
                return custom.painter().isAnimating();
            } catch (Throwable broken) {
                disableCenterpiece(state, broken);
            }
        }
        return false;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        Set<AutoCloseable> retired = Collections.newSetFromMap(new IdentityHashMap<>());
        closeTheme(fallback.theme, retired);
        for (Registered entry : registered.values()) {
            closeTheme(entry.theme, retired);
        }
    }

    static ThemeRegistry gatherFrom(List<Supplied> contributors, MenuTheme fallbackTheme) {
        Objects.requireNonNull(contributors, "contributors");
        ThemeRegistry made = new ThemeRegistry(fallbackTheme);
        for (Supplied entry : contributors) {
            if (entry == null) {
                LOGGER.error("A null theme contributor was skipped.");
                continue;
            }
            Contribution offered = read(entry);
            if (offered != null) {
                made.register(entry.modId(), offered);
            }
        }
        return made;
    }

    private static List<Supplied> discover() {
        List<EntrypointContainer<ThemeContributor>> found = List.of();
        try {
            found = new ArrayList<>(FabricLoader.getInstance().getEntrypointContainers(
                    ThemeContributor.ENTRYPOINT, ThemeContributor.class));
        } catch (Throwable broken) {
            LOGGER.error("Sandpaper could not list theme contributors.", broken);
        }
        List<Supplied> contributors = new ArrayList<>(found.size());
        for (EntrypointContainer<ThemeContributor> container : found) {
            try {
                String modId = container.getProvider().getMetadata().getId();
                contributors.add(new Supplied(modId, container::getEntrypoint));
            } catch (Throwable broken) {
                LOGGER.error("Sandpaper could not identify a theme contributor.", broken);
            }
        }
        contributors.sort(DISCOVERY_ORDER);
        return contributors;
    }

    private static Contribution read(Supplied entry) {
        Contribution offered = null;
        List<MenuTheme> raw = null;
        try {
            ThemeContributor contributor = Objects.requireNonNull(entry.supplier().get(), "null entrypoint");
            raw = contributor.themes();
            List<MenuTheme> themes = List.copyOf(raw);
            Identifier defaultId = contributor.defaultThemeId();
            Map<Identifier, Identifier> pages = Map.copyOf(contributor.pageThemes());
            offered = new Contribution(themes, defaultId, pages);
        } catch (Throwable broken) {
            LOGGER.error("Mod {} failed to contribute themes for this menu.", entry.modId(), broken);
            closeAll(raw);
        }
        return offered;
    }

    // Closes painters of themes built before a refused contribution.
    private static void closeAll(List<MenuTheme> raw) {
        if (raw == null) {
            return;
        }
        Set<AutoCloseable> retired = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            for (MenuTheme theme : raw) {
                if (theme != null) {
                    closeTheme(theme, retired);
                }
            }
        } catch (Throwable broken) {
            LOGGER.error("A refused theme contribution could not be fully closed.", broken);
        }
    }

    private void register(String modId, Contribution offered) {
        List<MenuTheme> skipped = null;
        for (MenuTheme theme : offered.themes()) {
            Identifier id = theme.id();
            if (fallback.theme.id().equals(id) || registered.containsKey(id)) {
                LOGGER.error("Mod {} supplied duplicate theme {}. The theme was skipped.", modId, id);
                if (skipped == null) {
                    skipped = new ArrayList<>();
                }
                skipped.add(theme);
                continue;
            }
            registered.put(id, new Registered(ThemeWorkbenchSkeleton.engineTheme(theme)));
            collectPainters(theme, offeredPainters);
        }
        if (skipped != null) {
            // Built after the loop, so later aliases stay live.
            Set<AutoCloseable> active = Collections.newSetFromMap(new IdentityHashMap<>());
            collectPainters(fallback.theme, active);
            for (Registered entry : registered.values()) {
                collectPainters(entry.theme, active);
            }
            active.addAll(offeredPainters);
            for (MenuTheme theme : skipped) {
                closeTheme(theme, active);
            }
        }
        Bindings mod = bindings.computeIfAbsent(modId, unused -> new Bindings());
        if (mod.defaultId == null) {
            mod.defaultId = offered.defaultId();
        }
        for (Map.Entry<Identifier, Identifier> page : offered.pages().entrySet()) {
            mod.pages.putIfAbsent(page.getKey(), page.getValue());
        }
    }

    private Registered activeState(MenuTheme theme) {
        if (closed || theme == null) {
            return null;
        }
        Registered state = theme == fallback.theme ? fallback : registered.get(theme.id());
        return state != null && state.theme == theme ? state : null;
    }

    private static void disableBackdrop(Registered state, Throwable broken) {
        state.backdropDisabled = true;
        LOGGER.error("Theme {} backdrop failed and was disabled for this menu.", state.theme.id(), broken);
    }

    private static void disableAmbient(Registered state, Throwable broken) {
        state.ambientDisabled = true;
        LOGGER.error("Theme {} ambient layer failed and was disabled for this menu.", state.theme.id(), broken);
    }

    private static void disableCenterpiece(Registered state, Throwable broken) {
        state.centerpieceDisabled = true;
        LOGGER.error("Theme {} centerpiece failed and was disabled for this menu.", state.theme.id(), broken);
    }

    private static void closeTheme(MenuTheme theme, Set<AutoCloseable> retired) {
        if (theme.backdrop() instanceof ThemeBackdrop.Custom backdrop) {
            closePainter(theme.id(), "backdrop", backdrop.painter(), retired);
        }
        if (theme.backdrop() instanceof ThemeBackdrop.WorkbenchWood wood
                && wood.deskOverlay() != null) {
            closePainter(theme.id(), "desk", wood.deskOverlay(), retired);
        }
        if (theme.centerpiece() instanceof ThemeCenterpiece.Custom centerpiece) {
            closePainter(theme.id(), "centerpiece", centerpiece.painter(), retired);
        }
        ThemeAmbient ambient = theme.ambient();
        if (ambient != null) {
            closePainter(theme.id(), "ambient", ambient, retired);
        }
    }

    // Collects live painters, so a skip closes only unshared ones.
    private static void collectPainters(MenuTheme theme, Set<AutoCloseable> live) {
        if (theme.backdrop() instanceof ThemeBackdrop.Custom backdrop) {
            live.add(backdrop.painter());
        }
        if (theme.backdrop() instanceof ThemeBackdrop.WorkbenchWood wood
                && wood.deskOverlay() != null) {
            live.add(wood.deskOverlay());
        }
        if (theme.centerpiece() instanceof ThemeCenterpiece.Custom centerpiece) {
            live.add(centerpiece.painter());
        }
        ThemeAmbient ambient = theme.ambient();
        if (ambient != null) {
            live.add(ambient);
        }
    }

    private static void closePainter(Identifier themeId, String layer, AutoCloseable painter,
            Set<AutoCloseable> retired) {
        if (!retired.add(painter)) {
            return;
        }
        try {
            painter.close();
        } catch (Throwable broken) {
            LOGGER.error("Theme {} {} failed to close.", themeId, layer, broken);
        }
    }
}

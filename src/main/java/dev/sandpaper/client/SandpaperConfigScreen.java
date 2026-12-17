package dev.sandpaper.client;
import dev.sandpaper.Sandpaper;
import dev.sandpaper.api.settings.OptionSpec;
import dev.sandpaper.api.settings.SettingsContributor;
import dev.sandpaper.api.settings.SettingsGroup;
import dev.sandpaper.api.settings.SettingsPage;
import dev.sandpaper.client.font.FontPicker;
import dev.sandpaper.client.font.SandpaperFonts;
import dev.sandpaper.client.gui.AeroConfigScreen;
import dev.sandpaper.client.gui.SettingsContributions;
import dev.sandpaper.client.gui.theme.SpecialCenterpiece;
import dev.sandpaper.config.FontScope;
import dev.sandpaper.config.SandpaperConfig;
import dev.sandpaper.font.FontLibrary.Face;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
public final class SandpaperConfigScreen implements SettingsContributor {
    private static final Logger LOGGER = LoggerFactory.getLogger(Sandpaper.MOD_ID);
    private static final SystemToast.SystemToastId SAVE_FAILED_TOAST =
            new SystemToast.SystemToastId();
    private static final SystemToast.SystemToastId FONT_PICK_DROPPED_TOAST =
            new SystemToast.SystemToastId();
    private static final SandpaperConfig DEFAULT_CONFIG = new SandpaperConfig();
    private static final Identifier SCHEDULING_ID =
            Identifier.fromNamespaceAndPath(Sandpaper.MOD_ID, "scheduling");
    private static final Identifier LETTERING_ID =
            Identifier.fromNamespaceAndPath(Sandpaper.MOD_ID, "lettering");
    private static final Identifier APPEARANCE_ID =
            Identifier.fromNamespaceAndPath(Sandpaper.MOD_ID, "appearance");
    private static final int FONT_SIZE_STEP = 5;
    private static final float OVERSAMPLE_STEP = 0.5f;
    private static FaceLabels cachedFaceLabels;
    // Called reflectively by the mod loader.
    public SandpaperConfigScreen() {
    }
    // Opens the shared settings screen.
    public static Screen create(Screen parent) {
        return AeroConfigScreen.forMod(parent, Component.translatable("sandpaper.screen.title"),
                SandpaperFonts::lettering, Sandpaper.MOD_ID, null);
    }
    @Override
    public List<SettingsPage> pages() {
        SandpaperConfig live = Sandpaper.config();
        return List.of(
                new SettingsPage(
                        SCHEDULING_ID,
                        Component.translatable("sandpaper.config.category.scheduling"),
                        List.of(diagnostics(live, DEFAULT_CONFIG))),
                new SettingsPage(
                        LETTERING_ID,
                        Component.translatable("sandpaper.config.category.lettering"),
                        lettering(live, DEFAULT_CONFIG, SandpaperFonts.fonts().faces())),
                new SettingsPage(
                        APPEARANCE_ID,
                        Component.translatable("sandpaper.config.category.appearance"),
                        List.of(themes(live, DEFAULT_CONFIG))));
    }
    // Wakes the Clear sanding row after each stroke.
    @Override
    public void screenOpened(Rules rules) {
        SpecialCenterpiece.onSandingEnded(rules::askAgain);
    }
    // Returns true when the write was accepted.
    @Override
    public boolean save() {
        try {
            return Sandpaper.saveInBackground(SandpaperConfigScreen::reportSaveFailed);
        } finally {
            SandpaperFonts.settingsSaved();
        }
    }
    private static void reportSaveFailed() {
        if (raiseToast(SAVE_FAILED_TOAST,
                Component.translatableWithFallback("sandpaper.toast.save_failed.title",
                        "Sandpaper settings not saved"),
                Component.translatableWithFallback("sandpaper.toast.save_failed.body",
                        "Not saved. Check the log"))) {
            SettingsContributions.reportedOwnSaveFailure();
        }
    }
    private static boolean raiseToast(SystemToast.SystemToastId id, Component title,
            Component body) {
        Minecraft client = Minecraft.getInstance();
        if (client == null) {
            return false;
        }
        SystemToast.addOrUpdate(client.gui.toastManager(), id, title, body);
        return true;
    }
    private static SettingsGroup diagnostics(SandpaperConfig c, SandpaperConfig defaults) {
        return new SettingsGroup(
                Component.translatable("sandpaper.config.group.diagnostics"),
                List.of(
                        new OptionSpec.Toggle(
                                Component.translatable("sandpaper.option.debug_readout"),
                                Component.translatable("sandpaper.option.debug_readout.desc"),
                                defaults.debugReadout,
                                c.debugReadout,
                                v -> c.debugReadout = v),
                        new OptionSpec.Toggle(
                                Component.translatable("sandpaper.option.verbose_logging"),
                                Component.translatable("sandpaper.option.verbose_logging.desc"),
                                defaults.verboseLogging,
                                c.verboseLogging,
                                v -> c.verboseLogging = v)));
    }
    private static SettingsGroup themes(SandpaperConfig c, SandpaperConfig defaults) {
        return new SettingsGroup(
                Component.translatable("sandpaper.config.group.themes"),
                List.of(
                        new OptionSpec.Button(
                                Component.translatable("sandpaper.option.clear_sanding"),
                                Component.translatable("sandpaper.option.clear_sanding.desc"),
                                Component.translatable("sandpaper.option.clear_sanding.button"),
                                SpecialCenterpiece::clearActiveSanding,
                                SpecialCenterpiece::hasSanding)));
    }
    private static List<SettingsGroup> lettering(SandpaperConfig c, SandpaperConfig defaults,
            List<Face> faces) {
        String stored = SandpaperConfig.normaliseFontId(c.fontId);
        List<String> ids = faceIds(faces, stored);
        String[] chosen = {stored};
        BooleanSupplier picked = () -> !chosen[0].isEmpty();
        List<FontScope> scopes = List.of(FontScope.values());
        return List.of(new SettingsGroup(
                Component.translatable("sandpaper.config.group.font"),
                List.of(
                        new OptionSpec.Choice(
                                Component.translatable("sandpaper.option.font_face"),
                                Component.translatable("sandpaper.option.font_face.desc"),
                                faceLabels(faces, ids),
                                ids.indexOf(""),
                                ids.indexOf(stored),
                                index -> c.fontId = ids.get(index),
                                null,
                                index -> chosen[0] = ids.get(index)),
                        new OptionSpec.Choice(
                                Component.translatable("sandpaper.option.font_scope"),
                                Component.translatable("sandpaper.option.font_scope.desc"),
                                scopeLabels(scopes),
                                scopes.indexOf(defaults.fontScope),
                                scopes.indexOf(SandpaperConfig.normaliseFontScope(c.fontScope)),
                                index -> c.fontScope = scopes.get(index),
                                picked,
                                null),
                        new OptionSpec.IntSlider(
                                Component.translatable("sandpaper.option.font_size"),
                                Component.translatable("sandpaper.option.font_size.desc"),
                                defaults.fontSizePercent,
                                c.fontSizePercent,
                                v -> c.fontSizePercent = v,
                                SandpaperConfig.MIN_FONT_SIZE_PERCENT,
                                SandpaperConfig.MAX_FONT_SIZE_PERCENT,
                                FONT_SIZE_STEP,
                                picked,
                                null),
                        new OptionSpec.FloatSlider(
                                Component.translatable("sandpaper.option.font_oversample"),
                                Component.translatable("sandpaper.option.font_oversample.desc"),
                                defaults.fontOversample,
                                c.fontOversample,
                                v -> c.fontOversample = v,
                                SandpaperConfig.MIN_FONT_OVERSAMPLE,
                                SandpaperConfig.MAX_FONT_OVERSAMPLE,
                                OVERSAMPLE_STEP,
                                picked,
                                null))),
                new SettingsGroup(
                Component.translatable("sandpaper.config.group.font_files"),
                List.of(
                        new OptionSpec.Button(
                                Component.translatable("sandpaper.option.font_add"),
                                Component.translatable("sandpaper.option.font_add.desc"),
                                Component.translatable("sandpaper.option.font_add.button"),
                                () -> {
                                    AeroConfigScreen requestedBy = currentConfigScreen();
                                    FontPicker.pick(SandpaperFonts.fonts(),
                                            SandpaperFonts::invalidateLettering,
                                            id -> adoptFont(c, requestedBy, id));
                                },
                                FontPicker::available),
                        new OptionSpec.Button(
                                Component.translatable("sandpaper.option.font_folder"),
                                Component.translatable("sandpaper.option.font_folder.desc"),
                                Component.translatable("sandpaper.option.font_folder.button"),
                                () -> FontPicker.openFolder(SandpaperFonts.fontDirectory())))));
    }
    private static List<String> faceIds(List<Face> faces, String stored) {
        List<String> ids = new ArrayList<>(faces.size() + 2);
        ids.add("");
        for (Face face : faces) {
            ids.add(face.id());
        }
        if (!ids.contains(stored)) {
            ids.add(stored);
        }
        return List.copyOf(ids);
    }
    private static final class FaceLabels {
        final List<Face> faces;
        final long revision;
        final Map<String, Component> labels;
        FaceLabels(List<Face> faces, long revision, Map<String, Component> labels) {
            this.faces = faces;
            this.revision = revision;
            this.labels = labels;
        }
        List<Face> faces() { return faces; }
        long revision() { return revision; }
        Map<String, Component> labels() { return labels; }
    }
    private static List<Component> faceLabels(List<Face> faces, List<String> ids) {
        Map<String, Component> available = cachedLabelsFor(faces);
        List<Component> labels = new ArrayList<>(ids.size());
        for (String id : ids) {
            Component label = available.get(id);
            labels.add(label == null ? unlistedFaceLabel(id) : label);
        }
        return labels;
    }
    private static Map<String, Component> cachedLabelsFor(List<Face> faces) {
        FaceLabels before = cachedFaceLabels;
        long revision = SandpaperFonts.fonts().scanRevision();
        // A rescan changes the revision, so labels are checked again.
        if (before != null && before.faces() == faces && before.revision() == revision) {
            return before.labels();
        }
        Map<String, Component> labels = HashMap.newHashMap(faces.size());
        for (Face face : faces) {
            String id = face.id();
            labels.put(id, SandpaperFonts.usableFace(id)
                    ? Component.literal(face.displayName()) : unavailableFaceLabel(id));
        }
        FaceLabels next = new FaceLabels(faces, revision, Map.copyOf(labels));
        cachedFaceLabels = next;
        return next.labels();
    }
    private static Component unlistedFaceLabel(String id) {
        if (id.isEmpty()) {
            return Component.translatable("sandpaper.option.font_face.default");
        }
        return SandpaperFonts.usableFace(id) ? Component.literal(id) : unavailableFaceLabel(id);
    }
    private static Component unavailableFaceLabel(String id) {
        return Component.translatableWithFallback("sandpaper.option.font_face.unavailable",
                "Unavailable: %s", id);
    }
    private static List<Component> scopeLabels(List<FontScope> scopes) {
        List<Component> labels = new ArrayList<>(scopes.size());
        for (FontScope scope : scopes) {
            labels.add(scope == FontScope.LETTERING
                    ? Component.translatableWithFallback("sandpaper.option.font_scope.lettering", "Settings and Map")
                    : Component.translatableWithFallback("sandpaper.option.font_scope.everything", "Every Game Font"));
        }
        return labels;
    }
    static void adoptFont(SandpaperConfig editing, AeroConfigScreen requestedBy,
            String chosen) {
        if (requestedBy == null || requestedBy != currentConfigScreen()) {
            LOGGER.warn("a font pick was dropped; face {} installed but "
                    + "not selected.", chosen);
            reportFontPickDropped();
            return;
        }
        requestedBy.rebuildKeepingEdits(() -> editing.fontId = chosen,
                SandpaperConfigScreen::reportFontPickDropped);
    }
    private static AeroConfigScreen currentConfigScreen() {
        Minecraft client = Minecraft.getInstance();
        if (client == null) {
            return null;
        }
        return client.gui.screen() instanceof AeroConfigScreen open ? open : null;
    }
    private static void reportFontPickDropped() {
        raiseToast(FONT_PICK_DROPPED_TOAST,
                Component.translatableWithFallback("sandpaper.toast.font_pick_dropped.title",
                        "Font not selected"),
                Component.translatableWithFallback("sandpaper.toast.font_pick_dropped.body",
                        "Font copied, not selected. Open settings to choose it"));
    }
}

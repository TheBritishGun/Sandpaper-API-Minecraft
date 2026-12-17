package dev.sandpaper.client.gui;
import com.mojang.blaze3d.platform.InputConstants;
import dev.sandpaper.Sandpaper;
import dev.sandpaper.client.gui.options.Opt;
import dev.sandpaper.client.gui.theme.ThemeGameSurface;
import dev.sandpaper.client.gui.theme.ThemeMenuSession;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
public final class AeroConfigScreen extends Screen {
    private static final Logger LOGGER = LoggerFactory.getLogger(Sandpaper.MOD_ID);
    private static final long DONE_SAVE_TIMEOUT_NS = 2_000_000_000L;
    private static final SystemToast.SystemToastId STAGE_FAILED_TOAST =
            new SystemToast.SystemToastId();
    private static final SystemToast.SystemToastId SETTINGS_NOT_SAVED_TOAST =
            new SystemToast.SystemToastId();
    private static final SystemToast.SystemToastId REBUILD_REFUSED_TOAST =
            new SystemToast.SystemToastId();
    private final Screen parent;
    private final SettingsContributions contributions;
    private final UnaryOperator<Font> lettering;
    private final Runnable onShown;
    private final Runnable onHidden;
    private final Runnable onRetired;
    private final AeroPainter painter;
    private AeroGameSurface surface;
    private ThemeMenuSession themeSession = null;
    private ThemeGameSurface themeSurface = null;
    private Font lastPaintedFont;
    private Language lastLanguage;
    private boolean awaitingDoneSave;
    private long doneSaveStarted;
    private Applied doneApplied;
    private boolean retired;
    private boolean rebuilding;
    private boolean resizing;
    public AeroConfigScreen(Screen parent, Component title, UnaryOperator<Font> lettering) {
        this(parent, title, lettering, () -> { });
    }
    public AeroConfigScreen(Screen parent, Component title, UnaryOperator<Font> lettering,
            Runnable onRetired) {
        this(parent, title, lettering, () -> { }, () -> { }, onRetired);
    }
    public AeroConfigScreen(Screen parent, Component title, UnaryOperator<Font> lettering,
            Runnable onShown, Runnable onHidden, Runnable onRetired) {
        this(parent, title, lettering, null, onShown, onHidden, onRetired);
    }
    // Opens on the named mod's first page.
    public static AeroConfigScreen forMod(Screen parent, Component title,
            UnaryOperator<Font> lettering, String modId, String pageTitle) {
        return new AeroConfigScreen(parent, title, lettering, null, () -> { }, () -> { },
                () -> { }, modId, pageTitle);
    }
    private AeroConfigScreen(Screen parent, Component title, UnaryOperator<Font> lettering,
            Identifier pageInView, Runnable onShown, Runnable onHidden, Runnable onRetired) {
        this(parent, title, lettering, pageInView, onShown, onHidden, onRetired, null, null);
    }
    private AeroConfigScreen(Screen parent, Component title, UnaryOperator<Font> lettering,
            Identifier pageInView, Runnable onShown, Runnable onHidden, Runnable onRetired,
            String jumpMod, String jumpTitle) {
        super(title);
        this.parent = parent;
        this.lettering = lettering;
        this.onShown = Objects.requireNonNull(onShown, "onShown");
        this.onHidden = Objects.requireNonNull(onHidden, "onHidden");
        this.onRetired = Objects.requireNonNull(onRetired, "onRetired");
        this.contributions = SettingsContributions.gather(
                parent instanceof AeroConfigScreen screen ? screen.contributions : null);
        createThemeSession();
        this.painter = new AeroPainter(title.getString(), contributions.pages(), themeSession);
        this.painter.onApply(this::applyAndReport);
        this.painter.onDone(this::applyAndClose);
        this.painter.onCancel(this::onClose);
        if (pageInView != null) {
            for (int index = 0; index < contributions.contributed().size(); index++) {
                if (pageInView.equals(contributions.contributed().get(index).id())) {
                    painter.restorePage(index);
                    break;
                }
            }
        } else if (jumpMod != null || jumpTitle != null) {
            List<String> modIds = new ArrayList<>();
            for (SettingsContributions.Contributed one : contributions.contributed()) {
                modIds.add(one.modId());
            }
            painter.restorePage(AeroPainter.jumpTarget(modIds, contributions.pages(), jumpMod,
                    jumpTitle));
        }
        this.painter.onButton(Opt.Action::run);
        this.painter.onPress(this::playClick);
    }
    @Override
    protected void init() {
        onShown.run();
        contributions.screenShown();
        syncThemeSession();
        if (!resizing) {
            AeroGameSurface.forgetTextWidths();
        }
        painter.layout(width, height);
        painter.forgetFooterWrap();
    }
    @Override
    public void resize(int width, int height) {
        resizing = true;
        try {
            super.resize(width, height);
        } finally {
            resizing = false;
        }
    }
    @Override
    public void extractBackground(GuiGraphicsExtractor gfx, int mouseX, int mouseY,
            float partial) {
    }
    @Override
    public void extractRenderState(GuiGraphicsExtractor gfx, int mouseX, int mouseY,
            float partial) {
        if (pollPendingDoneSave()) {
            return;
        }
        updateSurface(gfx);
        syncThemeSession();
        Language language = Language.getInstance();
        if (language != lastLanguage || surface.font() != lastPaintedFont) {
            painter.refreshTitle(getTitle());
            painter.forgetFooterWrap();
            painter.layout(width, height);
            lastLanguage = language;
            lastPaintedFont = surface.font();
        } else {
            painter.layoutFrame(width, height);
        }
        if (themeSession != null) {
            themeSurface.retarget(gfx, surface.font());
            themeSession.bindSurface(themeSurface);
            try {
                surface.beginBlurredStratum();
                painter.paintThemed(surface, mouseX, mouseY, System.nanoTime());
            } finally {
                themeSession.bindSurface(null);
            }
        }
        super.extractRenderState(gfx, mouseX, mouseY, partial);
    }
    private void updateSurface(GuiGraphicsExtractor gfx) {
        AeroGameSurface.refreshTextWidths(Language.getInstance());
        surface = AeroGameSurface.of(surface, gfx, minecraft, lettering, false);
        painter.layoutSurface(surface);
    }

    private void syncThemeSession() {
        if (!retired) {
            if (themeSession == null) {
                openThemeSession();
            }
        } else {
            closeThemeSession();
        }
    }
    private void createThemeSession() {
        themeSession = ThemeMenuSession.open(contributions.contributed());
        themeSurface = new ThemeGameSurface();
    }
    private void openThemeSession() {
        createThemeSession();
        painter.onCancel(this::onClose);
        painter.attachThemeSession(themeSession);
    }
    private void closeThemeSession() {
        if (themeSession != null) {
            try {
                painter.attachThemeSession(null);
            } finally {
                themeSession.close();
                themeSession = null;
                themeSurface = null;
            }
        }
    }
    public void rebuildKeepingEdits(Runnable between) {
        rebuildKeepingEdits(between, this::reportRebuildRefused);
    }
    public void rebuildKeepingEdits(Runnable between, Runnable refused) {
        if (awaitingDoneSave) {
            LOGGER.error("rebuild refused, a Done save is pending.");
            if (refused != null) {
                refused.run();
            }
            return;
        }
        int pageIndex = painter.page();
        Identifier pageInView = pageIndex >= 0 && pageIndex < contributions.contributed().size()
                ? contributions.contributed().get(pageIndex).id() : null;
        if (!stage()) {
            LOGGER.error("a row failed to hand its value to its mod; rebuilt without it.");
            reportStageFailed();
        }
        if (between != null) {
            between.run();
        }
        AeroConfigScreen replacement = new AeroConfigScreen(parent, getTitle(), lettering, pageInView,
                onShown, onHidden, onRetired);
        onHidden.run();
        rebuilding = true;
        try {
            client().setScreenAndShow(replacement);
            retire(false);
        } finally {
            rebuilding = false;
        }
    }
    private boolean stage() {
        painter.commitEditing();
        return contributions.applyAll();
    }
    private Applied applyNow() {
        boolean staged = stage();
        boolean written = contributions.saveAll();
        return new Applied(staged, written, contributions.saveFailureUnreported(),
                contributions.saveRound());
    }
    private void applyAndReport() {
        Applied applied = applyNow();
        if (!applied.staged() || !applied.written()) {
            reportFailures(applied.staged(), applied.unreported());
        }
    }
    private void applyAndClose() {
        if (awaitingDoneSave) {
            return;
        }
        Applied applied = applyNow();
        if (Sandpaper.hasPendingBackgroundSave()) {
            doneApplied = applied;
            doneSaveStarted = System.nanoTime();
            awaitingDoneSave = true;
            return;
        }
        finishDone(applied.staged(), applied.written(), applied.unreported());
    }
    private static final class Applied {
        final boolean staged;
        final boolean written;
        final boolean unreported;
        final SettingsContributions.SaveRound round;
        Applied(boolean staged, boolean written, boolean unreported, SettingsContributions.SaveRound round) {
            this.staged = staged;
            this.written = written;
            this.unreported = unreported;
            this.round = round;
        }
        boolean staged() { return staged; }
        boolean written() { return written; }
        boolean unreported() { return unreported; }
        SettingsContributions.SaveRound round() { return round; }
    }
    private void finishDone(boolean staged, boolean written, boolean unreported) {
        if (staged && written) {
            close();
            return;
        }
        LOGGER.error("a setting did not reach its mod; screen stays open.");
        reportFailures(staged, unreported);
    }
    private void reportFailures(boolean staged, boolean unreported) {
        if (!staged) {
            reportStageFailed();
        }
        if (unreported) {
            SystemToast.addOrUpdate(client().gui.toastManager(), SETTINGS_NOT_SAVED_TOAST,
                    Component.translatableWithFallback("sandpaper.toast.settings_not_saved.title",
                            "Settings not saved"),
                    Component.translatableWithFallback("sandpaper.toast.settings_not_saved.body",
                            "Some settings not saved. Check the log"));
        }
    }
    private boolean pollPendingDoneSave() {
        if (!awaitingDoneSave) {
            return false;
        }
        boolean pending = Sandpaper.hasPendingBackgroundSave();
        if (pending && System.nanoTime() - doneSaveStarted < DONE_SAVE_TIMEOUT_NS) {
            return false;
        }
        Applied applied = clearDoneWait();
        boolean saved = !pending && Sandpaper.lastBackgroundSaveSucceeded();
        boolean written = applied.written() && saved;
        boolean unreported = applied.unreported() || (!saved && !applied.round().reportedSince());
        if (pending) {
            LOGGER.warn("The settings save did not finish in time.");
        }
        finishDone(applied.staged(), written, unreported);
        return applied.staged() && written;
    }

    @Override
    public void tick() {
        pollPendingDoneSave();
    }

    private Applied clearDoneWait() {
        awaitingDoneSave = false;
        Applied applied = doneApplied;
        doneApplied = null;
        return applied;
    }

    private void reportStageFailed() {
        SystemToast.addOrUpdate(client().gui.toastManager(), STAGE_FAILED_TOAST,
                Component.translatableWithFallback("sandpaper.toast.stage_failed.title",
                        "Setting not carried over"),
                Component.translatableWithFallback("sandpaper.toast.stage_failed.body",
                        "Setting not applied. Check the log"));
    }
    @Override
    public void onClose() {
        if (!awaitingDoneSave) {
            close();
        }
    }
    private void close() {
        retire(true);
        client().setScreenAndShow(parent);
    }
    @Override
    public void removed() {
        contributions.screenRemoved();
        if (!retired && !rebuilding) {
            onHidden.run();
        }
        closeThemeSession();
        if (retired || rebuilding) {
            return;
        }
        if (client().gui.screen() == null) {
            retire(true);
            return;
        }
        // The screen changes after removed returns.
        client().schedule(() -> {
            Screen current = client().gui.screen();
            if (current == null || current == parent) {
                retire(true);
            }
        });
    }
    private void retire(boolean finish) {
        if (retired) {
            return;
        }
        retired = true;
        contributions.screenClosed();
        closeThemeSession();
        if (finish) {
            onRetired.run();
        }
    }
    private void reportRebuildRefused() {
        SystemToast.addOrUpdate(client().gui.toastManager(), REBUILD_REFUSED_TOAST,
                Component.translatableWithFallback("sandpaper.toast.rebuild_refused.title",
                        "Screen not rebuilt"),
                Component.translatableWithFallback("sandpaper.toast.rebuild_refused.body",
                        "Not changed. Try again when saving finishes"));
    }
    private Minecraft client() {
        return minecraft == null ? Minecraft.getInstance() : minecraft;
    }
    private void playClick() {
        AbstractWidget.playButtonClickSound(client().getSoundManager());
    }
    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (awaitingDoneSave) {
            return true;
        }
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        return painter.click((int) event.x(), (int) event.y(), event.button());
    }
    @Override
    public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        if (awaitingDoneSave) {
            return true;
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT && painter.dragging()) {
            painter.drag((int) event.x(), (int) event.y());
            return true;
        }
        return super.mouseDragged(event, deltaX, deltaY);
    }
    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (awaitingDoneSave) {
            return true;
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            painter.release();
        }
        return super.mouseReleased(event);
    }
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double deltaX, double deltaY) {
        if (awaitingDoneSave) {
            return true;
        }
        if (painter.scroll(deltaY)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, deltaX, deltaY);
    }
    @Override
    public boolean charTyped(CharacterEvent event) {
        if (awaitingDoneSave) {
            return true;
        }
        return painter.codepointTyped(event.codepoint()) || super.charTyped(event);
    }
    @Override
    public boolean keyPressed(KeyEvent event) {
        if (awaitingDoneSave) {
            if (event.key() == InputConstants.KEY_ESCAPE) {
                clearDoneWait();
                close();
            }
            return true;
        }
        if (event.isPaste()) {
            if (painter.pasteTarget()
                    && painter.paste(client().keyboardHandler.getClipboard())) {
                return true;
            }
        } else {
            boolean cut = event.isCut();
            if (event.isCopy() || cut) {
                String taken = cut ? painter.cut() : painter.copy();
                if (taken != null) {
                    client().keyboardHandler.setClipboard(taken);
                    return true;
                }
            }
        }
        switch (event.key()) {
            case InputConstants.KEY_BACKSPACE -> {
                if (painter.backspace()) {
                    return true;
                }
            }
            case InputConstants.KEY_DELETE -> {
                if (painter.delete()) {
                    return true;
                }
            }
            case InputConstants.KEY_HOME -> {
                if (painter.caretHome()) {
                    return true;
                }
            }
            case InputConstants.KEY_END -> {
                if (painter.caretEnd()) {
                    return true;
                }
            }
            case InputConstants.KEY_UP -> {
                return painter.arrow(0, -1);
            }
            case InputConstants.KEY_DOWN -> {
                return painter.arrow(0, 1);
            }
            case InputConstants.KEY_LEFT -> {
                return painter.arrow(-1, 0);
            }
            case InputConstants.KEY_RIGHT -> {
                return painter.arrow(1, 0);
            }
            case InputConstants.KEY_TAB -> {
                painter.cycleZone(event.hasShiftDown() ? -1 : 1);
                return true;
            }
            case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
                if (painter.activate()) {
                    return true;
                }
            }
            case InputConstants.KEY_SPACE -> {
                if (!typing() && painter.activate()) {
                    return true;
                }
            }
            default -> {
            }
        }
        return super.keyPressed(event);
    }
    private boolean typing() {
        return painter.pasteTarget();
    }
    @Override
    protected void updateNarrationState(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, getTitle());
        output.add(NarratedElementType.USAGE, Component.literal(painter.narration()));
    }
}

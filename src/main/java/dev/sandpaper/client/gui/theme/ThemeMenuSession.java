package dev.sandpaper.client.gui.theme;

import dev.sandpaper.api.theme.MenuTheme;
import dev.sandpaper.api.theme.ThemeBackdrop;
import dev.sandpaper.api.theme.ThemeCenterpiece;
import dev.sandpaper.api.theme.ThemeChrome;
import dev.sandpaper.api.theme.ThemePalette;
import dev.sandpaper.api.theme.ThemeSurface;
import dev.sandpaper.client.gui.AeroPainter;
import dev.sandpaper.client.gui.AeroPainter.FrameCall;
import dev.sandpaper.client.gui.AeroPainter.FrameLog;
import dev.sandpaper.client.gui.AeroPainter.FrameOp;
import dev.sandpaper.client.gui.AeroSurface;
import dev.sandpaper.client.gui.SettingsContributions;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import net.minecraft.resources.Identifier;

public final class ThemeMenuSession implements ThemeHost, AeroPainter.ThemedFrames, AutoCloseable {

    private static final int FALLBACK_INDEX = 0;
    private static final int NO_SPAN = -1;
    private static final double NANOS_PER_SECOND = 1_000_000_000.0;
    private static final double MAX_FRAME_SECONDS = 0.1;
    private static final double DEFAULT_CROWN_RATIO = 0.58;
    private static final double HERO_SIZE_RATIO = 0.34;
    private static final int MIN_HERO_DIAMETER = 24;
    private static final double HALF = 0.5;
    private static final float MIN_LAYER_ALPHA = 0.01F;
    private static final int NO_BLEND_INPUT = -2;
    private static final double FILTER_BLEND_SECONDS = 1.0;

    private static final class MutableBackdropContext implements ScrollBackdropContext {
        private int screenWidth = 0;
        private int screenHeight = 0;
        private int contentTop = 0;
        private int contentBottom = 0;
        private double displayScrollPx = 0.0;
        private double sectionStartPx = 0.0;
        private double sectionEndPx = 0.0;
        private double sectionLocalProgress = 0.0;
        private float blendAlpha = 0.0F;
        private float scrollOffsetY = 0.0F;
        private double woodScrollOffsetY = 0.0;
        private double elapsedSeconds = 0.0;
        private double dtSeconds = 0.0;

        @Override
        public int screenWidth() {
            return screenWidth;
        }

        @Override
        public int screenHeight() {
            return screenHeight;
        }

        @Override
        public int contentTop() {
            return contentTop;
        }

        @Override
        public int contentBottom() {
            return contentBottom;
        }

        @Override
        public double displayScrollPx() {
            return displayScrollPx;
        }

        @Override
        public double sectionStartPx() {
            return sectionStartPx;
        }

        @Override
        public double sectionEndPx() {
            return sectionEndPx;
        }

        @Override
        public double sectionLocalProgress() {
            return sectionLocalProgress;
        }

        @Override
        public float blendAlpha() {
            return blendAlpha;
        }

        @Override
        public float scrollOffsetY() {
            return scrollOffsetY;
        }

        @Override
        public double woodScrollOffsetY() {
            return woodScrollOffsetY;
        }

        @Override
        public double elapsedSeconds() {
            return elapsedSeconds;
        }

        @Override
        public double dtSeconds() {
            return dtSeconds;
        }

    }

    interface ScrollBackdropContext extends ThemeBackdrop.BackdropContext, SpecialBackdrop.ScrollVerb {
        @Override
        float scrollOffsetY();

        @Override
        double woodScrollOffsetY();
    }

    private static final class MutableCenterpieceContext implements ThemeCenterpiece.CenterpieceContext {
        private float anchorX = 0.0F;
        private float anchorY = 0.0F;
        private float scrollOffsetY = 0.0F;
        private float suggestedDiameter = 0.0F;
        private double spanLocalScrollPx = 0.0;
        private double spanHeightPx = 0.0;
        private double scrollPassProgress = 0.0;
        private float blendAlpha = 0.0F;
        private double mouseX = 0.0;
        private double mouseY = 0.0;
        private boolean pointerInWindow = false;
        private double elapsedSeconds = 0.0;
        private double dtSeconds = 0.0;

        @Override
        public float anchorX() {
            return anchorX;
        }

        @Override
        public float anchorY() {
            return anchorY;
        }

        @Override
        public float scrollOffsetY() {
            return scrollOffsetY;
        }

        @Override
        public float suggestedDiameter() {
            return suggestedDiameter;
        }

        @Override
        public double spanLocalScrollPx() {
            return spanLocalScrollPx;
        }

        @Override
        public double spanHeightPx() {
            return spanHeightPx;
        }

        @Override
        public double scrollPassProgress() {
            return scrollPassProgress;
        }

        @Override
        public float blendAlpha() {
            return blendAlpha;
        }

        @Override
        public double mouseX() {
            return mouseX;
        }

        @Override
        public double mouseY() {
            return mouseY;
        }

        @Override
        public boolean pointerInWindow() {
            return pointerInWindow;
        }

        @Override
        public double elapsedSeconds() {
            return elapsedSeconds;
        }

        @Override
        public double dtSeconds() {
            return dtSeconds;
        }
    }

    private final ThemeRegistry registry;
    private final MenuScrollPhysics scrollPhysics = new MenuScrollPhysics();
    private final ThemeBlender blender = new ThemeBlender();
    private final MenuTheme[] themes;
    private final BlendedPalette[] themePalettes;
    private final BlendedPalette[] rawPalettes;
    private final SpecialBackdrop[] woodBackdrops;
    private final boolean[] tritiumInkOn;
    private final SpecialBackdrop wood;
    private int woodAnchorSpan = 0;
    private float tintedFor = -1.0F;
    private final BlendedPalette activePalette = new BlendedPalette();
    private final MenuAudio audio;
    private final MutableBackdropContext backdrop = new MutableBackdropContext();
    private final MutableCenterpieceContext primaryHero = new MutableCenterpieceContext();
    private final MutableCenterpieceContext secondaryHero = new MutableCenterpieceContext();
    private final int[] pageThemes;
    private int frameWidth = 0;
    private int frameHeight = 0;
    private int contentTop = 0;
    private int contentBottom = 0;
    private boolean closed = false;
    private double elapsedSeconds = 0.0;
    private long lastNanos = 0L;
    private boolean hasFrameSample = false;
    private ThemeSurface boundSurface = null;
    private MenuTheme capturedTheme = null;
    private final MutableCenterpieceContext capturedHero = new MutableCenterpieceContext();
    private int capturedPage = NO_SPAN;
    private int lastBlendPrimary = NO_BLEND_INPUT;
    private int lastBlendSecondary = NO_BLEND_INPUT;
    private float lastBlendWeight = Float.NaN;
    private boolean paletteDirty = true;
    private boolean lastFilterBlend;
    private double filterBlendRemaining;
    private long visualRevision;
    private double lastVisualScroll = Double.NaN;
    private boolean frameAnimating;
    private ThemeSurface unrecordedSurface;

    private static final class RecordingThemeSurface implements ThemeSurface {
        private final ThemeSurface delegate;
        private final FrameLog log;
        RecordingThemeSurface(ThemeSurface delegate, FrameLog log) {
            this.delegate = delegate;
            this.log = log;
        }
        private FrameCall record(FrameOp op) {
            return log.obtain(op, true);
        }
        @Override
        public void fill(int x0, int y0, int x1, int y1, int argb) {
            delegate.fill(x0, y0, x1, y1, argb);
            log.recordFill(true, x0, y0, x1, y1, argb);
        }
        @Override
        public void gradient(int x0, int y0, int x1, int y1, int topArgb, int bottomArgb) {
            delegate.gradient(x0, y0, x1, y1, topArgb, bottomArgb);
            log.recordBand(true, x0, y0, x1, y1, topArgb, bottomArgb);
        }
        @Override
        public void text(String text, int x, int y, int argb, boolean shadow) {
            delegate.text(text, x, y, argb, shadow);
            log.recordText(true, text, x, y, argb, shadow);
        }
        @Override
        public int textWidth(String text) {
            return delegate.textWidth(text);
        }
        @Override
        public int lineHeight() {
            return delegate.lineHeight();
        }
        @Override
        public boolean blitRegion(Identifier texture, int x, int y, int drawW, int drawH, float u, float v,
                int regionW, int regionH, int texW, int texH, int tintArgb) {
            boolean drawn = delegate.blitRegion(texture, x, y, drawW, drawH, u, v,
                    regionW, regionH, texW, texH, tintArgb);
            FrameCall call = record(FrameOp.REGION);
            call.texture = texture;
            call.a = x;
            call.b = y;
            call.c = drawW;
            call.d = drawH;
            call.u = u;
            call.v = v;
            call.e = regionW;
            call.f = regionH;
            call.g = texW;
            call.h = texH;
            call.i = tintArgb;
            return drawn;
        }
        @Override
        public boolean blitRotated(Identifier texture, float centerX, float centerY, int drawW, int drawH,
                float radians, int texW, int texH, int tintArgb) {
            boolean drawn = delegate.blitRotated(texture, centerX, centerY, drawW, drawH,
                    radians, texW, texH, tintArgb);
            FrameCall call = record(FrameOp.ROTATED);
            call.texture = texture;
            call.u = centerX;
            call.v = centerY;
            call.a = drawW;
            call.b = drawH;
            call.radians = radians;
            call.c = texW;
            call.d = texH;
            call.e = tintArgb;
            return drawn;
        }
        @Override
        public boolean blitRotatedBatch(Identifier texture, float[] xs, float[] ys, int count,
                int drawW, int drawH, float radians, int texW, int texH, int tintArgb) {
            boolean drawn = delegate.blitRotatedBatch(texture, xs, ys, count, drawW, drawH,
                    radians, texW, texH, tintArgb);
            FrameCall call = record(FrameOp.ROTATED_BATCH);
            call.texture = texture;
            log.keepCoords(call, xs, ys, count);
            call.i = count;
            call.a = drawW;
            call.b = drawH;
            call.radians = radians;
            call.c = texW;
            call.d = texH;
            call.e = tintArgb;
            return drawn;
        }
        @Override
        public void clip(int x0, int y0, int x1, int y1) {
            delegate.clip(x0, y0, x1, y1);
            log.recordClip(true, x0, y0, x1, y1);
        }
        @Override
        public void unclip() {
            delegate.unclip();
            log.recordUnclip(true);
        }
        @Override
        public int width() {
            return delegate.width();
        }
        @Override
        public int height() {
            return delegate.height();
        }
    }

    private ThemeMenuSession(ThemeRegistry registry, MenuTheme[] resolvedPerPage, MenuAudio audio) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.audio = Objects.requireNonNull(audio, "audio");
        pageThemes = new int[resolvedPerPage.length];
        MenuTheme fallback = registry.resolve(null, null);
        MenuTheme[] unique = new MenuTheme[resolvedPerPage.length + 1];
        Map<MenuTheme, Integer> indexes = new IdentityHashMap<>();
        unique[FALLBACK_INDEX] = fallback;
        indexes.put(fallback, Integer.valueOf(FALLBACK_INDEX));
        int count = 1;
        for (int page = 0; page < resolvedPerPage.length; page++) {
            MenuTheme theme = Objects.requireNonNullElse(resolvedPerPage[page], fallback);
            Integer index = indexes.get(theme);
            if (index == null) {
                unique[count] = theme;
                index = Integer.valueOf(count);
                indexes.put(theme, index);
                count++;
            }
            pageThemes[page] = index.intValue();
        }
        themes = Arrays.copyOf(unique, count);
        themePalettes = new BlendedPalette[count];
        rawPalettes = new BlendedPalette[count];
        woodBackdrops = new SpecialBackdrop[count];
        tritiumInkOn = new boolean[count];
        SpecialBackdrop found = null;
        for (int index = 0; index < count; index++) {
            BlendedPalette palette = new BlendedPalette();
            copyPaletteTo(themes[index].palette(), palette);
            themePalettes[index] = palette;
            rawPalettes[index] = new BlendedPalette();
            rawPalettes[index].copyFrom(palette);
            if (themes[index].backdrop() instanceof ThemeBackdrop.Custom custom
                    && custom.painter() instanceof SpecialBackdrop special) {
                woodBackdrops[index] = special;
                found = found == null ? special : found;
            }
        }
        wood = found;
        activePalette.copyFrom(themePalettes[FALLBACK_INDEX]);
    }

    public static ThemeMenuSession open(List<SettingsContributions.Contributed> pages) {
        ThemeRegistry registry = ThemeRegistry.gather(ThemeWorkbenchSkeleton.defaultTheme());
        boolean opened = false;
        try {
            MenuTheme[] resolved = new MenuTheme[pages.size()];
            for (int index = 0; index < resolved.length; index++) {
                SettingsContributions.Contributed page = pages.get(index);
                resolved[index] = registry.resolve(page.modId(), page.id());
            }
            ThemeMenuSession session = new ThemeMenuSession(registry, resolved, MenuAudio.create());
            opened = true;
            return session;
        } finally {
            if (!opened) {
                registry.close();
            }
        }
    }

    public MenuScrollPhysics scrollPhysics() {
        return scrollPhysics;
    }

    @Override
    public void playHover() {
        audio.playHover(dominantTheme().sounds());
    }

    @Override
    public void playOptionStep(boolean forward) {
        audio.playOptionStep(forward, dominantTheme().sounds());
    }

    @Override
    public void playOptionDefault() {
        audio.playOptionDefault(dominantTheme().sounds());
    }

    @Override
    public void playSliderSettle() {
        audio.playSliderSettle(dominantTheme().sounds());
    }

    @Override
    public void playPageJump(boolean forward) {
        audio.playPageJump(forward, dominantTheme().sounds());
    }

    public void playApply() {
        audio.playApply(dominantTheme().sounds());
    }

    public void playCancel() {
        audio.playCancel(dominantTheme().sounds());
    }

    public int engagedCount() {
        return registry.engagedCount();
    }

    public BlendedPalette activePalette() {
        return activePalette;
    }

    public BlendedPalette pagePalette(int page) {
        return themePalettes[pageThemes[page]];
    }

    public ThemeChrome pageChrome(int page) {
        return themes[pageThemes[page]].chrome();
    }

    public ThemeChrome activeChrome() {
        return dominantTheme().chrome();
    }

    public void syncSpans(int[] sectionY, int[] sectionEnd, int count) {
        filterBlendRemaining = FILTER_BLEND_SECONDS;
        blender.rebuildSpans(sectionY, sectionEnd, pageThemes, count);
        if (capturedTheme != null && blender.spanForPage(capturedPage) == NO_SPAN) {
            capturedPage = blender.visiblePageOfTheme(capturedPage, pageThemes[capturedPage]);
            if (capturedPage == NO_SPAN) {
                releaseCapturedHero(capturedHero.mouseX, capturedHero.mouseY);
            }
        }
        woodAnchorSpan = findWoodAnchorSpan();
    }

    // First span whose wood backdrop carries the sanding sheet.
    private int findWoodAnchorSpan() {
        for (int span = 0; span < blender.spanCount(); span++) {
            SpecialBackdrop candidate = woodBackdropFor(span);
            if (candidate != null && candidate.hasOverlay()) {
                return span;
            }
        }
        return 0;
    }

    public void frameBounds(int width, int height, int top, int bottom) {
        if (frameWidth != width || frameHeight != height || contentTop != top || contentBottom != bottom) {
            visualRevision++;
        }
        frameWidth = width;
        frameHeight = height;
        contentTop = top;
        contentBottom = bottom;
    }

    public double frameSeconds(long nowNanos) {
        double seconds = hasFrameSample ? (nowNanos - lastNanos) / NANOS_PER_SECOND : 0.0;
        lastNanos = nowNanos;
        hasFrameSample = true;
        return seconds;
    }

    public void stepFrame(double dtSeconds, int viewHeight, double focusLeadPx, int mouseX, int mouseY,
            boolean pointerInWindow) {
        if (closed) {
            return;
        }
        double dt = Double.isFinite(dtSeconds) ? Math.clamp(dtSeconds, 0.0, MAX_FRAME_SECONDS) : 0.0;
        elapsedSeconds += dt;
        scrollPhysics.step(dt);
        double shownScroll = scrollPhysics.displayScrollPx();
        if (Double.compare(lastVisualScroll, shownScroll) != 0) {
            lastVisualScroll = shownScroll;
            visualRevision++;
        }
        blender.update(shownScroll, viewHeight, focusLeadPx, dt);
        filterBlendRemaining = Math.max(0.0, filterBlendRemaining - dt);
        boolean tinted = applyChromeTint();
        blendIfNeeded(tinted);
        if (blender.consumeCrossing()) {
            audio.playSectionCrossing(dominantTheme().sounds());
        }
        backdrop.elapsedSeconds = elapsedSeconds;
        backdrop.dtSeconds = dt;
        backdrop.displayScrollPx = scrollPhysics.displayScrollPx();
        int screenHeight = frameHeight > 0 ? frameHeight : viewHeight;
        int first = blender.primarySpanIndex();
        int second = blender.secondarySpanIndex();
        float secondWeight = blender.blendWeightB();
        stepPainters(first, NO_SPAN);
        stepPainters(second, first);
        // Ask after the step, which can start motion.
        frameAnimating = animationRunning(first) || animationRunning(second);
        refreshHero(primaryHero, first, 1.0F - secondWeight, screenHeight);
        refreshHero(secondaryHero, second, secondWeight, screenHeight);
        updatePointer(primaryHero, mouseX, mouseY, pointerInWindow);
        updatePointer(secondaryHero, mouseX, mouseY, pointerInWindow);
        if (capturedTheme != null) {
            int capturedSpan = blender.spanForPage(capturedPage);
            float weight = capturedSpan == first ? 1.0F - secondWeight : capturedSpan == second ? secondWeight : 0.0F;
            refreshHero(capturedHero, capturedSpan, weight, screenHeight);
            updatePointer(capturedHero, mouseX, mouseY, pointerInWindow);
        }
    }

    private void blendIfNeeded(boolean tinted) {
        int first = blender.primarySpanIndex();
        int second = blender.secondarySpanIndex();
        float weight = blender.blendWeightB();
        boolean filtering = filterBlendRemaining > 0.0;
        if (paletteDirty || tinted || filtering || lastFilterBlend || first != lastBlendPrimary
                || second != lastBlendSecondary || Float.compare(weight, lastBlendWeight) != 0) {
            blender.blendPaletteInto(themePalettes, activePalette);
            visualRevision++;
            lastBlendPrimary = first;
            lastBlendSecondary = second;
            lastBlendWeight = weight;
        }
        paletteDirty = false;
        lastFilterBlend = filtering;
    }

    private boolean animationRunning(int span) {
        if (span == NO_SPAN) {
            return false;
        }
        MenuTheme theme = themeForSpan(span);
        if (registry.painterAnimating(theme)) {
            return true;
        }
        return theme.centerpiece() instanceof ThemeCenterpiece.Sprite sprite
                && Float.compare(sprite.idleSpinRadPerSec(), 0.0F) != 0;
    }

    private void stepPainters(int span, int before) {
        if (span != NO_SPAN) {
            registry.stepPainters(themeForSpan(span), before == NO_SPAN ? null : themeForSpan(before));
        }
    }
    public long frameRevision() {
        boolean moving = scrollPhysics.displayScrollPx() != scrollPhysics.targetScrollPx();
        // Negative: the next frame cannot match this one.
        return moving || filterBlendRemaining > 0.0 ? -1L : visualRevision;
    }

    // True while the backdrop or toy must repaint each frame.
    public boolean underlayLive() {
        return frameAnimating;
    }

    public void paintBackdropAndCenterpiece(ThemeSurface surface, int screenWidth, int screenHeight) {
        if (closed) {
            return;
        }
        backdrop.screenWidth = screenWidth;
        backdrop.screenHeight = screenHeight;
        backdrop.contentTop = contentTop;
        backdrop.contentBottom = contentBottom;
        int first = blender.primarySpanIndex();
        int second = blender.secondarySpanIndex();
        float secondWeight = blender.blendWeightB();
        SpecialBackdrop firstWood = woodBackdropFor(first);
        SpecialBackdrop secondWood = woodBackdropFor(second);
        if (firstWood != null && firstWood == secondWood) {
            int shared = registry.backdropUsable(themeForSpan(first)) ? first : second;
            setBackdropBlend(shared, 1.0F);
            ThemeFrameRenderer.drawBackdrop(surface, registry, themeForSpan(shared), backdrop, activePalette);
        } else if (firstWood != null && secondWood != null) {
            paintSeamlessWood(surface, first, second, firstWood, secondWood, secondWeight);
        } else {
            MenuTheme firstTheme = themeForSpan(first);
            MenuTheme secondTheme = themeForSpan(second);
            boolean fadesToSky = (firstTheme.backdrop() instanceof ThemeBackdrop.StaticTexture
                    || firstTheme.backdrop() instanceof ThemeBackdrop.Custom)
                    && secondTheme.backdrop() instanceof ThemeBackdrop.GradientOnly;
            float firstWeight = firstWood != null || fadesToSky ? 1.0F - secondWeight : 1.0F;
            setBackdropBlend(first, firstWeight);
            ThemeFrameRenderer.drawBackdrop(surface, registry, firstTheme, backdrop, activePalette);
            setBackdropBlend(second, secondWeight);
            ThemeFrameRenderer.drawBackdropLayer(surface, registry, secondTheme, backdrop);
        }
        if (applyChromeTint()) {
            blendIfNeeded(true);
        }
        paintHero(surface, first, primaryHero);
        paintHero(surface, second, secondaryHero);
        paintAmbient(surface, first, 1.0F - secondWeight);
        paintAmbient(surface, second, secondWeight);
    }

    public void paintBanner(ThemeSurface surface, int x, int y, int width, int height, String title,
            int mouseX, int mouseY) {
        boolean highlight = mouseX >= x + width - BANNER_PEEK_ZONE && mouseX < x + width
                && mouseY >= y && mouseY < y + height;
        ThemeFrameRenderer.drawBannerBlend(surface, themeForSpan(blender.primarySpanIndex()).banner(),
                themeForSpan(blender.secondarySpanIndex()).banner(), blender.blendWeightB(), activePalette,
                x, y, width, height, title, highlight);
    }

    public boolean handleCenterpieceClick(double mouseX, double mouseY) {
        if (closed) {
            return false;
        }
        if (capturedTheme != null) {
            handleCenterpieceUp(mouseX, mouseY);
        }
        int second = blender.secondarySpanIndex();
        return (blender.blendWeightB() > 0.0F && tryGrab(second, secondaryHero, mouseX, mouseY))
                || tryGrab(blender.primarySpanIndex(), primaryHero, mouseX, mouseY);
    }

    private boolean tryGrab(int span, MutableCenterpieceContext hero, double mouseX, double mouseY) {
        if (span == NO_SPAN || hero.blendAlpha < MIN_LAYER_ALPHA) {
            return false;
        }
        MenuTheme theme = themeForSpan(span);
        if (!registry.pointerDownCenterpiece(theme, mouseX, mouseY, hero)) {
            return false;
        }
        capturedTheme = theme;
        capturedPage = blender.firstPageInSpan(span);
        int screenHeight = frameHeight > 0 ? frameHeight : contentBottom - contentTop;
        refreshHero(capturedHero, span, hero.blendAlpha, screenHeight);
        capturedHero.mouseX = mouseX;
        capturedHero.mouseY = mouseY;
        capturedHero.pointerInWindow = hero.pointerInWindow;
        return true;
    }

    private SpecialBackdrop woodBackdropFor(int span) {
        return span == NO_SPAN ? null : woodBackdrops[blender.spanThemeIndex(span)];
    }

    private void paintSeamlessWood(ThemeSurface surface, int first, int second, SpecialBackdrop firstWood,
            SpecialBackdrop secondWood, float secondWeight) {
        setBackdropBlend(first, 1.0F);
        ThemeFrameRenderer.drawSky(surface, backdrop, activePalette);
        // Clear partial draws before retrying with the surviving backdrop.
        for (int attempt = 0; attempt < 2; attempt++) {
            if (paintWoodLayers(surface, first, second, firstWood, secondWood, secondWeight)) {
                return;
            }
            ThemeFrameRenderer.drawOpaqueSky(surface, backdrop, activePalette);
        }
    }

    private boolean paintWoodLayers(ThemeSurface surface, int first, int second, SpecialBackdrop firstWood,
            SpecialBackdrop secondWood, float secondWeight) {
        MenuTheme firstTheme = themeForSpan(first);
        MenuTheme secondTheme = themeForSpan(second);
        boolean firstOk = registry.backdropUsable(firstTheme);
        boolean secondOk = registry.backdropUsable(secondTheme);
        if (!firstOk && !secondOk) {
            return true;
        }

        float firstWeight = 1.0F - secondWeight;
        SpecialBackdrop base = firstOk ? firstWood : secondWood;
        MenuTheme baseTheme = firstOk ? firstTheme : secondTheme;
        float baseWeight = firstOk && secondOk ? 1.0F : firstOk ? firstWeight : secondWeight;
        try {
            base.paintPlanks(surface, baseWeight, woodScrollOffsetY(firstOk ? first : second,
                    backdrop.screenHeight));
        } catch (Throwable broken) {
            registry.backdropFailed(baseTheme, broken);
            return false;
        }
        if ((firstOk && !paintWoodDesk(surface, first, firstWood, firstWeight))
                || (secondOk && !paintWoodDesk(surface, second, secondWood, secondWeight))) {
            return false;
        }

        float firstDark = firstOk ? firstWood.stepLight(backdrop.dtSeconds) : 0.0F;
        float secondDark = secondOk ? secondWood.stepLight(backdrop.dtSeconds) : 0.0F;
        float dark = firstOk && secondOk ? firstDark + (secondDark - firstDark) * secondWeight
                : firstOk ? firstDark : secondDark;
        try {
            base.paintShade(surface, dark, baseWeight);
        } catch (Throwable broken) {
            registry.backdropFailed(baseTheme, broken);
            return false;
        }
        return true;
    }

    private boolean paintWoodDesk(ThemeSurface surface, int span, SpecialBackdrop wood, float weight) {
        setBackdropBlend(span, weight);
        try {
            wood.paintDesk(surface, backdrop, weight);
            return true;
        } catch (Throwable broken) {
            registry.backdropFailed(themeForSpan(span), broken);
            return false;
        }
    }

    @Override
    public boolean specialLayout() {
        int active = blender.dominantThemeIndex();
        return active == NO_SPAN ? specialLayout(0) : !closed && woodBackdrops[active] != null;
    }

    @Override
    public boolean specialLayout(int page) {
        return !closed && page >= 0 && page < pageThemes.length && woodBackdrops[pageThemes[page]] != null;
    }

    @Override
    public void paintFrame(int x, int y, int width, int height, int corner) {
        if (!closed && boundSurface != null) {
            ThemeFrameRenderer.drawFrame(boundSurface, themeForSpan(blender.primarySpanIndex()).banner(),
                    activePalette, x, y, width, height, corner);
        }
    }

    @Override
    public void paintGlassPanel(int x, int y, int width, int height) {
        if (!closed && boundSurface != null) {
            ThemeFrameRenderer.drawGlassPanel(boundSurface, x, y, width, height, activePalette);
        }
    }

    // Weighted darkness of the painted backdrops.
    private float paintedDarkness() {
        SpecialBackdrop firstWood = paintedWood(blender.primarySpanIndex());
        SpecialBackdrop secondWood = paintedWood(blender.secondarySpanIndex());
        float darkness = wood.darkness();
        if (firstWood != null && secondWood != null && firstWood != secondWood) {
            float firstDark = firstWood.darkness();
            float secondDark = secondWood.darkness();
            darkness = firstDark + (secondDark - firstDark) * blender.blendWeightB();
        } else if (firstWood != null) {
            darkness = firstWood.darkness();
        } else if (secondWood != null) {
            darkness = secondWood.darkness();
        }
        return darkness;
    }

    private SpecialBackdrop paintedWood(int span) {
        SpecialBackdrop found = woodBackdropFor(span);
        return found != null && registry.backdropUsable(themeForSpan(span)) ? found : null;
    }

    private boolean applyChromeTint() {
        if (wood == null) {
            return false;
        }
        float darkness = paintedDarkness();
        boolean changed = darkness != tintedFor;
        for (int index = 0; index < themePalettes.length; index++) {
            boolean ink = woodBackdrops[index] != null && tritiumInkOf(themes[index]);
            if (ink != tritiumInkOn[index]) {
                tritiumInkOn[index] = ink;
                changed = true;
            }
        }
        if (changed) {
            tintedFor = darkness;
            for (int index = 0; index < themePalettes.length; index++) {
                if (woodBackdrops[index] != null) {
                    themePalettes[index].copyFrom(rawPalettes[index]);
                    if (tritiumInkOn[index]) {
                        themePalettes[index].tintTritium(darkness);
                    } else {
                        themePalettes[index].tintChrome(darkness);
                    }
                }
            }
        }
        return changed;
    }

    private static boolean tritiumInkOf(MenuTheme theme) {
        BooleanSupplier supplier = theme.tritiumInk();
        boolean ink = false;
        if (supplier != null) {
            try {
                ink = supplier.getAsBoolean();
            } catch (RuntimeException broken) {
                ink = false;
            }
        }
        return ink;
    }

    @Override
    public boolean hasCenterpieceCapture() {
        return capturedTheme != null;
    }

    @Override
    public boolean handleCenterpieceDrag(double mouseX, double mouseY) {
        if (closed || capturedTheme == null) {
            return false;
        }
        capturedHero.mouseX = mouseX;
        capturedHero.mouseY = mouseY;
        if (frameWidth > 0 && frameHeight > 0
                && capturedTheme.centerpiece() instanceof ThemeCenterpiece.Custom custom
                && custom.painter() instanceof SpecialCenterpiece special) {
            special.sizeTo(frameWidth, frameHeight);
        }
        return registry.pointerDraggedCenterpiece(capturedTheme, mouseX, mouseY, capturedHero);
    }

    @Override
    public boolean handleCenterpieceUp(double mouseX, double mouseY) {
        return !closed && capturedTheme != null && releaseCapturedHero(mouseX, mouseY);
    }

    private boolean releaseCapturedHero(double mouseX, double mouseY) {
        MenuTheme theme = capturedTheme;
        capturedTheme = null;
        capturedPage = NO_SPAN;
        capturedHero.mouseX = mouseX;
        capturedHero.mouseY = mouseY;
        return registry.pointerUpCenterpiece(theme, mouseX, mouseY, capturedHero);
    }

    public void beginFrameLog(FrameLog log) {
        unrecordedSurface = boundSurface;
        if (boundSurface != null) {
            boundSurface = new RecordingThemeSurface(boundSurface, log);
        }
    }

    public void endFrameLog() {
        boundSurface = unrecordedSurface;
        unrecordedSurface = null;
    }

    public void replayFrame(FrameLog log, AeroSurface surface) {
        log.replay(surface, this);
    }

    @Override
    public void replay(FrameCall call) {
        if (boundSurface == null) {
            return;
        }
        AeroPainter.FrameOp op = call.op;
        if (op == AeroPainter.FrameOp.FILL) {
            boundSurface.fill(call.a, call.b, call.c, call.d, call.e);
        } else if (op == AeroPainter.FrameOp.GRADIENT) {
            boundSurface.gradient(call.a, call.b, call.c, call.d, call.e, call.f);
        } else if (op == AeroPainter.FrameOp.TEXT) {
            boundSurface.text(call.text, call.a, call.b, call.c, call.flag);
        } else if (op == AeroPainter.FrameOp.CLIP) {
            boundSurface.clip(call.a, call.b, call.c, call.d);
        } else if (op == AeroPainter.FrameOp.UNCLIP) {
            boundSurface.unclip();
        } else if (op == AeroPainter.FrameOp.REGION) {
            if (call.texture instanceof Identifier texture) {
                boundSurface.blitRegion(texture, call.a, call.b, call.c, call.d, call.u, call.v,
                        call.e, call.f, call.g, call.h, call.i);
            }
        } else if (op == AeroPainter.FrameOp.ROTATED) {
            if (call.texture instanceof Identifier texture) {
                boundSurface.blitRotated(texture, call.u, call.v, call.a, call.b, call.radians,
                        call.c, call.d, call.e);
            }
        } else if (op == AeroPainter.FrameOp.ROTATED_BATCH) {
            if (call.texture instanceof Identifier texture && call.xs != null && call.ys != null) {
                boundSurface.blitRotatedBatch(texture, call.xs, call.ys, call.i, call.a,
                        call.b, call.radians, call.c, call.d, call.e);
            }
        }
    }

    public void bindSurface(ThemeSurface surface) {
        boundSurface = surface;
    }

    @Override
    public void paintBackdropAndCenterpiece(int screenWidth, int screenHeight) {
        if (boundSurface != null) {
            paintBackdropAndCenterpiece(boundSurface, screenWidth, screenHeight);
        }
    }

    @Override
    public void paintBanner(int x, int y, int width, int height, String title, int mouseX, int mouseY) {
        if (boundSurface != null) {
            paintBanner(boundSurface, x, y, width, height, title, mouseX, mouseY);
        }
    }

    @Override
    public void paintInfoPanel(int x, int y, int width, int height) {
        if (boundSurface != null) {
            ThemeFrameRenderer.drawInfoPanel(boundSurface, x, y, width, height, activePalette);
        }
    }

    @Override
    public void paintSectionDivider(String title, int x, int y, int width, BlendedPalette palette) {
        if (boundSurface != null) {
            ThemeFrameRenderer.drawSectionDivider(boundSurface, title, x, y, width, palette);
        }
    }

    @Override
    public void paintActiveControl(int x, int y, int width, int height, boolean hovered, boolean disabled,
            boolean applyAccent) {
        if (boundSurface != null) {
            ThemeFrameRenderer.drawNineSlice(boundSurface, activeChrome(), x, y, width, height,
                    hovered, disabled, applyAccent, activePalette);
        }
    }

    @Override
    public void paintPageControl(int page, int x, int y, int width, int height, boolean hovered,
            boolean disabled, boolean applyAccent) {
        if (boundSurface != null) {
            ThemeFrameRenderer.drawNineSlice(boundSurface, pageChrome(page), x, y, width, height,
                    hovered, disabled, applyAccent, pagePalette(page));
        }
    }

    @Override
    public void fill(int x0, int y0, int x1, int y1, int argb) {
        if (boundSurface != null) {
            boundSurface.fill(x0, y0, x1, y1, argb);
        }
    }

    @Override
    public void text(String text, int x, int y, int argb, boolean shadow) {
        if (boundSurface != null) {
            boundSurface.text(text, x, y, argb, shadow);
        }
    }

    @Override
    public int textWidth(String text) {
        return boundSurface == null ? 0 : boundSurface.textWidth(text);
    }

    @Override
    public int lineHeight() {
        return boundSurface == null ? 9 : boundSurface.lineHeight();
    }

    @Override
    public void clip(int x0, int y0, int x1, int y1) {
        if (boundSurface != null) {
            boundSurface.clip(x0, y0, x1, y1);
        }
    }

    @Override
    public void unclip() {
        if (boundSurface != null) {
            boundSurface.unclip();
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            if (capturedTheme != null) {
                releaseCapturedHero(capturedHero.mouseX, capturedHero.mouseY);
            }
            registry.close();
        }
    }

    static ThemeMenuSession create(ThemeRegistry registry, MenuTheme[] resolvedPerPage, MenuAudio audio) {
        return new ThemeMenuSession(registry, resolvedPerPage, audio);
    }

    static void copyPaletteTo(ThemePalette src, BlendedPalette dst) {
        dst.backdropTop = src.backdropTop();
        dst.backdropMid = src.backdropMid();
        dst.backdropBottom = src.backdropBottom();
        dst.bannerTop = src.bannerTop();
        dst.bannerBottom = src.bannerBottom();
        dst.railBright = src.railBright();
        dst.railShade = src.railShade();
        dst.cornerHighlight = src.cornerHighlight();
        dst.controlRest = src.controlRest();
        dst.controlHover = src.controlHover();
        dst.controlDisabled = src.controlDisabled();
        dst.controlApplyRest = src.controlApplyRest();
        dst.controlApplyHover = src.controlApplyHover();
        dst.controlSheenHover = src.controlSheenHover();
        dst.controlSheenApply = src.controlSheenApply();
        dst.frameTintRest = src.frameTintRest();
        dst.frameTintHover = src.frameTintHover();
        dst.frameTintApply = src.frameTintApply();
        dst.frameTintDisabled = src.frameTintDisabled();
        dst.infoFill = src.infoFill();
        dst.infoBorderOuter = src.infoBorderOuter();
        dst.infoBorderInner = src.infoBorderInner();
        dst.sectionTitle = src.sectionTitle();
        dst.sectionRule = src.sectionRule();
        dst.sectionRuleAccent = src.sectionRuleAccent();
        dst.textPrimary = src.textPrimary();
        dst.textSecondary = src.textSecondary();
        dst.textMuted = src.textMuted();
        dst.textModified = src.textModified();
        dst.textInvalid = src.textInvalid();
        dst.accentPrimary = src.accentPrimary();
        dst.accentBright = src.accentBright();
    }

    private void refreshHero(MutableCenterpieceContext hero, int span, float weight, int height) {
        if (span == NO_SPAN) {
            hero.blendAlpha = 0.0F;
            hero.scrollOffsetY = 0.0F;
            return;
        }
        double start = blender.spanStartPx(span);
        double spanHeight = blender.spanEndPx(span) - start;
        double crownRatio = DEFAULT_CROWN_RATIO;
        double size = Math.max(MIN_HERO_DIAMETER, height * HERO_SIZE_RATIO);
        MenuTheme theme = themeForSpan(span);
        if (theme.centerpiece() instanceof ThemeCenterpiece.Sprite sprite) {
            crownRatio = sprite.crownYRatio();
            size *= sprite.widthScale();
        }
        float offset = spanScrollOffsetY(span, height);
        double y = height * crownRatio + offset;
        hero.anchorX = (float) (frameWidth * HALF);
        hero.anchorY = (float) y;
        hero.scrollOffsetY = offset;
        hero.suggestedDiameter = (float) Math.min(size, Integer.MAX_VALUE);
        hero.spanLocalScrollPx = scrollPhysics.displayScrollPx() - start;
        hero.spanHeightPx = spanHeight;
        hero.scrollPassProgress = spanHeight > 0.0 ? hero.spanLocalScrollPx / spanHeight : 0.0;
        hero.blendAlpha = MenuScrollPhysics.isHeroVisible(y, offset, height) ? weight : 0.0F;
        hero.elapsedSeconds = elapsedSeconds;
        hero.dtSeconds = backdrop.dtSeconds;
    }

    private void paintHero(ThemeSurface surface, int span, MutableCenterpieceContext hero) {
        if (span != NO_SPAN) {
            ThemeFrameRenderer.drawCenterpiece(surface, registry, themeForSpan(span), hero);
        }
    }

    private void paintAmbient(ThemeSurface surface, int span, float weight) {
        if (weight >= MIN_LAYER_ALPHA) {
            setBackdropBlend(span, weight);
            registry.paintAmbient(themeForSpan(span), surface, backdrop);
        }
    }

    private void setBackdropBlend(int span, float weight) {
        double start = span == NO_SPAN ? 0.0 : blender.spanStartPx(span);
        double end = span == NO_SPAN ? 0.0 : blender.spanEndPx(span);
        backdrop.sectionStartPx = start;
        backdrop.sectionEndPx = end;
        backdrop.sectionLocalProgress = end > start
                ? Math.clamp((backdrop.displayScrollPx - start) / (end - start), 0.0, 1.0) : 0.0;
        backdrop.blendAlpha = weight;
        int height = backdrop.screenHeight > 0 ? backdrop.screenHeight : frameHeight;
        float offset = spanScrollOffsetY(span, height);
        backdrop.scrollOffsetY = offset;
        backdrop.woodScrollOffsetY = woodScrollOffsetY(span, height, offset);
    }

    private float spanScrollOffsetY(int span, int height) {
        if (span == NO_SPAN || scrollPhysics.maxScrollPx() <= 0.0) {
            return 0.0F;
        }
        double previousStart = span > 0 ? blender.spanStartPx(span - 1) : Double.NaN;
        return MenuScrollPhysics.heroScrollOffsetY(scrollPhysics.displayScrollPx(),
                blender.spanStartPx(span), blender.spanEndPx(span), previousStart, height);
    }

    // Wood scroll for a span, from the sanding sheet's span.
    private double woodScrollOffsetY(int span, int height) {
        return woodScrollOffsetY(span, height, spanScrollOffsetY(span, height));
    }
    private double woodScrollOffsetY(int span, int height, float offset) {
        if (span == NO_SPAN || scrollPhysics.maxScrollPx() <= 0.0) {
            return 0.0;
        }
        return offset - (double) (span - woodAnchorSpan) * height;
    }

    private MenuTheme themeForSpan(int span) {
        return span == NO_SPAN ? themes[FALLBACK_INDEX] : themes[blender.spanThemeIndex(span)];
    }

    private MenuTheme dominantTheme() {
        int index = blender.dominantThemeIndex();
        return themes[index == NO_SPAN ? FALLBACK_INDEX : index];
    }

    private static void updatePointer(MutableCenterpieceContext hero, int mouseX, int mouseY,
            boolean pointerInWindow) {
        hero.mouseX = mouseX;
        hero.mouseY = mouseY;
        hero.pointerInWindow = pointerInWindow;
    }
}

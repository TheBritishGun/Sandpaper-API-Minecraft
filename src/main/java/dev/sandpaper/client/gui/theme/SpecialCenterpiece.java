package dev.sandpaper.client.gui.theme;

import dev.sandpaper.api.theme.SpecialTheme;
import dev.sandpaper.api.theme.SpecialWood;
import dev.sandpaper.api.theme.ThemeCenterpiece;
import dev.sandpaper.api.theme.ThemeSounds;
import dev.sandpaper.api.theme.ThemeSurface;
import dev.sandpaper.api.theme.TritiumLight;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.resources.Identifier;

public final class SpecialCenterpiece implements ThemeCenterpiece.CenterpiecePainter {

    public static final Identifier BODY_TEXTURE =
            Identifier.fromNamespaceAndPath("sandpaper", "textures/gui/theme/sanding_block_body.png");
    public static final Identifier SHADOW_TEXTURE =
            Identifier.fromNamespaceAndPath("sandpaper", "textures/gui/theme/sanding_block_shadow.png");
    private static final int BODY_TEX_WIDTH = 336;
    private static final int BODY_TEX_HEIGHT = 302;

    private static final double STAMP_RU_PX = 235.0;
    private static final double STAMP_RV_PX = 118.0;
    private static final double STAMP_RU_MIN = 0.025;
    private static final double STAMP_RU_MAX = 0.16;
    private static final double STAMP_RV_MIN = 0.014;
    private static final double STAMP_RV_MAX = 0.09;
    private static final double NANOS_PER_SECOND = 1.0e9;
    private static final double TRAIL_MIN_STEP = 10.0;
    private static final double TRAIL_STEP_LEN = 16.0;
    private static final int TRAIL_MAX_STEPS = 28;
    private static final int DUST_RED = 240;
    private static final int DUST_GREEN = 224;
    private static final int DUST_BLUE = 186;

    private static final class OpenWorkbench {
        final SpecialWorkbench bench;
        final MenuAudio audio;
        final ThemeSounds sounds;
        OpenWorkbench(SpecialWorkbench bench, MenuAudio audio, ThemeSounds sounds) {
            this.bench = bench;
            this.audio = audio;
            this.sounds = sounds;
        }
        SpecialWorkbench bench() { return bench; }
        MenuAudio audio() { return audio; }
        ThemeSounds sounds() { return sounds; }
    }

    private static final CopyOnWriteArrayList<OpenWorkbench> OPEN = new CopyOnWriteArrayList<>();
    private static volatile SpecialCenterpiece active;
    private static volatile Runnable sandingEnded = () -> { };

    private final OpenWorkbench openWorkbench;
    private final SpecialWorkbench bench;
    private final MenuAudio audio;
    private final ThemeSounds sounds;
    private final SawdustPool dust = new SawdustPool();
    private int screenW = 0;
    private int screenH = 0;
    private double grabX = 0.0;
    private double grabY = 0.0;
    private double lastCenterX = 0.0;
    private double lastCenterY = 0.0;
    private long lastDragNanos = 0L;
    private float lastScrollOffsetY = 0.0F;

    public SpecialCenterpiece(SpecialWorkbench bench, MenuAudio audio, ThemeSounds sounds) {
        this.bench = bench;
        this.audio = audio;
        this.sounds = sounds == null ? SpecialTheme.SOUNDS : sounds;
        openWorkbench = new OpenWorkbench(bench, audio, this.sounds);
        OPEN.add(openWorkbench);
    }

    public static SpecialCenterpiece active() {
        return active;
    }

    // Runs after each sanding stroke ends; null clears it.
    public static void onSandingEnded(Runnable listener) {
        sandingEnded = listener == null ? () -> { } : listener;
    }

    // A saved trail landed after the rule ran; ask again.
    static void savedTrailLanded() {
        sandingEnded.run();
    }

    // True when a released stroke left sanding to clear.
    public static boolean hasSanding() {
        if (OPEN.isEmpty()) {
            return !SpecialWorkbench.forLiveConfig().mask().isClear();
        }
        for (OpenWorkbench open : OPEN) {
            if (open.bench().strokeCommitted()) {
                return true;
            }
        }
        return false;
    }

    public static void clearActiveSanding() {
        SpecialCenterpiece painted = active;
        OpenWorkbench current = painted == null ? null : painted.openWorkbench;
        OpenWorkbench cue = null;
        for (OpenWorkbench open : OPEN) {
            if (open != current) {
                open.bench().clearSanding();
                cue = open;
            }
        }
        if (current != null) {
            current.bench().clearSanding();
            cue = current;
        }
        if (cue == null) {
            SpecialWorkbench.forLiveConfig().clearSanding();
        } else {
            cue.audio().playClearSanding(cue.sounds());
        }
    }

    @Override
    public void close() {
        OPEN.remove(openWorkbench);
        if (active == this) {
            active = null;
        }
    }

    public SawdustPool dust() {
        return dust;
    }

    @Override
    public void paint(ThemeSurface surface, ThemeCenterpiece.CenterpieceContext ctx) {
        active = this;
        lastScrollOffsetY = ctx.scrollOffsetY();
        screenW = surface.width();
        screenH = surface.height();
        if (screenW <= 0 || screenH <= 0) {
            return;
        }
        SandingBlock block = bench.block();
        block.step(ctx.dtSeconds());
        float darkness = bench.light().update(SpecialBackdrop.playerLight(), ctx.dtSeconds());
        double k = SpecialWood.menuScale(screenW, screenH);
        double left = SpecialWood.menuLeft(screenW, k);
        double top = SpecialWood.menuTop(screenH, k);
        int tint = bodyTint(ctx.blendAlpha(), darkness);
        int w = (int) Math.round(SandingBlock.BODY_WIDTH * k);
        int h = (int) Math.round(SandingBlock.BODY_HEIGHT * k);
        int x = (int) Math.round(left + (block.x() + block.vibX()) * k);
        int y = (int) Math.round(top + (block.y() + block.vibY()) * k + lastScrollOffsetY);
        int sw = (int) Math.round(w * block.shadowScale());
        int sh = (int) Math.round(h * block.shadowScale());
        surface.blitRegion(SHADOW_TEXTURE, x + (w - sw) / 2, y + (h - sh) / 2, sw, sh, 0.0F, 0.0F,
                BODY_TEX_WIDTH, BODY_TEX_HEIGHT, BODY_TEX_WIDTH, BODY_TEX_HEIGHT, tint);
        int bw = (int) Math.round(w * block.bodyScaleX());
        int bh = (int) Math.round(h * block.bodyScaleY());
        int bx = x + (w - bw) / 2 + (int) Math.round(block.bodyShiftX() * k);
        int by = y + (h - bh) / 2 + (int) Math.round(block.bodyShiftY() * k);
        paintBody(surface, block, bx, by, bw, bh, tint);
        paintDust(surface, ctx, k, darkness);
    }

    // Block and shadow tint: grey by darkness, alpha by blend.
    static int bodyTint(float blendAlpha, float darkness) {
        int channel = (int) Math.round(255.0 * TritiumLight.bodyKeep(darkness));
        return (Math.round(255.0F * Math.clamp(blendAlpha, 0.0F, 1.0F)) << 24) | (channel << 16) | (channel << 8)
                | channel;
    }

    @Override
    public boolean pointerDown(double mouseX, double mouseY, ThemeCenterpiece.CenterpieceContext ctx) {
        if (screenW <= 0 || screenH <= 0) {
            return false;
        }
        noteScroll(ctx);
        double menuX = toMenuX(mouseX);
        double menuY = toMenuY(mouseY);
        SandingBlock block = bench.block();
        if (!block.contains(menuX, menuY)) {
            return false;
        }
        block.pointerDown(mouseX, mouseY);
        grabX = block.x() - menuX;
        grabY = block.y() - menuY;
        lastCenterX = block.x() + SandingBlock.CENTROID_X;
        lastCenterY = block.y() + SandingBlock.CENTROID_Y;
        lastDragNanos = System.nanoTime();
        return true;
    }

    @Override
    public boolean pointerDragged(double mouseX, double mouseY, ThemeCenterpiece.CenterpieceContext ctx) {
        if (screenW <= 0 || screenH <= 0) {
            return false;
        }
        noteScroll(ctx);
        SandingBlock block = bench.block();
        if (!block.pressed()) {
            return false;
        }
        double step = block.pointerDragged(mouseX, mouseY);
        if (block.dragging()) {
            if (block.takeCrossing()) {
                stampCentre(lastCenterX, lastCenterY, SandingBlock.FIRST_STAMP_ALPHA);
            }
            moveBlock(toMenuX(mouseX) + grabX, toMenuY(mouseY) + grabY);
            long now = System.nanoTime();
            double seconds = Math.max(1.0e-3, (now - lastDragNanos) / NANOS_PER_SECOND);
            lastDragNanos = now;
            audio.playSandingStroke(step, step / seconds, sounds);
        }
        return true;
    }

    @Override
    public boolean pointerUp(double mouseX, double mouseY, ThemeCenterpiece.CenterpieceContext ctx) {
        SandingBlock.Release release = bench.block().pointerUp();
        if (release == SandingBlock.Release.TAP) {
            audio.playFoamSquish(sounds);
        } else if (release == SandingBlock.Release.DRAG) {
            bench.noteStrokeReleased();
            bench.persist();
            sandingEnded.run();
        }
        return release != SandingBlock.Release.NONE;
    }

    public void clearSanding() {
        bench.clearSanding();
        audio.playClearSanding(sounds);
    }

    void sizeTo(int width, int height) {
        screenW = width;
        screenH = height;
    }

    void moveBlock(double wantX, double wantY) {
        SandingBlock block = bench.block();
        double prevX = block.x();
        block.moveTo(SpecialWood.clampBlockX(wantX, screenW, screenH, SandingBlock.BODY_WIDTH),
                SpecialWood.clampBlockY(wantY, screenW, screenH, SandingBlock.BODY_HEIGHT,
                        lastScrollOffsetY));
        double cx = block.x() + SandingBlock.CENTROID_X;
        double cy = block.y() + SandingBlock.CENTROID_Y;
        double dx = cx - lastCenterX;
        double dy = cy - lastCenterY;
        double len = Math.hypot(dx, dy);
        if (len >= TRAIL_MIN_STEP) {
            int steps = (int) Math.max(1.0, Math.min(TRAIL_MAX_STEPS, Math.ceil(len / TRAIL_STEP_LEN)));
            for (int index = 1; index <= steps; index++) {
                double fraction = (double) index / steps;
                stampCentre(lastCenterX + dx * fraction, lastCenterY + dy * fraction, SandingMask.GRIT_ALPHA);
            }
            lastCenterX = cx;
            lastCenterY = cy;
            double k = SpecialWood.menuScale(screenW, screenH);
            dust.emit(SpecialWood.menuLeft(screenW, k) + cx * k,
                    SpecialWood.menuTop(screenH, k) + cy * k + lastScrollOffsetY,
                    SawdustPool.emitCount(len), k, false);
            block.noteStep(block.x() - prevX);
        }
    }

    void stampCentre(double centerX, double centerY, double alpha) {
        double k = SpecialWood.menuScale(screenW, screenH);
        double ws = SpecialWood.scale(screenW, screenH);
        double scaleM = k / SpecialWood.sheetSize(ws);
        double ru = Math.clamp(STAMP_RU_PX * scaleM, STAMP_RU_MIN, STAMP_RU_MAX);
        double rv = Math.clamp(STAMP_RV_PX * scaleM, STAMP_RV_MIN, STAMP_RV_MAX);
        double left = SpecialWood.menuLeft(screenW, k);
        double top = SpecialWood.menuTop(screenH, k);
        bench.mask().stamp(SpecialWood.u(left + centerX * k, screenW, ws),
                SpecialWood.v(top + centerY * k, screenH, ws), ru, rv,
                SandingMask.ANGLE_RAD, alpha);
    }

    private void paintBody(ThemeSurface surface, SandingBlock block, int bx, int by, int bw, int bh, int tint) {
        if (block.tiltDeg() == 0.0) {
            surface.blitRegion(BODY_TEXTURE, bx, by, bw, bh, 0.0F, 0.0F, BODY_TEX_WIDTH,
                    BODY_TEX_HEIGHT, BODY_TEX_WIDTH, BODY_TEX_HEIGHT, tint);
        } else {
            surface.blitRotated(BODY_TEXTURE, bx + bw / 2.0F, by + bh / 2.0F, bw, bh,
                    (float) Math.toRadians(block.tiltDeg()), BODY_TEX_WIDTH, BODY_TEX_HEIGHT,
                    tint);
        }
    }

    private void paintDust(ThemeSurface surface, ThemeCenterpiece.CenterpieceContext ctx, double k, float darkness) {
        double keep = TritiumLight.bodyKeep(darkness);
        dust.step(ctx.dtSeconds(), k);
        dust.paint(surface, (int) Math.round(DUST_RED * keep), (int) Math.round(DUST_GREEN * keep),
                (int) Math.round(DUST_BLUE * keep), ctx.blendAlpha());
    }

    private double toMenuX(double screenX) {
        double k = SpecialWood.menuScale(screenW, screenH);
        return (screenX - SpecialWood.menuLeft(screenW, k)) / k;
    }

    private double toMenuY(double screenY) {
        double k = SpecialWood.menuScale(screenW, screenH);
        return (screenY - lastScrollOffsetY - SpecialWood.menuTop(screenH, k)) / k;
    }

    private void noteScroll(ThemeCenterpiece.CenterpieceContext ctx) {
        if (ctx != null) {
            lastScrollOffsetY = ctx.scrollOffsetY();
        }
    }
}

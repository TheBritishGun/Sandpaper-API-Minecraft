package dev.sandpaper.client.gui.theme;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.sandpaper.api.theme.SpecialWood;
import dev.sandpaper.api.theme.ThemeBackdrop;
import dev.sandpaper.api.theme.ThemeSurface;
import dev.sandpaper.api.theme.TritiumLight;
import dev.sandpaper.api.theme.WoodOverlay;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntBinaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.locale.Language;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;

public final class SpecialBackdrop implements ThemeBackdrop.BackdropPainter {

    private static final AtomicLong NEXT_TEXTURE = new AtomicLong();
    private static final long UPLOAD_INTERVAL_NS = 33_333_333L;
    static final Identifier UNSANDED_PLANKS = Identifier.withDefaultNamespace("textures/block/oak_planks.png");
    static final Identifier BIRCH_PLANKS = Identifier.withDefaultNamespace("textures/block/birch_planks.png");

    private static final int PLANK_TEXELS = SandedOverlay.PLANK_TEXELS;
    private static final double TEXEL_SCREEN_PX = SandedOverlay.TEXEL_SCREEN_PX;
    private static final int FALLBACK_UNSANDED = 0xFFB07A3E;
    private static final int FALLBACK_BIRCH = 0xFFE6CE97;
    private static final int FULL_LIGHT = 15;
    private static final int OPAQUE_MASK = 0xFF;

    private static final float MIN_DESK_ALPHA = 0.01F;

    interface ScrollVerb {
        float scrollOffsetY();

        double woodScrollOffsetY();
    }

    private static final class ScaledContext implements ThemeBackdrop.BackdropContext, ScrollVerb {
        private ThemeBackdrop.BackdropContext base;
        private float alpha = 0.0F;

        private void set(ThemeBackdrop.BackdropContext source, float weight) {
            base = source;
            alpha = weight;
        }

        @Override
        public int screenWidth() {
            return base.screenWidth();
        }

        @Override
        public int screenHeight() {
            return base.screenHeight();
        }

        @Override
        public int contentTop() {
            return base.contentTop();
        }

        @Override
        public int contentBottom() {
            return base.contentBottom();
        }

        @Override
        public double displayScrollPx() {
            return base.displayScrollPx();
        }

        @Override
        public double sectionStartPx() {
            return base.sectionStartPx();
        }

        @Override
        public double sectionEndPx() {
            return base.sectionEndPx();
        }

        @Override
        public double sectionLocalProgress() {
            return base.sectionLocalProgress();
        }

        @Override
        public float blendAlpha() {
            return alpha;
        }

        @Override
        public float scrollOffsetY() {
            return base instanceof ScrollVerb scrolled ? scrolled.scrollOffsetY() : 0.0F;
        }

        @Override
        public double woodScrollOffsetY() {
            return base instanceof ScrollVerb scrolled ? scrolled.woodScrollOffsetY() : 0.0;
        }

        @Override
        public double elapsedSeconds() {
            return base.elapsedSeconds();
        }

        @Override
        public double dtSeconds() {
            return base.dtSeconds();
        }
    }

    private static final class DeskSurface implements ThemeSurface {
        private ThemeSurface surface;
        private int clips;

        private void bind(ThemeSurface target) {
            surface = target;
        }

        private void finish() {
            while (clips > 0) {
                unclip();
            }
            surface = null;
        }

        @Override
        public void clip(int x0, int y0, int x1, int y1) {
            surface.clip(x0, y0, x1, y1);
            clips++;
        }

        @Override
        public void unclip() {
            if (clips > 0) {
                clips--;
                surface.unclip();
            }
        }

        @Override
        public void fill(int x0, int y0, int x1, int y1, int argb) {
            surface.fill(x0, y0, x1, y1, argb);
        }

        @Override
        public void gradient(int x0, int y0, int x1, int y1, int topArgb, int bottomArgb) {
            surface.gradient(x0, y0, x1, y1, topArgb, bottomArgb);
        }

        @Override
        public void text(String text, int x, int y, int argb, boolean shadow) {
            surface.text(text, x, y, argb, shadow);
        }

        @Override
        public int textWidth(String text) {
            return surface.textWidth(text);
        }

        @Override
        public int lineHeight() {
            return surface.lineHeight();
        }

        @Override
        public boolean blitRegion(Identifier tex, int x, int y, int drawW, int drawH, float u, float v,
                int regionW, int regionH, int texW, int texH, int tintArgb) {
            return surface.blitRegion(tex, x, y, drawW, drawH, u, v, regionW, regionH, texW, texH, tintArgb);
        }

        @Override
        public boolean blitRotated(Identifier tex, float centerX, float centerY, int drawW, int drawH,
                float radians, int texW, int texH, int tintArgb) {
            return surface.blitRotated(tex, centerX, centerY, drawW, drawH, radians, texW, texH, tintArgb);
        }

        @Override
        public boolean blitRotatedBatch(Identifier tex, float[] xs, float[] ys, int count, int drawW,
                int drawH, float radians, int texW, int texH, int tintArgb) {
            return surface.blitRotatedBatch(tex, xs, ys, count, drawW, drawH, radians, texW, texH,
                    tintArgb);
        }

        @Override
        public int width() {
            return surface.width();
        }

        @Override
        public int height() {
            return surface.height();
        }
    }

    interface SandedUpload {
        void whole(DynamicTexture texture);

        void region(DynamicTexture texture, NativeImage region, int x, int y);

        void sheet(DynamicTexture texture, ByteBuffer sheet, int x, int y, int width, int height);
    }

    private static final SandedUpload REAL_UPLOAD = new SandedUpload() {
        @Override
        public void whole(DynamicTexture texture) {
            texture.upload();
        }

        @Override
        public void region(DynamicTexture texture, NativeImage region, int x, int y) {
            var target = texture.getTexture();
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(target, region, 0, 0, x, y);
        }

        @Override
        public void sheet(DynamicTexture texture, ByteBuffer sheet, int x, int y, int width, int height) {
            var target = texture.getTexture();
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.writeToTexture(target, sheet, 0, 0, x, y, width, height);
        }
    };

    private final WoodOverlay overlay;
    private final ThemeBackdrop.BackdropPainter deskOverlay;
    // One close when two themes share this desk.
    private static final Object DESK_SHARE = new Object();
    private static final Map<ThemeBackdrop.BackdropPainter, SharedDesk> SHARED_DESKS =
            new IdentityHashMap<>();
    private final DeskSurface desk = new DeskSurface();
    private final ScaledContext scaled = new ScaledContext();
    private final TritiumLight light = new TritiumLight();
    private final int[] birch = new int[PLANK_TEXELS * PLANK_TEXELS];
    private final PlankGrid planks = new PlankGrid(SpecialWood.THETA);
    private final Identifier sandedTexture = Identifier.fromNamespaceAndPath(
            "sandpaper", "special_sanded/" + NEXT_TEXTURE.incrementAndGet());
    private DynamicTexture sanded;
    private TextureManager textureOwner;
    private ResourceManager birchResources;
    private Language birchLanguage;
    private boolean birchStale;
    // One worker buffer; returns only after land or drop.
    private ByteBuffer spare;
    private SandedOverlay composer;
    private int composerTexels;
    private boolean refillAll = true;
    private int builtVersion;
    private boolean hasUpload;
    // True once the image holds a sheet, possibly late.
    private boolean shown;
    private long lastUpload;
    private int fillLeft;
    private int fillTop;
    private int fillRight;
    private int fillBottom;
    private int consumedVersion;
    private final int[] dirtyBounds = new int[4];
    private NativeImage scratch;
    private int scratchWidth;
    private int scratchHeight;
    private SandedUpload uploader = REAL_UPLOAD;
    private final SandedHandoff handoff;
    // One desk release per backdrop, whatever shareDesk handed back.
    private boolean deskReleased;

    public SpecialBackdrop(WoodOverlay overlay) {
        this(overlay, null);
    }

    public SpecialBackdrop(WoodOverlay overlay, ThemeBackdrop.BackdropPainter deskOverlay) {
        this.overlay = overlay;
        this.handoff = new SandedHandoff(overlay instanceof SandingMask mask ? mask::epoch : () -> 0);
        this.deskOverlay = shareDesk(deskOverlay);
    }

    private static ThemeBackdrop.BackdropPainter shareDesk(ThemeBackdrop.BackdropPainter painter) {
        if (painter == null) {
            return null;
        }
        synchronized (DESK_SHARE) {
            SharedDesk existing = SHARED_DESKS.get(painter);
            if (existing != null) {
                existing.retain();
                return existing;
            }
            SharedDesk made = new SharedDesk(painter);
            SHARED_DESKS.put(painter, made);
            return made;
        }
    }

    public float darkness() {
        return light.current();
    }

    @Override
    public void paint(ThemeSurface surface, ThemeBackdrop.BackdropContext ctx) {
        int sw = surface.width();
        int sh = surface.height();
        if (sw <= 0 || sh <= 0) {
            return;
        }
        float weight = Math.clamp(ctx.blendAlpha(), 0.0F, 1.0F);
        paintPlanks(surface, weight, woodScrollOf(ctx));
        paintDesk(surface, ctx, weight);
        paintShade(surface, stepLight(ctx.dtSeconds()), weight);
    }

    @Override
    public void step() {
        ThemeBackdrop.BackdropPainter desk = deskOverlay;
        if (desk != null) {
            desk.step();
        }
    }

    void paintPlanks(ThemeSurface surface, float weight) {
        paintPlanks(surface, weight, 0.0);
    }

    void paintPlanks(ThemeSurface surface, float weight, double scrollOffsetY) {
        int sw = surface.width();
        int sh = surface.height();
        if (sw > 0 && sh > 0) {
            int alpha = Math.round(OPAQUE_MASK * Math.clamp(weight, 0.0F, 1.0F));
            double tile = PLANK_TEXELS * TEXEL_SCREEN_PX * SpecialWood.scale(sw, sh);
            paintUnsanded(surface, sw, sh, tile, alpha, scrollOffsetY);
        }
    }

    // True when the sanding sheet has texels to draw.
    boolean hasOverlay() {
        return overlay != null;
    }

    void paintDesk(ThemeSurface surface, ThemeBackdrop.BackdropContext ctx, float weight) {
        int sw = surface.width();
        int sh = surface.height();
        float clamped = Math.clamp(weight, 0.0F, 1.0F);
        if (sw > 0 && sh > 0 && clamped >= MIN_DESK_ALPHA) {
            double ws = SpecialWood.scale(sw, sh);
            paintSanded(surface, sw, sh, ws, Math.round(OPAQUE_MASK * clamped), deskScrollOf(ctx));
            if (deskOverlay != null) {
                scaled.set(ctx, clamped);
                desk.bind(surface);
                try {
                    deskOverlay.paint(desk, scaled);
                } finally {
                    desk.finish();
                }
            }
        }
    }

    void paintShade(ThemeSurface surface, float darkness, float weight) {
        int sw = surface.width();
        int sh = surface.height();
        int alpha = Math.round(OPAQUE_MASK * Math.clamp(weight, 0.0F, 1.0F));
        int shade = Math.round(alpha * darkness * TritiumLight.BODY_DARKEN_MAX);
        if (sw > 0 && sh > 0 && shade > 0) {
            surface.fill(0, 0, sw, sh, shade << 24);
        }
    }

    float stepLight(double dtSeconds) {
        return light.update(playerLight(), dtSeconds);
    }

    float stepLight(int lightLevel, double dtSeconds) {
        return light.update(lightLevel, dtSeconds);
    }

    private static double woodScrollOf(ThemeBackdrop.BackdropContext ctx) {
        return ctx instanceof ScrollVerb scrolled ? scrolled.woodScrollOffsetY() : scrollFallback(ctx);
    }

    private static double deskScrollOf(ThemeBackdrop.BackdropContext ctx) {
        return ctx instanceof ScrollVerb scrolled ? scrolled.scrollOffsetY() : scrollFallback(ctx);
    }

    // Scroll offset for a context without its own scroll verb.
    private static double scrollFallback(ThemeBackdrop.BackdropContext ctx) {
        double display = ctx.displayScrollPx();
        if (ctx.sectionEndPx() > ctx.sectionStartPx() && Double.isFinite(display) && display > 0.0) {
            return MenuScrollPhysics.heroScrollOffsetY(display, ctx.sectionStartPx(),
                    ctx.sectionEndPx(), Double.NaN, ctx.screenHeight());
        }
        return Double.isFinite(display) ? -display : 0.0;
    }

    @Override
    public void close() {
        try {
            releaseSanded();
        } finally {
            releaseScratch();
            releaseDesk();
        }
    }

    // The shared desk closes once, at its last backdrop.
    private void releaseDesk() {
        if (deskOverlay != null && !deskReleased) {
            deskReleased = true;
            deskOverlay.close();
        }
    }

    Identifier sandedTexture() {
        return sandedTexture;
    }

    private void releaseSanded() {
        if (textureOwner == null) {
            return;
        }
        try {
            textureOwner.release(sandedTexture);
        } finally {
            handoff.invalidate();
            ThemeGameSurface.dynamicTextureReleased(sandedTexture);
            textureOwner = null;
            sanded = null;
            hasUpload = false;
            shown = false;
            refillAll = true;
            spare = null;
            releaseScratch();
        }
    }

    static int playerLight() {
        int level = FULL_LIGHT;
        try {
            Minecraft client = Minecraft.getInstance();
            if (client != null && client.level != null && client.player != null) {
                level = client.level.getMaxLocalRawBrightness(client.player.blockPosition());
            }
        } catch (LinkageError | RuntimeException unavailable) {
            level = FULL_LIGHT;
        }
        return level;
    }

    private void paintUnsanded(ThemeSurface surface, int sw, int sh, double tile, int alpha,
            double scrollOffsetY) {
        int tint = (alpha << 24) | 0x00FFFFFF;
        int quads = planks.bake(sw, sh, tile, scrollOffsetY);
        int draw = planks.draw();
        boolean any = surface.blitRotatedBatch(UNSANDED_PLANKS, planks.xs(), planks.ys(), quads,
                draw, draw, (float) SpecialWood.THETA, PLANK_TEXELS, PLANK_TEXELS, tint);
        if (!any) {
            surface.fill(0, 0, sw, sh, (alpha << 24) | (FALLBACK_UNSANDED & 0x00FFFFFF));
        }
    }

    private void paintSanded(ThemeSurface surface, int sw, int sh, double ws, int alpha,
            double scrollOffsetY) {
        if (overlay == null || overlay.isClear()) {
            hasUpload = false;
            handoff.invalidate();
            return;
        }
        if (!rebuild()) {
            return;
        }
        int size = (int) Math.round(SpecialWood.sheetSize(ws));
        int x = (int) Math.round(SpecialWood.originX(sw, ws));
        int y = (int) Math.round(SpecialWood.originY(sh, ws, scrollOffsetY));
        int tint = (alpha << 24) | 0x00FFFFFF;
        int texels = overlay.size();
        surface.blitRegion(sandedTexture, x, y, size, size, 0.0F, 0.0F,
                texels, texels, texels, texels, tint);
    }

    private boolean rebuild() {
        Minecraft client;
        try {
            client = Minecraft.getInstance();
        } catch (LinkageError unavailable) {
            return false;
        }
        if (client == null) {
            return false;
        }
        ResourceManager resources = client.getResourceManager();
        Language language = Language.getInstance();
        if (birchResources != resources || birchLanguage != language) {
            birchResources = resources;
            birchLanguage = language;
            birchStale = true;
            refillAll = true;
            handoff.invalidate();
        }
        int version = overlay.version();
        long now = System.nanoTime();
        if (hasUpload && !birchStale && (version == builtVersion || now - lastUpload < UPLOAD_INTERVAL_NS)) {
            return true;
        }
        if (handoff.busy(now)) {
            return hasUpload;
        }
        if (sanded == null) {
            DynamicTexture texture = new DynamicTexture(sandedTexture::toString, overlay.size(), overlay.size(), false);
            TextureManager owner = client.getTextureManager();
            try {
                owner.register(sandedTexture, texture);
            } catch (RuntimeException | Error failed) {
                texture.close();
                throw failed;
            }
            textureOwner = owner;
            sanded = texture;
            ThemeGameSurface.dynamicTextureRegistered(sandedTexture);
        }
        NativeImage pixels = sanded.getPixels();
        if (pixels == null) {
            return false;
        }
        if ((hasUpload || !shown) && overlay instanceof SandingMask exact && queueCompose(exact, now)) {
            return hasUpload;
        }
        handoff.invalidate();
        if (birchStale) {
            loadBirch(resources, language, birch);
            birchStale = false;
        }
        fill(pixels, overlay);
        upload(uploader, sanded, pixels);
        builtVersion = version;
        lastUpload = now;
        hasUpload = true;
        shown = true;
        return true;
    }

    private void fill(NativeImage pixels, WoodOverlay mask) {
        fill(ints(pixels), pixels.getWidth(), mask);
    }

    // Sets the fill rect; false when nothing to write.
    private boolean plan(WoodOverlay mask) {
        SandingMask exact = mask instanceof SandingMask sandedMask ? sandedMask : null;
        int texels = mask.size();
        int x0 = 0;
        int y0 = 0;
        int x1 = texels;
        int y1 = texels;
        if (!refillAll && exact != null) {
            if (!exact.dirtySince(consumedVersion, dirtyBounds)) {
                fillLeft = texels;
                fillTop = texels;
                fillRight = 0;
                fillBottom = 0;
                return false;
            }
            x0 = dirtyBounds[0];
            y0 = dirtyBounds[1];
            x1 = dirtyBounds[2];
            y1 = dirtyBounds[3];
        }
        if (x1 <= x0 || y1 <= y0) {
            fillLeft = x1;
            fillTop = y1;
            fillRight = x1;
            fillBottom = y1;
            return false;
        }
        fillLeft = x0;
        fillTop = y0;
        fillRight = x1;
        fillBottom = y1;
        return true;
    }

    void fill(IntBuffer image, int stride, WoodOverlay mask) {
        if (!plan(mask)) {
            return;
        }
        composer(mask.size()).writeRows(image, stride, mask, fillLeft, fillTop, fillRight, fillBottom);
        if (mask instanceof SandingMask exact) {
            consumedVersion = exact.version();
        }
        refillAll = false;
    }

    // Queues a worker compose; false means compose inline.
    private boolean queueCompose(SandingMask mask, long now) {
        SandedHandoff.Lane lane = SandedHandoff.sharedLane();
        if (lane == null || !plan(mask)) {
            return false;
        }
        int x0 = fillLeft;
        int y0 = fillTop;
        int x1 = fillRight;
        int y1 = fillBottom;
        int snapshotVersion = mask.version();
        byte[] cover = mask.snapshotRect(x0, y0, x1, y1);
        int[] colors = birch.clone();
        int texels = mask.size();
        boolean stale = birchStale;
        ResourceManager resources = birchResources;
        Language language = birchLanguage;
        ByteBuffer[] buffer = {spare};
        spare = null;
        // Table, birch decode and buffer build on the worker.
        return handoff.submit(lane, now, () -> {
            if (stale) {
                loadBirch(resources, language, colors);
            }
            int bytes = texels * texels * 4;
            if (buffer[0] == null || buffer[0].capacity() < bytes) {
                buffer[0] = ByteBuffer.allocateDirect(bytes);
            }
            new SandedOverlay(colors, texels).nativeSheet(cover, x0, y0, x1, y1, buffer[0]);
            return buffer[0];
        }, landed -> {
            if (stale) {
                System.arraycopy(colors, 0, birch, 0, birch.length);
                birchStale = false;
            }
            land(landed, x0, y0, x1, y1, snapshotVersion);
        }, () -> {
            // A closed backdrop keeps no buffer or sheet.
            if (textureOwner != null && buffer[0] != null) {
                spare = buffer[0];
            }
        });
    }

    private static void loadBirch(ResourceManager resources, Language language, int[] target) {
        BirchPalette.load(resources, language, target, () -> readBirch(resources));
    }

    // Client thread only; the sheet is still current.
    private void land(ByteBuffer sheet, int x0, int y0, int x1, int y1, int snapshotVersion) {
        if (sanded == null || sanded.getPixels() == null) {
            return;
        }
        uploader.sheet(sanded, sheet, x0, y0, x1 - x0, y1 - y0);
        fillLeft = x0;
        fillTop = y0;
        fillRight = x1;
        fillBottom = y1;
        consumedVersion = snapshotVersion;
        refillAll = false;
        builtVersion = snapshotVersion;
        lastUpload = System.nanoTime();
        hasUpload = true;
        shown = true;
    }

    private static IntBuffer ints(NativeImage image) {
        return image.getPixelBytes().order(ByteOrder.nativeOrder()).asIntBuffer();
    }

    // Inline path only: the image holds the filled rect.
    void upload(SandedUpload sink, DynamicTexture texture, NativeImage pixels) {
        int width = pixels.getWidth();
        int height = pixels.getHeight();
        if (fillRight <= fillLeft || fillBottom <= fillTop) {
            return;
        }
        boolean whole = fillLeft <= 0 && fillTop <= 0 && fillRight >= width && fillBottom >= height;
        if (whole || overlay == null || overlay.size() != width || overlay.size() != height) {
            sink.whole(texture);
            return;
        }
        int w = fillRight - fillLeft;
        int h = fillBottom - fillTop;
        NativeImage region = region(w, h);
        pixels.copyRect(region, fillLeft, fillTop, 0, 0, w, h, false, false);
        sink.region(texture, region, fillLeft, fillTop);
    }

    // Scratch image of exactly the dirty size.
    private NativeImage region(int w, int h) {
        if (scratch == null || scratchWidth != w || scratchHeight != h) {
            releaseScratch();
            scratch = new NativeImage(w, h, false);
            scratchWidth = w;
            scratchHeight = h;
        }
        return scratch;
    }

    private void releaseScratch() {
        if (scratch != null) {
            scratch.close();
            scratch = null;
        }
        scratchWidth = 0;
        scratchHeight = 0;
    }

    private SandedOverlay composer(int texels) {
        if (composer == null || composerTexels != texels) {
            composer = new SandedOverlay(birch, texels);
            composerTexels = texels;
        }
        return composer;
    }

    static int plankTexel(double coordinate) {
        return SandedOverlay.plankTexel(coordinate);
    }

    private static int[] readBirch(ResourceManager resources) {
        int[] palette = new int[PLANK_TEXELS * PLANK_TEXELS];
        java.util.Arrays.fill(palette, FALLBACK_BIRCH);
        try {
            var found = resources.getResource(BIRCH_PLANKS);
            if (found.isPresent()) {
                try (InputStream in = found.get().open(); NativeImage image = NativeImage.read(in)) {
                    sampleBirch(image, palette);
                }
            }
        } catch (IOException | RuntimeException unreadable) {
            java.util.Arrays.fill(palette, FALLBACK_BIRCH);
        }
        return palette;
    }

    private static void sampleBirch(NativeImage image, int[] texels) {
        sampleBirch(image.getWidth(), image.getHeight(), image::getPixel, texels);
    }

    static void sampleBirch(int width, int height, IntBinaryOperator pixel, int[] texels) {
        int frameHeight = height > width && height % width == 0 ? width : height;
        for (int y = 0; y < PLANK_TEXELS; y++) {
            int sourceY = sampleTexel(y, frameHeight);
            for (int x = 0; x < PLANK_TEXELS; x++) {
                int sourceX = sampleTexel(x, width);
                texels[y * PLANK_TEXELS + x] = pixel.applyAsInt(sourceX, sourceY);
            }
        }
    }

    static int sampleTexel(int tileIndex, int sourceSize) {
        return (int) ((2L * tileIndex + 1) * sourceSize / (2L * PLANK_TEXELS));
    }

    private static final class SharedDesk implements ThemeBackdrop.BackdropPainter {
        private final ThemeBackdrop.BackdropPainter delegate;
        private int users;
        private boolean closed;
        // One step per frame, however many backdrops share this desk.
        private boolean stepped;

        private SharedDesk(ThemeBackdrop.BackdropPainter delegate) {
            this.delegate = delegate;
            this.users = 1;
        }

        private void retain() {
            users++;
        }

        @Override
        public void step() {
            if (stepped) {
                return;
            }
            stepped = true;
            delegate.step();
        }

        @Override
        public void paint(ThemeSurface surface, ThemeBackdrop.BackdropContext ctx) {
            stepped = false;
            delegate.paint(surface, ctx);
        }

        @Override
        public void close() {
            boolean last;
            synchronized (DESK_SHARE) {
                if (closed) {
                    return;
                }
                users--;
                last = users <= 0;
                if (last) {
                    closed = true;
                    if (SHARED_DESKS.get(delegate) == this) {
                        SHARED_DESKS.remove(delegate);
                    }
                }
            }
            if (last) {
                delegate.close();
            }
        }
    }
}

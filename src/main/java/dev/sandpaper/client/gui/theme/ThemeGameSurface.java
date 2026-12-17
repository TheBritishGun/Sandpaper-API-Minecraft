package dev.sandpaper.client.gui.theme;

import dev.sandpaper.api.theme.ThemeSurface;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.locale.Language;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;

public final class ThemeGameSurface implements ThemeSurface {

    private static final int NO_FONT_LINE_HEIGHT = 9;

    private static final Set<Identifier> DYNAMIC_TEXTURES = new HashSet<>();
    private static int dynamicTextureRevision;
    private final Map<Identifier, Boolean> availableTextures = new HashMap<>();
    private int seenDynamicTextureRevision;
    private Language language;
    private GuiGraphicsExtractor gfx = null;
    private Font font = null;
    private ResourceManager resources = null;
    private int clipDepth = 0;

    public void retarget(GuiGraphicsExtractor gfx, Font font) {
        this.gfx = gfx;
        this.font = font;
        clipDepth = 0;
        Minecraft client = Minecraft.getInstance();
        retargetResources(client == null ? null : client.getResourceManager(), Language.getInstance());
    }

    void retargetResources(ResourceManager currentResources, Language currentLanguage) {
        if (resources != currentResources || language != currentLanguage) {
            availableTextures.clear();
            resources = currentResources;
            language = currentLanguage;
        }
    }

    static void dynamicTextureRegistered(Identifier texture) {
        if (DYNAMIC_TEXTURES.add(texture)) {
            dynamicTextureRevision++;
        }
    }

    static void dynamicTextureReleased(Identifier texture) {
        if (DYNAMIC_TEXTURES.remove(texture)) {
            dynamicTextureRevision++;
        }
    }

    @Override
    public void fill(int x0, int y0, int x1, int y1, int argb) {
        if (gfx != null && x1 > x0 && y1 > y0) {
            gfx.fill(x0, y0, x1, y1, argb);
        }
    }

    @Override
    public void gradient(int x0, int y0, int x1, int y1, int topArgb, int bottomArgb) {
        if (gfx != null && x1 > x0 && y1 > y0) {
            gfx.fillGradient(x0, y0, x1, y1, topArgb, bottomArgb);
        }
    }

    @Override
    public void text(String text, int x, int y, int argb, boolean shadow) {
        if (gfx != null && font != null && text != null && !text.isEmpty()) {
            gfx.text(font, text, x, y, argb, shadow);
        }
    }

    @Override
    public int textWidth(String text) {
        return font == null || text == null || text.isEmpty() ? 0 : font.width(text);
    }

    @Override
    public int lineHeight() {
        return font == null ? NO_FONT_LINE_HEIGHT : font.lineHeight;
    }

    @Override
    public boolean blitRegion(Identifier tex, int x, int y, int drawW, int drawH, float u, float v,
            int regionW, int regionH, int texW, int texH, int tintArgb) {
        if (gfx == null || tex == null || drawW <= 0 || drawH <= 0 || regionW <= 0 || regionH <= 0
                || texW <= 0 || texH <= 0 || !Float.isFinite(u) || !Float.isFinite(v)) {
            return false;
        }
        boolean drawn = false;
        try {
            if (textureAvailable(tex)) {
                gfx.blit(RenderPipelines.GUI_TEXTURED, tex, x, y, u, v, drawW, drawH,
                        regionW, regionH, texW, texH, tintArgb);
                drawn = true;
            }
        } catch (RuntimeException refused) {
            drawn = false;
        }
        return drawn;
    }

    @Override
    public boolean blitRotated(Identifier tex, float centerX, float centerY, int drawW, int drawH,
            float radians, int texW, int texH, int tintArgb) {
        if (gfx == null || tex == null || drawW <= 0 || drawH <= 0 || texW <= 0 || texH <= 0
                || !Float.isFinite(centerX) || !Float.isFinite(centerY) || !Float.isFinite(radians)) {
            return false;
        }
        boolean drawn = false;
        try {
            if (textureAvailable(tex)) {
                var pose = gfx.pose();
                pose.pushMatrix();
                try {
                    pose.translate(centerX, centerY);
                    pose.rotate(radians);
                    gfx.blit(RenderPipelines.GUI_TEXTURED, tex, -drawW / 2, -drawH / 2, 0.0F, 0.0F,
                            drawW, drawH, texW, texH, texW, texH, tintArgb);
                } finally {
                    pose.popMatrix();
                }
                drawn = true;
            }
        } catch (RuntimeException refused) {
            drawn = false;
        }
        return drawn;
    }

    @Override
    public boolean blitRotatedBatch(Identifier tex, float[] xs, float[] ys, int count, int drawW,
            int drawH, float radians, int texW, int texH, int tintArgb) {
        if (gfx == null || tex == null || xs == null || ys == null || count <= 0
                || xs.length < count || ys.length < count || drawW <= 0 || drawH <= 0
                || texW <= 0 || texH <= 0 || !Float.isFinite(radians)) {
            return false;
        }
        if (!textureAvailable(tex)) {
            return false;
        }
        boolean any = false;
        for (int index = 0; index < count; index++) {
            boolean quad = false;
            float centerX = xs[index];
            float centerY = ys[index];
            if (Float.isFinite(centerX) && Float.isFinite(centerY)) {
                try {
                    var pose = gfx.pose();
                    pose.pushMatrix();
                    try {
                        pose.translate(centerX, centerY);
                        pose.rotate(radians);
                        gfx.blit(RenderPipelines.GUI_TEXTURED, tex, -drawW / 2, -drawH / 2, 0.0F,
                                0.0F, drawW, drawH, texW, texH, texW, texH, tintArgb);
                    } finally {
                        pose.popMatrix();
                    }
                    quad = true;
                } catch (RuntimeException refused) {
                    quad = false;
                }
            }
            any |= quad;
        }
        return any;
    }

    @Override
    public void clip(int x0, int y0, int x1, int y1) {
        if (gfx != null) {
            gfx.enableScissor(x0, y0, Math.max(x0, x1), Math.max(y0, y1));
            clipDepth++;
        }
    }

    @Override
    public void unclip() {
        if (gfx != null && clipDepth > 0) {
            gfx.disableScissor();
            clipDepth--;
        }
    }

    @Override
    public int width() {
        return gfx == null ? 0 : gfx.guiWidth();
    }

    @Override
    public int height() {
        return gfx == null ? 0 : gfx.guiHeight();
    }

    boolean textureAvailable(Identifier texture) {
        if (seenDynamicTextureRevision != dynamicTextureRevision) {
            availableTextures.clear();
            seenDynamicTextureRevision = dynamicTextureRevision;
        }
        Boolean cached = availableTextures.get(texture);
        if (cached == null) {
            cached = DYNAMIC_TEXTURES.contains(texture)
                    || (resources != null && resources.getResource(texture).isPresent());
            availableTextures.put(texture, cached);
        }
        return cached.booleanValue();
    }
}

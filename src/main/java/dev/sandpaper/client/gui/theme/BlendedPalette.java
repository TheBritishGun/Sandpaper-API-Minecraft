package dev.sandpaper.client.gui.theme;

import dev.sandpaper.api.theme.TritiumLight;

public final class BlendedPalette {

    private static final int ALPHA_SHIFT = 24;
    private static final int RED_SHIFT = 16;
    private static final int GREEN_SHIFT = 8;
    private static final int CHANNEL_MASK = 0xFF;
    private static final float TEXT_FADE_MAX = 0.14F;
    private static final float MUTED_FADE_MAX = 0.15F;
    private static final int TRITIUM_GREEN = 0x007CFFA8;
    private static final int TRITIUM_GLOW = 0x00F1FFE9;

    public int backdropTop = 0;
    public int backdropMid = 0;
    public int backdropBottom = 0;
    public int bannerTop = 0;
    public int bannerBottom = 0;
    public int railBright = 0;
    public int railShade = 0;
    public int cornerHighlight = 0;
    public int controlRest = 0;
    public int controlHover = 0;
    public int controlDisabled = 0;
    public int controlApplyRest = 0;
    public int controlApplyHover = 0;
    public int controlSheenHover = 0;
    public int controlSheenApply = 0;
    public int frameTintRest = 0;
    public int frameTintHover = 0;
    public int frameTintApply = 0;
    public int frameTintDisabled = 0;
    public int infoFill = 0;
    public int infoBorderOuter = 0;
    public int infoBorderInner = 0;
    public int sectionTitle = 0;
    public int sectionRule = 0;
    public int sectionRuleAccent = 0;
    public int textPrimary = 0;
    public int textSecondary = 0;
    public int textMuted = 0;
    public int textModified = 0;
    public int textInvalid = 0;
    public int accentPrimary = 0;
    public int accentBright = 0;

    // Populates a palette with SpecialTheme.PALETTE defaults without Minecraft types.
    public static BlendedPalette specialDefaults() {
        BlendedPalette palette = new BlendedPalette();
        palette.backdropTop = 0xFF39271C;
        palette.backdropMid = 0xFF271B15;
        palette.backdropBottom = 0xFF15100D;
        palette.bannerTop = 0xFF59402B;
        palette.bannerBottom = 0xFF2E2017;
        palette.railBright = 0xFFC99648;
        palette.railShade = 0xFF71502D;
        palette.cornerHighlight = 0xFFF0CE84;
        palette.controlRest = 0xE0251A12;
        palette.controlHover = 0xEC493221;
        palette.controlDisabled = 0xCC211912;
        palette.controlApplyRest = 0xE65B3D21;
        palette.controlApplyHover = 0xF0714B26;
        palette.controlSheenHover = 0x62FFE6A8;
        palette.controlSheenApply = 0xAAFFD783;
        palette.frameTintRest = 0xFFC99648;
        palette.frameTintHover = 0xFFF0CE84;
        palette.frameTintApply = 0xFFFFDB8F;
        palette.frameTintDisabled = 0xB08A765D;
        palette.infoFill = 0xEB20170F;
        palette.infoBorderOuter = 0xFFC99648;
        palette.infoBorderInner = 0x68F0CE84;
        palette.sectionTitle = 0xFFF0CE84;
        palette.sectionRule = 0xA8C99648;
        palette.sectionRuleAccent = 0xFFF0CE84;
        palette.textPrimary = 0xFFF5EDE0;
        palette.textSecondary = 0xFFE0CEB7;
        palette.textMuted = 0xFFB2A28E;
        palette.textModified = 0xFFFFD783;
        palette.textInvalid = 0xFFFFA283;
        palette.accentPrimary = 0xFFC99648;
        palette.accentBright = 0xFFF0CE84;
        return palette;
    }

    public void copyFrom(BlendedPalette src) {
        backdropTop = src.backdropTop;
        backdropMid = src.backdropMid;
        backdropBottom = src.backdropBottom;
        bannerTop = src.bannerTop;
        bannerBottom = src.bannerBottom;
        railBright = src.railBright;
        railShade = src.railShade;
        cornerHighlight = src.cornerHighlight;
        controlRest = src.controlRest;
        controlHover = src.controlHover;
        controlDisabled = src.controlDisabled;
        controlApplyRest = src.controlApplyRest;
        controlApplyHover = src.controlApplyHover;
        controlSheenHover = src.controlSheenHover;
        controlSheenApply = src.controlSheenApply;
        frameTintRest = src.frameTintRest;
        frameTintHover = src.frameTintHover;
        frameTintApply = src.frameTintApply;
        frameTintDisabled = src.frameTintDisabled;
        infoFill = src.infoFill;
        infoBorderOuter = src.infoBorderOuter;
        infoBorderInner = src.infoBorderInner;
        sectionTitle = src.sectionTitle;
        sectionRule = src.sectionRule;
        sectionRuleAccent = src.sectionRuleAccent;
        textPrimary = src.textPrimary;
        textSecondary = src.textSecondary;
        textMuted = src.textMuted;
        textModified = src.textModified;
        textInvalid = src.textInvalid;
        accentPrimary = src.accentPrimary;
        accentBright = src.accentBright;
    }

    public void tintChrome(float darkness) {
        railBright = TritiumLight.chrome(railBright, darkness);
        railShade = TritiumLight.chrome(railShade, darkness);
        cornerHighlight = TritiumLight.chrome(cornerHighlight, darkness);
        frameTintRest = TritiumLight.chrome(frameTintRest, darkness);
        frameTintHover = TritiumLight.chrome(frameTintHover, darkness);
        frameTintApply = TritiumLight.chrome(frameTintApply, darkness);
        frameTintDisabled = TritiumLight.chrome(frameTintDisabled, darkness);
        sectionTitle = TritiumLight.chrome(sectionTitle, darkness);
        sectionRule = TritiumLight.chrome(sectionRule, darkness);
        sectionRuleAccent = TritiumLight.chrome(sectionRuleAccent, darkness);
        accentPrimary = TritiumLight.chrome(accentPrimary, darkness);
        accentBright = TritiumLight.chrome(accentBright, darkness);
        float d = Math.clamp(darkness, 0.0F, 1.0F);
        if (d > 0.0F) {
            float textKeep = 1.0F - TEXT_FADE_MAX * d;
            textPrimary = scaleRgb(textPrimary, textKeep);
            textSecondary = scaleRgb(textSecondary, textKeep);
            textModified = scaleRgb(textModified, textKeep);
            textMuted = scaleRgb(textMuted, 1.0F - MUTED_FADE_MAX * d);
        }
    }

    public void tintTritium(float darkness) {
        float d = Math.clamp(darkness, 0.0F, 1.0F);
        if (!(d > 0.0F)) {
            return;
        }
        railBright = TritiumLight.chrome(railBright, d);
        railShade = TritiumLight.chrome(railShade, d);
        cornerHighlight = TritiumLight.chrome(cornerHighlight, d);
        frameTintRest = TritiumLight.chrome(frameTintRest, d);
        frameTintHover = TritiumLight.chrome(frameTintHover, d);
        frameTintApply = TritiumLight.chrome(frameTintApply, d);
        frameTintDisabled = TritiumLight.chrome(frameTintDisabled, d);
        sectionRule = TritiumLight.chrome(sectionRule, d);
        sectionRuleAccent = TritiumLight.chrome(sectionRuleAccent, d);
        sectionTitle = towardInk(sectionTitle, TRITIUM_GREEN, d);
        textPrimary = towardInk(textPrimary, TRITIUM_GLOW, d);
        textSecondary = towardInk(textSecondary, TRITIUM_GREEN, d);
        textModified = towardInk(textModified, TRITIUM_GREEN, d);
        accentPrimary = towardInk(accentPrimary, TRITIUM_GREEN, d);
        accentBright = towardInk(accentBright, TRITIUM_GLOW, d);
        textMuted = scaleRgb(textMuted, 1.0F - MUTED_FADE_MAX * d);
    }

    private static int towardInk(int argb, int inkRgb, float weight) {
        return mix(argb, (argb & (CHANNEL_MASK << ALPHA_SHIFT)) | inkRgb, weight);
    }

    private static int scaleRgb(int argb, float keep) {
        int r = Math.clamp(Math.round(((argb >> RED_SHIFT) & CHANNEL_MASK) * keep), 0, CHANNEL_MASK);
        int g = Math.clamp(Math.round(((argb >> GREEN_SHIFT) & CHANNEL_MASK) * keep), 0, CHANNEL_MASK);
        int b = Math.clamp(Math.round((argb & CHANNEL_MASK) * keep), 0, CHANNEL_MASK);
        return (argb & (CHANNEL_MASK << ALPHA_SHIFT)) | (r << RED_SHIFT) | (g << GREEN_SHIFT) | b;
    }

    public void mixFrom(BlendedPalette a, BlendedPalette b, float weightB) {
        if (Float.isNaN(weightB) || weightB <= 0.0F) {
            copyFrom(a);
        } else if (weightB >= 1.0F) {
            copyFrom(b);
        } else {
            backdropTop = mix(a.backdropTop, b.backdropTop, weightB);
            backdropMid = mix(a.backdropMid, b.backdropMid, weightB);
            backdropBottom = mix(a.backdropBottom, b.backdropBottom, weightB);
            bannerTop = mix(a.bannerTop, b.bannerTop, weightB);
            bannerBottom = mix(a.bannerBottom, b.bannerBottom, weightB);
            railBright = mix(a.railBright, b.railBright, weightB);
            railShade = mix(a.railShade, b.railShade, weightB);
            cornerHighlight = mix(a.cornerHighlight, b.cornerHighlight, weightB);
            controlRest = mix(a.controlRest, b.controlRest, weightB);
            controlHover = mix(a.controlHover, b.controlHover, weightB);
            controlDisabled = mix(a.controlDisabled, b.controlDisabled, weightB);
            controlApplyRest = mix(a.controlApplyRest, b.controlApplyRest, weightB);
            controlApplyHover = mix(a.controlApplyHover, b.controlApplyHover, weightB);
            controlSheenHover = mix(a.controlSheenHover, b.controlSheenHover, weightB);
            controlSheenApply = mix(a.controlSheenApply, b.controlSheenApply, weightB);
            frameTintRest = mix(a.frameTintRest, b.frameTintRest, weightB);
            frameTintHover = mix(a.frameTintHover, b.frameTintHover, weightB);
            frameTintApply = mix(a.frameTintApply, b.frameTintApply, weightB);
            frameTintDisabled = mix(a.frameTintDisabled, b.frameTintDisabled, weightB);
            infoFill = mix(a.infoFill, b.infoFill, weightB);
            infoBorderOuter = mix(a.infoBorderOuter, b.infoBorderOuter, weightB);
            infoBorderInner = mix(a.infoBorderInner, b.infoBorderInner, weightB);
            sectionTitle = mix(a.sectionTitle, b.sectionTitle, weightB);
            sectionRule = mix(a.sectionRule, b.sectionRule, weightB);
            sectionRuleAccent = mix(a.sectionRuleAccent, b.sectionRuleAccent, weightB);
            textPrimary = mix(a.textPrimary, b.textPrimary, weightB);
            textSecondary = mix(a.textSecondary, b.textSecondary, weightB);
            textMuted = mix(a.textMuted, b.textMuted, weightB);
            textModified = mix(a.textModified, b.textModified, weightB);
            textInvalid = mix(a.textInvalid, b.textInvalid, weightB);
            accentPrimary = mix(a.accentPrimary, b.accentPrimary, weightB);
            accentBright = mix(a.accentBright, b.accentBright, weightB);
        }
    }

    private static int mix(int from, int to, float weight) {
        int alpha = mixChannel(from, to, ALPHA_SHIFT, weight);
        int red = mixChannel(from, to, RED_SHIFT, weight);
        int green = mixChannel(from, to, GREEN_SHIFT, weight);
        int blue = mixChannel(from, to, 0, weight);
        return (alpha << ALPHA_SHIFT) | (red << RED_SHIFT) | (green << GREEN_SHIFT) | blue;
    }

    private static int mixChannel(int from, int to, int shift, float weight) {
        int start = (from >>> shift) & CHANNEL_MASK;
        int end = (to >>> shift) & CHANNEL_MASK;
        return Math.round(start + (end - start) * weight);
    }
}

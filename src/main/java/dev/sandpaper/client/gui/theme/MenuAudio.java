package dev.sandpaper.client.gui.theme;

import dev.sandpaper.api.theme.ThemeSounds;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import org.jspecify.annotations.Nullable;

public final class MenuAudio {

    private static final long HOVER_COOLDOWN_NANOS = 65_000_000L;
    private static final float HOVER_PITCH = 1.65F;
    private static final float HOVER_VOLUME = 0.08F;
    private static final float STEP_FORWARD_PITCH = 1.12F;
    private static final float STEP_BACK_PITCH = 0.94F;
    private static final float STEP_VOLUME = 0.30F;
    private static final float DEFAULT_PITCH = 1.34F;
    private static final float DEFAULT_VOLUME = 0.28F;
    private static final float SLIDER_SETTLE_PITCH = 1.04F;
    private static final float SLIDER_SETTLE_VOLUME = 0.26F;
    private static final float PAGE_FORWARD_PITCH = 1.10F;
    private static final float PAGE_BACK_PITCH = 0.88F;
    private static final float PAGE_VOLUME = 0.32F;
    private static final long CROSSING_COOLDOWN_NANOS = 250_000_000L;
    private static final float CROSSING_PITCH = 1.06F;
    private static final float CROSSING_VOLUME = 0.10F;
    private static final float APPLY_PITCH = 1.15F;
    private static final float APPLY_VOLUME = 0.38F;
    private static final float CANCEL_PITCH = 0.92F;
    private static final float CANCEL_VOLUME = 0.30F;
    private static final float SQUISH_PITCH = 0.82F;
    private static final float SQUISH_VOLUME = 0.34F;
    private static final float STROKE_PITCH_BASE = 0.92F;
    private static final float STROKE_PITCH_SPAN = 0.30F;
    private static final float STROKE_VOLUME_BASE = 0.10F;
    private static final float STROKE_VOLUME_SPAN = 0.12F;
    private static final double STROKE_FULL_SPEED_PX_PER_SEC = 1600.0;
    private static final double STROKE_MIN_DISTANCE_PX = 18.0;
    private static final long STROKE_COOLDOWN_NANOS = 90_000_000L;
    private static final float CLEAR_PITCH = 1.18F;
    private static final float CLEAR_VOLUME = 0.30F;

    enum Cue {
        HOVER,
        OPTION_STEP,
        OPTION_DEFAULT,
        SLIDER_SETTLE,
        PAGE_JUMP,
        SECTION_CROSSING,
        APPLY,
        CANCEL,
        FOAM_SQUISH,
        SANDING_STROKE,
        CLEAR_SANDING
    }

    @FunctionalInterface
    interface SoundSink {
        void play(Cue cue, @Nullable Identifier override, float pitch, float volume);
    }

    private final LongSupplier clockNanos;
    private final SoundSink sink;
    private boolean hasHovered = false;
    private long lastHoverNanos = 0L;
    private boolean hasCrossed = false;
    private long lastCrossingNanos = 0L;
    private boolean hasStroked = false;
    private long lastStrokeNanos = 0L;
    private double strokeDistancePx = 0.0;

    MenuAudio(LongSupplier clockNanos, SoundSink sink) {
        this.clockNanos = clockNanos;
        this.sink = sink;
    }

    public static MenuAudio create() {
        return new MenuAudio(System::nanoTime, MenuAudio::playOnClient);
    }

    public void playHover(@Nullable ThemeSounds sounds) {
        long now = clockNanos.getAsLong();
        if (!hasHovered || now - lastHoverNanos >= HOVER_COOLDOWN_NANOS) {
            hasHovered = true;
            lastHoverNanos = now;
            sink.play(Cue.HOVER, sounds == null ? null : sounds.hover(), HOVER_PITCH, HOVER_VOLUME);
        }
    }

    public void playOptionStep(boolean forward, @Nullable ThemeSounds sounds) {
        Identifier override = sounds == null ? null : (forward ? sounds.stepForward() : sounds.stepBack());
        sink.play(Cue.OPTION_STEP, override, forward ? STEP_FORWARD_PITCH : STEP_BACK_PITCH, STEP_VOLUME);
    }

    public void playOptionDefault(@Nullable ThemeSounds sounds) {
        sink.play(Cue.OPTION_DEFAULT, sounds == null ? null : sounds.resetDefault(), DEFAULT_PITCH, DEFAULT_VOLUME);
    }

    public void playSliderSettle(@Nullable ThemeSounds sounds) {
        sink.play(Cue.SLIDER_SETTLE, sounds == null ? null : sounds.sliderSettle(),
                SLIDER_SETTLE_PITCH, SLIDER_SETTLE_VOLUME);
    }

    public void playPageJump(boolean forward, @Nullable ThemeSounds sounds) {
        sink.play(Cue.PAGE_JUMP, sounds == null ? null : sounds.sectionChange(),
                forward ? PAGE_FORWARD_PITCH : PAGE_BACK_PITCH, PAGE_VOLUME);
    }

    public void playSectionCrossing(@Nullable ThemeSounds sounds) {
        long now = clockNanos.getAsLong();
        if (!hasCrossed || now - lastCrossingNanos >= CROSSING_COOLDOWN_NANOS) {
            hasCrossed = true;
            lastCrossingNanos = now;
            sink.play(Cue.SECTION_CROSSING, sounds == null ? null : sounds.sectionChange(),
                    CROSSING_PITCH, CROSSING_VOLUME);
        }
    }

    public void playApply(@Nullable ThemeSounds sounds) {
        sink.play(Cue.APPLY, sounds == null ? null : sounds.apply(), APPLY_PITCH, APPLY_VOLUME);
    }

    public void playCancel(@Nullable ThemeSounds sounds) {
        sink.play(Cue.CANCEL, sounds == null ? null : sounds.cancel(), CANCEL_PITCH, CANCEL_VOLUME);
    }

    public void playFoamSquish(@Nullable ThemeSounds sounds) {
        sink.play(Cue.FOAM_SQUISH, sounds == null ? null : sounds.foamSquish(), SQUISH_PITCH, SQUISH_VOLUME);
    }

    public void playSandingStroke(double distancePx, double speedPxPerSec, @Nullable ThemeSounds sounds) {
        if (!(distancePx > 0.0)) {
            return;
        }
        strokeDistancePx += distancePx;
        long now = clockNanos.getAsLong();
        boolean cooled = !hasStroked || now - lastStrokeNanos >= STROKE_COOLDOWN_NANOS;
        if (strokeDistancePx < STROKE_MIN_DISTANCE_PX || !cooled) {
            return;
        }
        hasStroked = true;
        lastStrokeNanos = now;
        strokeDistancePx = 0.0;
        float speed = (float) Math.clamp(speedPxPerSec / STROKE_FULL_SPEED_PX_PER_SEC, 0.0, 1.0);
        sink.play(Cue.SANDING_STROKE, sounds == null ? null : sounds.sandingStroke(),
                STROKE_PITCH_BASE + STROKE_PITCH_SPAN * speed,
                STROKE_VOLUME_BASE + STROKE_VOLUME_SPAN * speed);
    }

    public void playClearSanding(@Nullable ThemeSounds sounds) {
        sink.play(Cue.CLEAR_SANDING, sounds == null ? null : sounds.clearSanding(), CLEAR_PITCH, CLEAR_VOLUME);
    }

    private static void playOnClient(Cue cue, @Nullable Identifier override, float pitch, float volume) {
        Minecraft client = findClient();
        if (client == null) {
            return;
        }
        try {
            SoundManager manager = client.getSoundManager();
            if (manager != null) {
                Foley foley = foleyFor(id -> manager.getSoundEvent(id) != null, cue, override);
                manager.play(SimpleSoundInstance.forUI(foley.event(), pitch * foley.pitch(), volume * foley.volume()));
            }
        } catch (LinkageError | RuntimeException unavailable) {
            // Audio is optional when the client sound manager is absent.
        }
    }

    record Foley(SoundEvent event, float pitch, float volume) {
    }

    static Foley foleyFor(Predicate<Identifier> defined, Cue cue, @Nullable Identifier override) {
        if (override == null) {
            return new Foley(vanillaDefault(cue), 1.0F, 1.0F);
        }
        if (defined.test(override)) {
            SoundEvent registered = BuiltInRegistries.SOUND_EVENT.getValue(override);
            return new Foley(registered != null ? registered : SoundEvent.createVariableRangeEvent(override),
                    1.0F, 1.0F);
        }
        return specialFoley(cue);
    }

    static Foley specialFoley(Cue cue) {
        return switch (cue) {
            case HOVER -> new Foley(SoundEvents.UI_LOOM_SELECT_PATTERN, 1.9F, 0.35F);
            case OPTION_STEP -> new Foley(SoundEvents.WOOL_HIT, 1.6F, 0.55F);
            case OPTION_DEFAULT -> new Foley(SoundEvents.BRUSH_SAND_COMPLETED, 1.7F, 0.45F);
            case SLIDER_SETTLE -> new Foley(SoundEvents.BRUSH_SAND, 1.4F, 0.55F);
            case SECTION_CROSSING -> new Foley(SoundEvents.NOTE_BLOCK_CHIME.value(), 0.7F, 0.35F);
            case PAGE_JUMP -> new Foley(SoundEvents.UI_LOOM_SELECT_PATTERN, 0.85F, 0.75F);
            case APPLY -> new Foley(SoundEvents.NOTE_BLOCK_CHIME.value(), 1.25F, 0.8F);
            case CANCEL -> new Foley(SoundEvents.UI_TOAST_OUT, 0.8F, 0.7F);
            case FOAM_SQUISH, SANDING_STROKE, CLEAR_SANDING -> new Foley(vanillaDefault(cue), 1.0F, 1.0F);
        };
    }

    static SoundEvent vanillaDefault(Cue cue) {
        return switch (cue) {
            case HOVER, OPTION_STEP, OPTION_DEFAULT, SLIDER_SETTLE, SECTION_CROSSING ->
                SoundEvents.UI_BUTTON_CLICK.value();
            case PAGE_JUMP -> SoundEvents.UI_LOOM_SELECT_PATTERN;
            case APPLY -> SoundEvents.UI_TOAST_IN;
            case CANCEL -> SoundEvents.UI_TOAST_OUT;
            case FOAM_SQUISH -> SoundEvents.WOOL_HIT;
            case SANDING_STROKE -> SoundEvents.BRUSH_SAND;
            case CLEAR_SANDING -> SoundEvents.BRUSH_SAND_COMPLETED;
        };
    }

    private static Minecraft findClient() {
        Minecraft client;
        try {
            client = Minecraft.getInstance();
        } catch (LinkageError unavailable) {
            client = null;
        }
        return client;
    }
}

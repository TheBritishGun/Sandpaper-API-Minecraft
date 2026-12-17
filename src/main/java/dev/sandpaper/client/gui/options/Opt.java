package dev.sandpaper.client.gui.options;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.logging.Logger;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
public abstract class Opt {
    private static final Logger LOGGER = Logger.getLogger(Opt.class.getName());
    public enum Kind { TOGGLE, SLIDER, NUMBER, ENUM, STRING, COLOUR, BUTTON, PLAIN }
    public interface Ranged {
        double min();
        double max();
        double interval();
        double number();
        void setNumber(double value);
    }
    public interface Editable {
        boolean accepts(String text);
        void setFromString(String text);
    }
    private static final char GROUPING_GAP = (char) 0x00a0;
    private static final char NARROW_GROUPING_GAP = (char) 0x202f;
    private final Component name;
    private final Component description;
    private boolean available = true;
    protected Opt(Component name, Component description) {
        this.name = Objects.requireNonNull(name, "name");
        this.description = description == null ? Component.empty() : description;
    }
    // Counts value changes of every option.
    private static volatile int revision;
    public static int revision() {
        return revision;
    }
    // Marks a change that no value change reports.
    public static void touch() {
        revision++;
    }
    public final Component name() {
        return name;
    }
    public final Component description() {
        return description;
    }
    public final boolean available() {
        return available;
    }
    public final void setAvailable(boolean value) {
        if (available != value) {
            this.available = value;
        }
    }
    public abstract Kind kind();
    public abstract String format();
    public boolean changed() {
        return false;
    }
    public boolean edited() {
        return false;
    }
    public void reset() {
    }
    public void apply() {
    }
    private static String named(Component name) {
        if (name == null) {
            return "an unnamed settings row";
        }
        try {
            return "the settings row \"" + name.getString() + "\"";
        } catch (Throwable unreadable) {
            return "a settings row whose name could not be read";
        }
    }
    private static <T extends Number> T checkedBoundDefault(Component name, T defaultValue,
            Number low, Number high, String bounds) {
        if (low.doubleValue() > high.doubleValue()) {
            throw new IllegalArgumentException(named(name) + " has a low bound "
                    + low + " above high bound " + high + "; values clamp to "
                    + low + ".");
        }
        if (defaultValue.doubleValue() < low.doubleValue()
                || defaultValue.doubleValue() > high.doubleValue()) {
            throw new IllegalArgumentException(named(name) + " has a default "
                    + defaultValue + " outside its " + bounds + " " + low
                    + " to " + high + ".");
        }
        return defaultValue;
    }
    private static <T> Consumer<T> checkedSink(Component name, Consumer<T> sink) {
        return Objects.requireNonNull(sink, () -> named(name)
                + " has no sink.");
    }
    private static <T> Component checkedNameAndSink(Component name, Consumer<T> sink) {
        Objects.requireNonNull(name, "name");
        checkedSink(name, sink);
        return name;
    }
    private static String withoutGroupingGaps(String written) {
        int first = -1;
        for (int i = 0; i < written.length(); i++) {
            char c = written.charAt(i);
            if (c == GROUPING_GAP || c == NARROW_GROUPING_GAP) {
                first = i;
                break;
            }
        }
        if (first < 0) {
            return written;
        }
        StringBuilder kept = new StringBuilder(written.length() - 1);
        kept.append(written, 0, first);
        for (int i = first + 1; i < written.length(); i++) {
            char c = written.charAt(i);
            if (c != GROUPING_GAP && c != NARROW_GROUPING_GAP) {
                kept.append(c);
            }
        }
        return kept.toString();
    }
    public abstract static class Value<T> extends Opt {
        private final T defaultValue;
        private final Consumer<T> sink;
        private final List<Consumer<T>> listeners = new ArrayList<>();
        private T pending;
        private T initial;
        private int stagings;
        private int completions;
        protected Value(Component name, Component description,
                T defaultValue, T current, Consumer<T> sink) {
            super(name, description);
            this.defaultValue = defaultValue;
            this.sink = checkedSink(name, sink);
            this.pending = current;
            this.initial = current;
        }
        public final T pending() {
            return pending;
        }
        public final T defaultValue() {
            return defaultValue;
        }
        protected final T initial() {
            return initial;
        }
        protected final String labelledOverride(Function<T, String> text) {
            return labelledOverride(text, pending());
        }
        protected final String labelledOverride(Function<T, String> text, T value) {
            if (text != null) {
                String written = text.apply(value);
                if (written != null && !written.isBlank()) {
                    return written;
                }
            }
            return null;
        }
        public void set(T value) {
            if (value == null) {
                throw new NullPointerException(named(name()) + " cannot be set to null.");
            }
            if (Objects.equals(pending, value)) {
                return;
            }
            pending = value;
            revision++;
            int staging = ++stagings;
            Throwable first = null;
            for (int at = 0, told = listeners.size(); at < told; at++) {
                try {
                    listeners.get(at).accept(value);
                } catch (VirtualMachineError fatal) {
                    throw fatal;
                } catch (Throwable fault) {
                    if (first == null) {
                        first = fault;
                    } else if (fault != first) {
                        first.addSuppressed(fault);
                    }
                }
                if (stagings != staging) {
                    break;
                }
            }
            if (first instanceof RuntimeException unchecked) {
                throw unchecked;
            }
            if (first instanceof Error error) {
                throw error;
            }
            if (first != null) {
                throw new IllegalStateException(first);
            }
        }
        public final void onChange(Consumer<T> listener) {
            listeners.add(Objects.requireNonNull(listener, () -> named(name())
                    + " has no listener."));
        }
        @Override
        public boolean changed() {
            return !Objects.equals(pending, defaultValue);
        }
        @Override
        public boolean edited() {
            return !Objects.equals(pending, initial);
        }
        @Override
        public final void reset() {
            if (Objects.equals(pending, defaultValue)) {
                return;
            }
            set(defaultValue);
        }
        @Override
        public void apply() {
            int before = completions;
            T applied = pending;
            if (!shouldApply(applied) || completions != before) {
                return;
            }
            sink.accept(applied);
            if (completions == before) {
                initial = applied;
            }
            completions++;
        }
        protected boolean shouldApply(T value) {
            return true;
        }
    }
    public static final class Bool extends Value<Boolean> {
        private static Object shownIn = new Object();
        private static String on;
        private static String off;
        public Bool(Component name, Component description,
                boolean defaultValue, boolean current, Consumer<Boolean> sink) {
            super(name, description, defaultValue, current, sink);
        }
        @Override
        public Kind kind() {
            return Kind.TOGGLE;
        }
        @Override
        public String format() {
            Language language = Language.getInstance();
            if (language != shownIn) {
                String onWord = CommonComponents.OPTION_ON.getString();
                String offWord = CommonComponents.OPTION_OFF.getString();
                on = onWord;
                off = offWord;
                shownIn = language;
            }
            return Boolean.TRUE.equals(pending()) ? on : off;
        }
    }
    public static final class Ints extends Value<Integer> implements Ranged {
        private final int low;
        private final int high;
        private final int step;
        private final boolean typed;
        private final Function<Integer, String> text;
        private Integer shownFor;
        private Locale shownIn;
        private String shown;
        public Ints(Component name, Component description, int defaultValue, int current,
                Consumer<Integer> sink, int low, int high, int step) {
            this(name, description, defaultValue, current, sink, low, high, step,
                    false, null);
        }
        private Ints(Component name, Component description, int defaultValue, int current,
                Consumer<Integer> sink, int low, int high, int step, boolean typed,
                Function<Integer, String> text) {
            super(checkedNameAndSink(name, sink), description,
                    checkedBoundDefault(name, defaultValue, low, high, "bounds"),
                    Math.clamp(current, low, high), sink);
            this.low = low;
            this.high = high;
            this.step = checkedStep(name, step);
            this.typed = typed;
            this.text = text;
        }
        private static int checkedStep(Component name, int step) {
            if (step <= 0) {
                throw new IllegalArgumentException(named(name) + " has a step "
                        + step + " not above zero.");
            }
            return step;
        }
        public static Ints typed(Component name, Component description, int defaultValue,
                int current, Consumer<Integer> sink, int low, int high) {
            return new Ints(name, description, defaultValue, current, sink, low, high,
                    1, true, null);
        }
        public static Ints labelled(Component name, Component description,
                int defaultValue, int current, Consumer<Integer> sink,
                int low, int high, int step, Function<Integer, String> text) {
            return new Ints(name, description, defaultValue, current, sink, low, high,
                    step, false, text);
        }
        @Override
        public Kind kind() {
            return typed ? Kind.NUMBER : Kind.SLIDER;
        }
        @Override
        public String format() {
            String written = labelledOverride(text);
            if (written != null) {
                return written;
            }
            if (typed) {
                return Integer.toString(pending());
            }
            Integer value = pending();
            Locale locale = Locale.getDefault(Locale.Category.FORMAT);
            if (shown == null || value != shownFor || locale != shownIn) {
                shown = withoutGroupingGaps(String.format("%,d", pending()));
                shownFor = value;
                shownIn = locale;
            }
            return shown;
        }
        @Override
        public double min() {
            return low;
        }
        @Override
        public double max() {
            return high;
        }
        @Override
        public double interval() {
            return typed ? 0 : step;
        }
        @Override
        public double number() {
            return pending();
        }
        @Override
        public void set(Integer value) {
            if (value != null) {
                super.set(Math.clamp(value, low, high));
            }
        }
        @Override
        public void setNumber(double value) {
            if (Double.isNaN(value)) {
                return;
            }
            int clamped = (int) Math.max(low, Math.min(high, Math.round(value)));
            Integer current = pending();
            if (current != null && current == clamped) {
                return;
            }
            set(clamped);
        }
    }
    public static final class Floats extends Value<Float> implements Ranged {
        private static final Float DISPLAY_ZERO = Float.valueOf(0.0f);
        private final float low;
        private final float high;
        private final float step;
        private final Function<Float, String> text;
        private Float shownFor;
        private Locale shownIn;
        private String shown;
        public Floats(Component name, Component description, float defaultValue,
                float current, Consumer<Float> sink, float low, float high, float step) {
            this(name, description, defaultValue, current, sink, low, high, step, null);
        }
        private Floats(Component name, Component description, float defaultValue,
                float current, Consumer<Float> sink, float low, float high, float step,
                Function<Float, String> text) {
            super(checkedNameAndSink(name, sink), description,
                    checkedDefault(name, zeroWithoutSign(defaultValue), low, high),
                    checkedCurrent(current, defaultValue, low, high), sink);
            this.low = low;
            this.high = high;
            this.step = checkedStep(name, step);
            this.text = text;
        }
        private static float checkedDefault(Component name, float defaultValue, float low,
                float high) {
            if (!Float.isFinite(low) || !Float.isFinite(high)) {
                throw new IllegalArgumentException(named(name) + " has non-finite bounds "
                        + low + " and " + high + ".");
            }
            if (!Float.isFinite(defaultValue)) {
                throw new IllegalArgumentException(named(name) + " has a non-finite default "
                        + defaultValue + " outside " + low
                        + " and " + high + ".");
            }
            return checkedBoundDefault(name, defaultValue, low, high, "finite bounds");
        }
        private static float checkedStep(Component name, float step) {
            if (!Float.isFinite(step) || step <= 0.0f) {
                throw new IllegalArgumentException(named(name) + " has a step "
                        + step + " not a finite number above zero.");
            }
            return step;
        }
        private static float checkedCurrent(float current, float defaultValue, float low,
                float high) {
            if (Float.isNaN(current)) {
                return zeroWithoutSign(defaultValue);
            }
            // Keep the stored sign for listener notification on edit.
            float bounded = clamp(current, low, high);
            return current == 0.0f && bounded == 0.0f ? current : zeroWithoutSign(bounded);
        }
        private static float clamp(double value, float low, float high) {
            return value < low ? low : (value > high ? high : (float) value);
        }
        private static float zeroWithoutSign(float value) {
            return value == 0.0f ? 0.0f : value;
        }
        public static Floats labelled(Component name, Component description,
                float defaultValue, float current, Consumer<Float> sink,
                float low, float high, float step, Function<Float, String> text) {
            return new Floats(name, description, defaultValue, current, sink, low, high,
                    step, text);
        }
        @Override
        public Kind kind() {
            return Kind.SLIDER;
        }
        @Override
        public String format() {
            Float held = pending();
            Float value = held != null && held.floatValue() == 0.0f ? DISPLAY_ZERO : held;
            String written = labelledOverride(text, value);
            if (written != null) {
                return written;
            }
            Locale locale = Locale.getDefault(Locale.Category.FORMAT);
            if (shown == null || value != shownFor || locale != shownIn) {
                shown = withoutGroupingGaps(String.format("%,.1f", value));
                shownFor = value;
                shownIn = locale;
            }
            return shown;
        }
        @Override
        public double min() {
            return low;
        }
        @Override
        public double max() {
            return high;
        }
        @Override
        public double interval() {
            return step;
        }
        @Override
        public double number() {
            return pending();
        }
        @Override
        public boolean changed() {
            Float held = pending();
            if (held != null && held == 0.0f && defaultValue() == 0.0f) {
                return false;
            }
            return super.changed();
        }
        @Override
        public boolean edited() {
            Float held = pending();
            Float was = initial();
            if (held != null && was != null && held == 0.0f && was == 0.0f) {
                return false;
            }
            return super.edited();
        }
        @Override
        public void set(Float value) {
            if (value == null || !Float.isFinite(value)) {
                return;
            }
            float bounded = clamp(value, low, high);
            float normalized = value == 0.0f && bounded == 0.0f ? value : zeroWithoutSign(bounded);
            super.set(normalized);
        }
        @Override
        public void setNumber(double value) {
            if (Double.isNaN(value)) {
                return;
            }
            float staged = zeroWithoutSign(clamp(value, low, high));
            float compared = value == 0.0 && staged == 0.0f ? (float) value : staged;
            Float current = pending();
            if (current != null && Float.floatToRawIntBits(current) == Float.floatToRawIntBits(compared)) {
                return;
            }
            set(staged);
        }
    }
    public static final class Cycle<T> extends Value<T> {
        private static final Component MISSING_LABEL = Component.empty();
        private final List<T> values;
        private final Function<T, Component> label;
        private final LongSupplier labelRevision;
        private int position;
        private T shownFor;
        private Language shownIn;
        private long shownAtRevision;
        private String shown;
        private boolean toldMissingLabel;
        public Cycle(Component name, Component description, List<T> choices,
                T defaultValue, T current, Consumer<T> sink,
                Function<T, Component> label) {
            this(name, description, choices, defaultValue, current, sink, label, null);
        }
        private Cycle(Component name, Component description, List<T> choices,
                T defaultValue, T current, Consumer<T> sink,
                Function<T, Component> label, LongSupplier labelRevision) {
            super(name, description, defaultValue, current, sink);
            List<T> all = fixed(choices);
            if (current == null || !all.contains(current)) {
                throw new IllegalArgumentException("the stored choice of " + named(name)
                        + " is not on its list.");
            }
            if (defaultValue == null || !all.contains(defaultValue)) {
                throw new IllegalArgumentException("the shipped choice of " + named(name)
                        + " is not on its list.");
            }
            if (repeats(all)) {
                throw new IllegalArgumentException(named(name) + " has duplicate choices.");
            }
            this.values = all;
            if (label == null) {
                throw new NullPointerException(named(name) + " has no label function.");
            }
            for (int index = 0; index < values.size(); index++) {
                if (label.apply(values.get(index)) == null) {
                    throw new IllegalArgumentException("choice " + index + " of "
                            + named(name) + " has no label.");
                }
            }
            this.label = label;
            this.labelRevision = labelRevision;
        }
        public static Cycle<Integer> overIndices(Component name, Component description,
                int count, int defaultValue, int current, Consumer<Integer> sink,
                Function<Integer, Component> label) {
            return new Cycle<>(name, description, new Indices(count), defaultValue,
                    current, sink, label);
        }
        public static Cycle<Integer> overIndices(Component name, Component description,
                int count, int defaultValue, int current, Consumer<Integer> sink,
                Function<Integer, Component> label, LongSupplier labelRevision) {
            return new Cycle<>(name, description, new Indices(count), defaultValue,
                    current, sink, label, labelRevision);
        }
        public long labelRevision() {
            return labelRevision == null ? 0 : labelRevision.getAsLong();
        }
        private static <T> List<T> fixed(List<T> choices) {
            return choices instanceof Indices ? choices : List.copyOf(choices);
        }
        private static boolean repeats(List<?> all) {
            return !(all instanceof Indices)
                    && new HashSet<>(all).size() != all.size();
        }
        private static final class Indices extends AbstractList<Integer>
                implements RandomAccess {
            private final int count;
            Indices(int count) {
                this.count = count;
            }
            @Override
            public Integer get(int index) {
                return Objects.checkIndex(index, count);
            }
            @Override
            public int size() {
                return count;
            }
            @Override
            public boolean contains(Object value) {
                return indexOf(value) >= 0;
            }
            @Override
            public int indexOf(Object value) {
                return value instanceof Integer index && index >= 0 && index < count
                        ? index
                        : -1;
            }
        }
        @Override
        public Kind kind() {
            return Kind.ENUM;
        }
        @Override
        public String format() {
            T value = pending();
            Language language = Language.getInstance();
            long revision = labelRevision();
            if (shown == null || value != shownFor || language != shownIn
                    || revision != shownAtRevision) {
                shown = label().getString();
                shownFor = value;
                shownIn = language;
                shownAtRevision = revision;
            }
            return shown;
        }
        public Component label() {
            int current = index();
            return current < 0 ? missingLabel() : labelFor(values.get(current));
        }
        public Component labelAt(int index) {
            return labelFor(values.get(Math.max(0, Math.min(values.size() - 1, index))));
        }
        private Component labelFor(T value) {
            Component written = label.apply(value);
            if (written != null) {
                return written;
            }
            return missingLabel();
        }
        private Component missingLabel() {
            if (!toldMissingLabel) {
                toldMissingLabel = true;
                LOGGER.warning("a cycle row has no label; showing a placeholder.");
            }
            return MISSING_LABEL;
        }
        public int count() {
            return values.size();
        }
        public int index() {
            T current = pending();
            if (current == null) {
                position = -1;
            } else if (position < 0 || !Objects.equals(current, values.get(position))) {
                position = values.indexOf(current);
            }
            return position;
        }
        @Override
        public void set(T value) {
            if (value == null || !values.contains(value)) {
                throw new IllegalArgumentException("the choice given to " + named(name())
                        + " is not on its list.");
            }
            super.set(value);
        }
        public void setIndex(int index) {
            if (index >= 0 && index < values.size()) {
                position = index;
                set(values.get(index));
            }
        }
    }
    public static final class Text extends Value<String> implements Editable {
        private final String given;
        private final Function<String, String> refusing;
        public Text(Component name, Component description, String defaultValue,
                String current, Consumer<String> sink) {
            this(name, description, defaultValue, current, sink, null);
        }
        private Text(Component name, Component description, String defaultValue,
                String current, Consumer<String> sink,
                Function<String, String> refusing) {
            super(name, description, defaultValue,
                    current == null ? defaultValue : current, sink);
            if (defaultValue == null) {
                throw new NullPointerException(named(name) + " has no shipped value.");
            }
            this.refusing = refusing;
            given = pending();
        }
        public static Text refusing(Component name, Component description,
                String defaultValue, String current, Consumer<String> sink,
                Function<String, String> refusing) {
            return new Text(name, description, defaultValue, current, sink,
                    Objects.requireNonNull(refusing, () -> named(name)
                            + " has no refusal rule."));
        }
        @Override
        public Kind kind() {
            return Kind.STRING;
        }
        @Override
        public String format() {
            return pending();
        }
        public String refusal(String value) {
            return refusing == null ? null : refusing.apply(value == null ? "" : value);
        }
        @Override
        public boolean accepts(String value) {
            return refusal(value) == null;
        }
        @Override
        public void setFromString(String value) {
            String typed = value == null ? "" : value;
            if (refusal(typed) == null) {
                set(typed);
            }
        }
        @Override
        protected boolean shouldApply(String value) {
            String refused = refusal(value);
            if (refused == null) {
                return true;
            }
            if (Objects.equals(value, given)) {
                return false;
            }
            throw new IllegalStateException(refused);
        }
    }
    public record Swatch(Preset preset, int custom) {
        public enum Preset {
            AMBER(rgba(0xE0A33A, 0xDD), "Amber"),
            RED(rgba(0xD62A2A, 0xDD), "Red"),
            TEAL(rgba(0x46DCC6, 0xDD), "Teal"),
            CLEAR(rgba(0x000000, 0x00), "Clear"),
            BLACK(rgba(0x1A1A1A, 0xDD), "Black"),
            WHITE(rgba(0xEAF6F8, 0xDD), "White"),
            GREY(rgba(0x808080, 0xDD), "Grey"),
            DEFAULT(0, "Default"),
            CUSTOM(0, "Custom");
            private final int argb;
            private final String label;
            Preset(int argb, String label) {
                this.argb = argb;
                this.label = label;
            }
            private static final Preset[] VALUES = values();
            private static int rgba(int rgb, int alpha) {
                return (alpha << 24) | (rgb & 0xFFFFFF);
            }
            public String label() {
                return label;
            }
        }
        private static final String HEX_DIGITS = "0123456789ABCDEF";
        public static final Swatch DEFAULT = new Swatch(Preset.DEFAULT, 0);
        public Swatch {
            preset = preset == null ? Preset.DEFAULT : preset;
            custom = preset == Preset.CUSTOM ? custom : 0;
        }
        public static Swatch of(Preset preset) {
            return new Swatch(preset, 0);
        }
        public static Swatch custom(int argb) {
            return new Swatch(Preset.CUSTOM, argb);
        }
        public int resolve(int shipped) {
            if (preset == Preset.DEFAULT) {
                return shipped;
            }
            if (preset == Preset.CUSTOM) {
                return custom;
            }
            return preset.argb;
        }
        public String format() {
            if (preset != Preset.CUSTOM) {
                return preset.label();
            }
            char[] digits = new char[9];
            digits[0] = '#';
            int rgba = Integer.rotateLeft(custom, 8);
            for (int i = 8; i > 0; i--) {
                digits[i] = HEX_DIGITS.charAt(rgba & 0xF);
                rgba >>>= 4;
            }
            return new String(digits);
        }
        public static Swatch parse(String text, int alphaWhenAbsent) {
            if (text == null) {
                return null;
            }
            String value = text.trim();
            for (Preset candidate : Preset.VALUES) {
                if (candidate != Preset.CUSTOM
                        && value.equalsIgnoreCase(candidate.name())) {
                    return of(candidate);
                }
            }
            int start = value.startsWith("#") ? 1 : 0;
            int length = value.length() - start;
            if (length != 6 && length != 8) {
                return null;
            }
            int rgb = 0;
            int alpha = 0;
            for (int i = 0; i < length; i++) {
                int digit = Character.digit(value.charAt(start + i), 16);
                if (digit < 0) {
                    return null;
                }
                if (i < 6) {
                    rgb = (rgb << 4) | digit;
                } else {
                    alpha = (alpha << 4) | digit;
                }
            }
            if (length == 6) {
                int kept = alphaWhenAbsent & 0xFF;
                alpha = kept == 0 ? 0xFF : kept;
            }
            return custom((alpha << 24) | rgb);
        }
    }
    public static final class Colour extends Value<Swatch> implements Editable {
        private final int shipped;
        private Swatch formattedFor;
        private String formatted;
        public Colour(Component name, Component description, int shipped,
                Swatch current, Consumer<Swatch> sink) {
            super(name, description, Swatch.DEFAULT,
                    current == null ? Swatch.DEFAULT : current, sink);
            this.shipped = shipped;
        }
        public int shipped() {
            return shipped;
        }
        public int argb() {
            return pending().resolve(shipped);
        }
        @Override
        public Kind kind() {
            return Kind.COLOUR;
        }
        @Override
        public String format() {
            Swatch value = pending();
            if (formatted == null || value != formattedFor) {
                formatted = value.format();
                formattedFor = value;
            }
            return formatted;
        }
        @Override
        public boolean accepts(String value) {
            return Swatch.parse(value, argb() >>> 24) != null;
        }
        @Override
        public void setFromString(String value) {
            Swatch swatch = Swatch.parse(value, argb() >>> 24);
            if (swatch != null) {
                set(swatch);
            }
        }
    }
    public static final class Action extends Opt {
        private final Component text;
        private final Runnable action;
        public Action(Component name, Component description, Component text,
                Runnable action) {
            super(name, description);
            this.text = Objects.requireNonNull(text, () -> named(name)
                    + " has no label.");
            this.action = Objects.requireNonNull(action, () -> named(name)
                    + " has no action.");
        }
        @Override
        public Kind kind() {
            return Kind.BUTTON;
        }
        @Override
        public String format() {
            return text.getString();
        }
        public void run() {
            action.run();
        }
    }
}

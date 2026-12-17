package dev.sandpaper.client.gui;
import com.mojang.blaze3d.platform.InputConstants;
import dev.sandpaper.api.theme.SpecialWood;
import dev.sandpaper.client.gui.options.Opt;
import dev.sandpaper.client.gui.theme.BlendedPalette;
import dev.sandpaper.client.gui.theme.ThemeHost;
import dev.sandpaper.client.gui.options.Opt.Kind;
import dev.sandpaper.client.gui.options.OptPage;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
public final class AeroPainter {
    private static final int SLIDER_KNOB_RISE = 3;
    private static final int RADIUS_ROW = 2;
    private static final int[] R1 = {1};
    private static final int[] R2 = {2, 1};
    private static final BlendedPalette DEFAULT_PALETTE = BlendedPalette.specialDefaults();
    public static final int HEADER_H = 24;
    public static final int FOOTER_MIN = 42;
    public static final int FOOTER_MAX = 74;
    public static final int MARGIN = 6;
    public static final int LIST_W = 104;
    public static final int ROW_H = 18;
    public static final int GROUP_H = 15;
    public static final int PAGE_ROW_H = 16;
    public static final int CONTROL_W = 58;
    public static final int FIELD_W = 128;
    public static final int GUTTER = 8;
    public static final int NAME_MIN = 64;
    public static final String CUT = "...";
    private static final String BOLD_FORMAT = String.valueOf('\u00A7') + 'l';
    public static final int SECTION_H = 27;
    public static final int SECTION_GAP = 6;
    // 3 lines hold the hint at every Auto scale.
    private static final int RESET_HINT_LINES = 3;
    // Minecraft fonts keep 9 px lines.
    private static final int RESET_HINT_H = RESET_HINT_LINES * 9;
    public static final int GROUP_GAP = 3;
    public static final int SCROLLBAR_OFFSET = 5;
    public static final int SCROLLBAR_WIDTH = 7;
    // Pixel offset past a row or tab mark.
    private static final int MARK_ROOM = 4;
    public static final int MENU_MIN = 505;
    public static final int MENU_MAX = 555;
    public static final int FULL_BLEED = 605;
    public static final int FLOATING = 655;
    private static final long HOVER_NANOS = 110_000_000L;
    private static final long PAGE_NANOS = 165_000_000L;
    private static final int PAGE_ROW_PITCH = PAGE_ROW_H + 1;
    public static final int FOCUS_LEAD_ROWS = 3;
    private static final int THEME_GRID_MIN = 720;
    private static final int THEME_GRID_MAX = 1000;
    private static final int THEME_FOOTER_H = 56;
    private static final int THEME_FIELD_MIN = 84;
    private static final int THEME_BANNER_H = 26;
    private static final int THEME_CHROME_GAP = 4;
    private static final int THEME_FOOTER_BUTTONS = 4;
    private static final int SPECIAL_CORNER_PANEL = 52;
    private static final int SPECIAL_CORNER_FOOTER = 42;
    private static final int SPECIAL_GLASS_INSET = 3;
    // Smallest wood regions that hold the built-in text.
    private static final int WOOD_TABS_W = 72;
    private static final int WOOD_SETTINGS_W = 252;
    private static final int WOOD_SEARCH_W = 140;
    private static final int WOOD_SEARCH_H = 11;
    private static final int WOOD_FOOTER_H = 35;
    private static final int WOOD_EDGE = 2;
    // Room for two help lines.
    private static final int WOOD_FOOTER_GROWN_H = 44;

    public static final class Entry {
        final OptPage.Group group;
        final Opt option;
        final Kind kind;
        final String header;
        final int section;
        final boolean sectionBreak;
        String name;
        int y;
        int h;
        float hover;
        int column = 0;
        boolean grid;
        int controlX0 = 0;
        int controlX1 = 0;
        int controlY0 = 0;
        int controlY1 = 0;
        // Inputs of the last control layout.
        long laidRevision = -1L;
        Object laidFace;
        int laidColumn;
        long laidLabels;
        FitMemo nameFit;
        Entry(OptPage.Group group, Opt option, Kind kind, String header,
                int section, boolean sectionBreak) {
            this.group = group;
            this.option = option;
            this.kind = kind;
            this.header = header;
            this.section = section;
            this.sectionBreak = sectionBreak;
        }
        public boolean isHeader() {
            return option == null;
        }
        public boolean isSection() {
            return sectionBreak;
        }
        public int section() {
            return section;
        }
        public String header() {
            return header;
        }
        public int y() {
            return y;
        }
        public int h() {
            return h;
        }
        public Opt option() {
            return option;
        }
        public int controlLeft() {
            return controlX0;
        }
        public int controlRight() {
            return controlX1;
        }
        public int column() {
            return column;
        }
    }
    private static final class Hover {
        float value;
        Hover(float value) {
            this.value = value;
        }
    }
    public interface ThemedFrames {
        long frameRevision();
        default boolean underlayLive() {
            return false;
        }
        void beginFrameLog(FrameLog log);
        void endFrameLog();
        void replayFrame(FrameLog log, AeroSurface surface);
        void replay(FrameCall call);
    }
    public enum FrameOp {
        FILL,
        GRADIENT,
        TEXT,
        SPRITE,
        CLIP,
        UNCLIP,
        REGION,
        ROTATED,
        ROTATED_BATCH
    }
    public static final class FrameCall {
        public FrameOp op;
        public boolean themed;
        public String text;
        public Object texture;
        public int a;
        public int b;
        public int c;
        public int d;
        public int e;
        public int f;
        public int g;
        public int h;
        public int i;
        public float u;
        public float v;
        public float radians;
        public float[] xs;
        public float[] ys;
        public boolean flag;
        private float[] heldX;
        private float[] heldY;
        public FrameCall(FrameOp op, boolean themed) {
            this.op = op;
            this.themed = themed;
        }
    }
    public static final class FrameLog {
        private static final int LIMIT = 16384;
        // Coordinate pairs a log keeps for reuse.
        private static final int PAIR_LIMIT = 16384;
        private final ArrayList<FrameCall> calls = new ArrayList<>();
        private final FrameCall refused = new FrameCall(FrameOp.UNCLIP, false);
        private int size;
        private int heldPairs;
        private boolean overflow;
        // Reused call slots: reset only an unstored log.
        public void reset() {
            size = 0;
            overflow = false;
        }
        public FrameCall obtain(FrameOp op, boolean themed) {
            if (size >= LIMIT) {
                overflow = true;
                return refused;
            }
            FrameCall call;
            if (size < calls.size()) {
                call = calls.get(size);
                call.op = op;
                call.themed = themed;
                call.text = null;
                call.texture = null;
                call.xs = null;
                call.ys = null;
            } else {
                call = new FrameCall(op, themed);
                calls.add(call);
            }
            size++;
            return call;
        }
        // Always copies: the caller reuses its arrays.
        public void keepCoords(FrameCall call, float[] xs, float[] ys, int count) {
            int had = call.heldX == null ? 0 : call.heldX.length;
            boolean fits = call.heldX != null && had >= count;
            if (call == refused || count < 0 || count > xs.length || count > ys.length
                    || !fits && heldPairs - had + count > PAIR_LIMIT) {
                call.xs = Arrays.copyOf(xs, count);
                call.ys = Arrays.copyOf(ys, count);
                return;
            }
            if (!fits) {
                heldPairs += count - had;
                call.heldX = new float[count];
                call.heldY = new float[count];
            }
            System.arraycopy(xs, 0, call.heldX, 0, count);
            System.arraycopy(ys, 0, call.heldY, 0, count);
            call.xs = call.heldX;
            call.ys = call.heldY;
        }
        public boolean complete() {
            return !overflow;
        }
        public void recordFill(boolean themed, int x0, int y0, int x1, int y1, int argb) {
            FrameCall call = obtain(FrameOp.FILL, themed);
            call.a = x0;
            call.b = y0;
            call.c = x1;
            call.d = y1;
            call.e = argb;
        }
        public void recordBand(boolean themed, int x0, int y0, int x1, int y1,
                int topArgb, int bottomArgb) {
            FrameCall call = obtain(FrameOp.GRADIENT, themed);
            call.a = x0;
            call.b = y0;
            call.c = x1;
            call.d = y1;
            call.e = topArgb;
            call.f = bottomArgb;
        }
        public void recordText(boolean themed, String text, int x, int y, int argb, boolean shadow) {
            FrameCall call = obtain(FrameOp.TEXT, themed);
            call.text = text;
            call.a = x;
            call.b = y;
            call.c = argb;
            call.flag = shadow;
        }
        public void recordClip(boolean themed, int x0, int y0, int x1, int y1) {
            FrameCall call = obtain(FrameOp.CLIP, themed);
            call.a = x0;
            call.b = y0;
            call.c = x1;
            call.d = y1;
        }
        public void recordUnclip(boolean themed) {
            obtain(FrameOp.UNCLIP, themed);
        }
        public void replay(AeroSurface plain, ThemedFrames themed) {
            if (overflow) {
                return;
            }
            for (int index = 0; index < size; index++) {
                FrameCall call = calls.get(index);
                if (call.themed) {
                    themed.replay(call);
                    continue;
                }
                FrameOp op = call.op;
                if (op == FrameOp.FILL) plain.fill(call.a, call.b, call.c, call.d, call.e);
                else if (op == FrameOp.GRADIENT) plain.gradient(call.a, call.b, call.c, call.d, call.e, call.f);
                else if (op == FrameOp.TEXT) plain.text(call.text, call.a, call.b, call.c, call.flag);
                else if (op == FrameOp.SPRITE) plain.trySprite(call.text, call.a, call.b, call.c, call.d, call.e);
                else if (op == FrameOp.CLIP) plain.clip(call.a, call.b, call.c, call.d);
                else if (op == FrameOp.UNCLIP) plain.unclip();
            }
        }
    }
    private record FitKey(String text, int room) { }
    // One fit held per site; text changes cannot grow it.
    private static final class FitMemo {
        private String text;
        private int room;
        private Object face;
        private long revision;
        String shown;
        boolean holds(String text, int room, Object face, long revision) {
            return this.room == room && this.face == face && this.revision == revision
                    && text.equals(this.text);
        }
        String keep(String text, int room, Object face, long revision, String shown) {
            this.text = text;
            this.room = room;
            this.face = face;
            this.revision = revision;
            this.shown = shown;
            return shown;
        }
    }
    // Fixed labels; layout() drops them when the language object changes.
    private static final class Labels {
        final String resetHint;
        final String reset;
        final String cancel;
        final String apply;
        final String applyLead;
        final String applyTail;
        final String done;
        final String searchHint;
        final String keyHint;
        final String notSet;
        Labels(String resetHint, String reset, String cancel, String apply, String applyLead, String applyTail, String done, String searchHint, String keyHint, String notSet) {
            this.resetHint = resetHint;
            this.reset = reset;
            this.cancel = cancel;
            this.apply = apply;
            this.applyLead = applyLead;
            this.applyTail = applyTail;
            this.done = done;
            this.searchHint = searchHint;
            this.keyHint = keyHint;
            this.notSet = notSet;
        }
        String resetHint() { return resetHint; }
        String reset() { return reset; }
        String cancel() { return cancel; }
        String apply() { return apply; }
        String applyLead() { return applyLead; }
        String applyTail() { return applyTail; }
        String done() { return done; }
        String searchHint() { return searchHint; }
        String keyHint() { return keyHint; }
        String notSet() { return notSet; }
    }
    private Labels labels;
    private static String word(String key, String fallback) {
        return plain(net.minecraft.network.chat.Component.translatableWithFallback(key, fallback));
    }
    private Labels labels() {
        if (labels == null) {
            labels = new Labels(
                    word("sandpaper.config.searchResetHint",
                            "Use Reset to clear the search and return to the top."),
                    word("sandpaper.config.reset", "Reset"),
                    word("sandpaper.config.cancel", "Cancel"),
                    word("sandpaper.config.apply", "Apply"),
                    word("sandpaper.config.applyLead", "Apply ("),
                    word("sandpaper.config.applyTail", ")"),
                    word("sandpaper.config.done", "Done"),
                    word("sandpaper.config.searchHint", "Search all mod settings..."),
                    "F3 " + word("sandpaper.config.hintF3", "Debug")
                            + "  F2 " + word("sandpaper.config.hintF2", "Shot"),
                    word("sandpaper.config.notSet", "not set"));
        }
        return labels;
    }
    // Coarse pointer state: exact position only where it changes pixels.
    private record HoverKey(Entry row, int page, int zones, int mouseX, int mouseY) { }
    private static final class StoredFrame {
        final FrameLog log;
        final long revision;
        final HoverKey hover;
        final boolean tipShown;
        final boolean live;
        final int width;
        final int height;
        final Object face;
        final long themeRevision;
        // Hovered row control edges; null keeps the exact pointer.
        int[] edges;
        StoredFrame(FrameLog log, long revision, HoverKey hover, boolean tipShown, boolean live,
                int width, int height, Object face, long themeRevision) {
            this.log = log;
            this.revision = revision;
            this.hover = hover;
            this.tipShown = tipShown;
            this.live = live;
            this.width = width;
            this.height = height;
            this.face = face;
            this.themeRevision = themeRevision;
        }
    }
    private static final class RecordingBackdrop implements AeroSurface {
        private final AeroSurface.Backdrop delegate;
        private final FrameLog log;
        RecordingBackdrop(AeroSurface.Backdrop delegate, FrameLog log) {
            this.delegate = delegate;
            this.log = log;
        }
        private FrameCall record(FrameOp op) {
            return log.obtain(op, false);
        }
        @Override
        public void fill(int x0, int y0, int x1, int y1, int argb) {
            delegate.fill(x0, y0, x1, y1, argb);
            log.recordFill(false, x0, y0, x1, y1, argb);
        }
        @Override
        public void gradient(int x0, int y0, int x1, int y1, int topArgb, int bottomArgb) {
            delegate.gradient(x0, y0, x1, y1, topArgb, bottomArgb);
            log.recordBand(false, x0, y0, x1, y1, topArgb, bottomArgb);
        }
        @Override
        public void text(String text, int x, int y, int argb, boolean shadow) {
            delegate.text(text, x, y, argb, shadow);
            log.recordText(false, text, x, y, argb, shadow);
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
        public Object faceKey() {
            return delegate.faceKey();
        }
        @Override
        public void sprite(String id, int x, int y, int w, int h, int argb) {
            trySprite(id, x, y, w, h, argb);
        }
        @Override
        public boolean trySprite(String id, int x, int y, int w, int h, int argb) {
            boolean drawn = delegate.trySprite(id, x, y, w, h, argb);
            FrameCall call = record(FrameOp.SPRITE);
            call.text = id;
            call.a = x;
            call.b = y;
            call.c = w;
            call.d = h;
            call.e = argb;
            return drawn;
        }
        @Override
        public int width() {
            return delegate.width();
        }
        @Override
        public int height() {
            return delegate.height();
        }
        @Override
        public void clip(int x0, int y0, int x1, int y1) {
            delegate.clip(x0, y0, x1, y1);
            log.recordClip(false, x0, y0, x1, y1);
        }
        @Override
        public void unclip() {
            delegate.unclip();
            log.recordUnclip(false);
        }
    }
    private String title;
    private final List<OptPage> pages;
    private final Map<Opt, Hover> hovers = new IdentityHashMap<>();
    private final Map<Opt, Integer> enumWidths = new IdentityHashMap<>();
    private List<Entry> hoverEntries = new ArrayList<>();
    private List<Entry> hoverNext = new ArrayList<>();
    private static final int UPPER_HEADERS_MAX = 128;
    private final Map<String, String> upperHeaders = new HashMap<>();
    private final int[] countLabelKeys = {-1, 0, 0, 0, 0, 0, 0, 0};
    private final String[] countLabelValues = new String[8];
    private final Map<Opt, EnumLabelWidth> enumLabelWidths = new IdentityHashMap<>();
    private static final class EnumLabelWidth {
        final long revision;
        final Object face;
        final int width;
        EnumLabelWidth(long revision, Object face, int width) {
            this.revision = revision;
            this.face = face;
            this.width = width;
        }
        long revision() { return revision; }
        Object face() { return face; }
        int width() { return width; }
    }
    private static final int ROW_NAMES_MAX = 256;
    private static final int FIT_CACHE_MAX = 512;
    private final Map<Opt, String> rowNames = new IdentityHashMap<>();
    private final Map<Object, SearchText> searchIndex = new IdentityHashMap<>();
    private int searchIndexRevision = Integer.MIN_VALUE;
    private final Map<FitKey, Fitted> fittedText = new HashMap<>();
    private final Map<Opt, String> rowValues = new IdentityHashMap<>();
    private long localRevision;
    private long seenOptRevision;
    private long cacheEntriesRevision = Long.MIN_VALUE;
    private long editCountRevision = Long.MIN_VALUE;
    private int editCount;
    private StoredFrame themedFrame;
    private FrameLog logA;
    private FrameLog logB;
    private int lastChevronRight;
    private Object chevronFace;
    private long chevronRevision = -1L;
    private int chevronLeftWidth;
    private int chevronRightWidth;
    private final float[] pageHover;
    private int width;
    private int height;
    private int geometryMenuW;
    private int geometryMenuX;
    private int geometryMenuRight;
    private int geometryContentX;
    private int geometryContentRight;
    private int geometryRowRight;
    private int geometryBarX;
    private int geometryFooterHeight;
    private int geometryContentBottom;
    private int geometryViewHeight;
    private int geometryControlX;
    private int geometryValueRight;
    private int geometryFieldX;
    private int geometryNameX;
    private int geometryEnumRoom;
    private int geometryValueRoom;
    private int geometrySearchX;
    private int geometrySearchRight;
    private SpecialWood.Region specialSearch = null;
    private SpecialWood.Region specialTabs = null;
    private SpecialWood.Region specialSettings = null;
    private SpecialWood.Region specialFooter = null;
    private final int[] tabsInset = new int[4];
    private final int[] settingsInset = new int[4];
    private final int[] footerInset = new int[4];
    private final FitMemo crumbFit = new FitMemo();
    private int scroll;
    private String query = "";
    private List<Entry> entries = List.of();
    // Same rows as entries; written only with it.
    private Entry[] rows = new Entry[0];
    private boolean pendingRebuild;
    private int rebuiltRevision = -1;
    private int contentHeight;
    private String emptyMessage = "";
    private int[] sectionY;
    private int[] sectionEnd;
    private String[] pageNames;
    private int[] matchCounts;
    private int current;
    private Entry hovered;
    private Entry focused;
    private int focusZone = 1;
    private int hoveredPage = -1;
    private boolean draggingSlider;
    private Opt dragOption;
    private Object dragFrom;
    private boolean draggingBar;
    private int centerpieceX;
    private int centerpieceY;
    private int barGrab;
    private boolean searchFocused;
    private String editing = "";
    private int caret;
    private int editScroll;
    private Opt editingOption;
    private boolean editDirty;
    private Object caretFace;
    private String caretText;
    private int caretIndex = -1;
    private int caretWidth;
    private float pagePhase = 1.0f;
    private long lastNanos;
    private boolean refusalCacheActive;
    private boolean refusalCached;
    private Opt refusalOption;
    private String refusalText;
    private String refusalResult;
    private String wrapText;
    private int wrapWidth;
    private int wrapLines;
    private Object wrapFace;
    private List<String> wrapped = List.of();
    private String resetHintText;
    private int resetHintWidth;
    private Object resetHintFace;
    private List<String> resetHintWrap = List.of();
    private String footerBody;
    private Consumer<Opt.Action> buttonAction = opt -> { };
    private Runnable applyAction = () -> { };
    private Runnable doneAction = () -> { };
    private ThemeHost themeSession = null;
    private int pointerX = Integer.MIN_VALUE;
    private int pointerY = Integer.MIN_VALUE;
    private int paintColumn = -1;
    private boolean paintGrid;
    private AeroSurface layoutSurface;
    private Object layoutFace;
    private int pinnedPage = -1;
    private String themedTip = "";
    private static final int HOVER_RECTS_MAX = 8;
    private final int[] hoverRects = new int[HOVER_RECTS_MAX * 4];
    private int hoverRectCount;
    private int themedApplyEdits = -1;
    private String themedApplyLabel = "";
    private String themedEngagedLabel = "";
    private Entry themedDescribed = null;
    private String themedDescription = "";
    private Runnable cancelAction = () -> { };
    private Runnable pressAction = () -> { };
    private final List<String> modNames;
    private final int[] tabSlots;
    // Tab slot of each page; fixed with tabSlots.
    private final int[] pageSlots;
    private final int rowCapacity;
    // Fitted sidebar text, one per tab slot.
    private final FitMemo[] tabFits;
    // Last section hit: its offsets and index.
    private int shownFrom;
    private int shownTo;
    private int shownSection;
    public AeroPainter(String title, List<OptPage> pages) {
        this(title, pages, null);
    }
    // Built once with its theme, not twice.
    AeroPainter(String title, List<OptPage> pages, ThemeHost session) {
        this.title = title;
        this.pages = List.copyOf(pages);
        this.pageHover = new float[this.pages.size()];
        List<String> mods = new ArrayList<>();
        int capacity = 0;
        for (OptPage page : this.pages) {
            if (page.mod() != null && !mods.contains(page.mod())) {
                mods.add(page.mod());
            }
            capacity++;
            for (OptPage.Group group : page.groups()) {
                capacity += 1 + group.options().size();
            }
        }
        this.rowCapacity = capacity;
        boolean headed = mods.size() > 1;
        this.modNames = List.copyOf(mods);
        int[] slots = new int[this.pages.size() * 2];
        int used = 0;
        String lastMod = null;
        for (int at = 0; at < this.pages.size(); at++) {
            String mod = this.pages.get(at).mod();
            if (headed && mod != null && !mod.equals(lastMod)) {
                slots[used++] = -1 - mods.indexOf(mod);
                lastMod = mod;
            }
            slots[used++] = at;
        }
        this.tabSlots = Arrays.copyOf(slots, used);
        this.tabFits = new FitMemo[used];
        this.pageSlots = new int[this.pages.size()];
        for (int at = 0; at < used; at++) {
            if (slots[at] >= 0) {
                pageSlots[slots[at]] = at;
            }
        }
        seenOptRevision = Opt.revision();
        themeSession = session;
        geometry();
        rebuild();
        themeAttached(0);
    }
    public void attachThemeSession(ThemeHost session) {
        if (themeSession == session) {
            return;
        }
        release();
        noteChange();
        int offset = scroll;
        pinnedPage = -1;
        themeSession = session;
        geometry();
        rebuild();
        themeAttached(offset);
    }
    private void themeAttached(int offset) {
        if (themed()) {
            themeSession.scrollPhysics().snapTo(offset);
            themedEngagedLabel = plain(net.minecraft.network.chat.Component
                    .translatableWithFallback(
                            "sandpaper.config.themedSections", "Sections with a theme: "))
                    + themeSession.engagedCount();
        }
    }
    ThemeHost themeSession() {
        return themeSession;
    }
    void onCancel(Runnable action) {
        cancelAction = action;
    }
    private boolean themed() {
        return themeSession != null;
    }
    private boolean themedGrid() {
        return themed() && specialSettings == null && width >= THEME_GRID_MIN;
    }
    private boolean gridForPage(int page) {
        return themed() && width >= THEME_GRID_MIN && !themeSession.specialLayout(page);
    }
    void layoutSurface(AeroSurface surface) {
        Object face = surface == null ? null : surface.faceKey();
        boolean changed = layoutSurface == null || surface == null || layoutFace != face;
        layoutFace = face;
        layoutSurface = surface;
        if (changed) {
            noteChange();
            geometry();
            layoutControls();
            syncThemeSpans();
        }
    }
    public void onButton(Consumer<Opt.Action> action) {
        this.buttonAction = action;
    }
    public void onApply(Runnable action) {
        this.applyAction = action;
    }
    public void onDone(Runnable action) {
        this.doneAction = action;
    }
    void onPress(Runnable action) {
        this.pressAction = action;
    }
    public void refreshTitle(net.minecraft.network.chat.Component title) {
        String refreshed = plain(title);
        if (!this.title.equals(refreshed)) {
            noteChange();
            this.title = refreshed;
        }
    }
    public void layout(int width, int height) {
        noteChange();
        this.width = width;
        this.height = height;
        geometry();
        enumLabelWidths.clear();
        enumWidths.clear();
        upperHeaders.clear();
        Arrays.fill(tabFits, null);
        crumbFit.text = null;
        labels = null;
        themedApplyEdits = -1;
        rowNames.clear();
        searchIndex.clear();
        resizeRows();
    }
    private void noteChange() {
        localRevision++;
        themedFrame = null;
    }
    private long currentRevision() {
        int options = Opt.revision();
        if (seenOptRevision != options) {
            seenOptRevision = options;
            noteChange();
        }
        return localRevision;
    }
    private void prepareCaches() {
        long revision = currentRevision();
        if (cacheEntriesRevision != revision) {
            cacheEntriesRevision = revision;
            fittedText.clear();
            rowValues.clear();
        }
    }
    private void resizeRows() {
        if (draggingSlider) {
            layoutControls();
            pendingRebuild = true;
        } else {
            rebuild();
            // A new row grid moves every section start.
            if (themed() && pinnedPage >= 0 && sectionShown(pinnedPage)) {
                themeSession.scrollPhysics().snapTo(sectionStart(pinnedPage));
                scroll = clampOffset(sectionStart(pinnedPage), maxScroll());
            }
        }
    }
    public void layoutFrame(int width, int height) {
        currentRevision();
        if (width != this.width || height != this.height) {
            noteChange();
            this.width = width;
            this.height = height;
            geometry();
            enumWidths.clear();
            if (themed()) {
                resizeRows();
            } else {
                layoutControls();
            }
        }
        if (!query.isEmpty() && !draggingSlider && rebuiltRevision != Opt.revision()) {
            rebuild();
            return;
        }
        sync();
        clampScroll();
        current = settle(current);
    }
    public int pageCount() {
        return pages.size();
    }
    public int page() {
        sync();
        return current;
    }
    public int scrollOffset() {
        sync();
        return scroll;
    }
    public int contentHeight() {
        sync();
        return contentHeight;
    }
    public int maxScroll() {
        sync();
        return Math.max(0, contentHeight - viewHeight());
    }
    public List<Entry> entries() {
        sync();
        return entries;
    }
    public Entry focused() {
        sync();
        return focused;
    }
    public String query() {
        return query;
    }
    public boolean searchFocused() {
        return searchFocused;
    }
    public String editingText() {
        return editing;
    }
    public Opt editingOption() {
        return editingOption;
    }
    private static String plain(net.minecraft.network.chat.Component component) {
        return component == null ? "" : component.getString();
    }
    private static String valueText(Opt option) {
        return option.format();
    }
    // Lowercase search text, built once per option revision.
    private static final class SearchText {
        final String name;
        final String lower;
        String lowerValue;
        SearchText(String name) {
            this.name = name;
            this.lower = name.toLowerCase(Locale.ROOT);
        }
        String lowerValue(Opt option) {
            if (lowerValue == null) {
                lowerValue = valueText(option).toLowerCase(Locale.ROOT);
            }
            return lowerValue;
        }
    }
    private SearchText searchText(Opt option) {
        SearchText found = searchIndex.get(option);
        if (found == null) {
            found = new SearchText(plain(option.name()));
            searchIndex.put(option, found);
        }
        return found;
    }
    private SearchText searchText(OptPage.Group group) {
        SearchText found = searchIndex.get(group);
        if (found == null) {
            found = new SearchText(plain(group.name()));
            searchIndex.put(group, found);
        }
        return found;
    }
    private String valueTextCached(Opt option) {
        prepareCaches();
        String value = rowValues.get(option);
        if (value == null) {
            value = valueText(option);
            rowValues.put(option, value);
        }
        return value;
    }
    public int matchCount(int index) {
        sync();
        if (query.isEmpty()) {
            return -1;
        }
        return matchCounts[index];
    }
    private void rebuild() {
        noteChange();
        pendingRebuild = false;
        int seen = Opt.revision();
        if (searchIndexRevision != seen) {
            searchIndex.clear();
            searchIndexRevision = seen;
        }
        List<Entry> built = new ArrayList<>(rowCapacity);
        List<Entry> moving = new ArrayList<>();
        int[] starts = new int[pages.size()];
        int[] ends = new int[pages.size()];
        String[] names = new String[pages.size()];
        int[] kept = new int[pages.size()];
        int y = 0;
        int open = -1;
        String q = query.toLowerCase(Locale.ROOT);
        boolean searching = !q.isEmpty();
        for (int p = 0; p < pages.size(); p++) {
            boolean grid = gridForPage(p);
            OptPage category = pages.get(p);
            names[p] = plain(category.name());
            int sectionTop = y + (built.isEmpty() ? 0 : SECTION_GAP);
            int cursor = sectionTop + SECTION_H;
            boolean pageHasContent = false;
            for (OptPage.Group group : category.groups()) {
                String groupName = null;
                boolean groupHit = false;
                if (searching) {
                    SearchText found = searchText(group);
                    groupName = found.name;
                    groupHit = found.lower.contains(q);
                }
                boolean headerBuilt = false;
                int column = 0;
                for (Opt option : group.options()) {
                    String optionName = null;
                    if (searching && !groupHit) {
                        SearchText found = searchText(option);
                        optionName = found.name;
                        if (!found.lower.contains(q) && !found.lowerValue(option).contains(q)) {
                            continue;
                        }
                    }
                    if (!headerBuilt) {
                        if (groupName == null) {
                            groupName = plain(group.name());
                        }
                        if (pageHasContent) {
                            cursor += GROUP_GAP;
                        } else {
                            Entry brk = new Entry(null, null, Kind.PLAIN,
                                    names[p], p, true);
                            brk.y = sectionTop;
                            brk.h = SECTION_H;
                            built.add(brk);
                            pageHasContent = true;
                        }
                        if (!groupName.equalsIgnoreCase(names[p])) {
                            Entry header = new Entry(group, null, Kind.PLAIN, groupName,
                                    p, false);
                            header.y = cursor;
                            header.h = GROUP_H;
                            cursor += GROUP_H;
                            built.add(header);
                        }
                        headerBuilt = true;
                    }
                    kept[p]++;
                    Entry row = new Entry(group, option, option.kind(),
                            groupName, p, false);
                    row.y = cursor;
                    row.h = ROW_H;
                    row.name = optionName;
                    Hover hover = hovers.get(option);
                    row.hover = hover == null ? 0.0f : hover.value;
                    if (row.hover != 0.0f) {
                        moving.add(row);
                    }
                    row.column = column;
                    row.grid = grid;
                    if (!grid || column == 1) {
                        cursor += ROW_H;
                    }
                    if (grid) {
                        column = 1 - column;
                    }
                    built.add(row);
                }
                if (column == 1) {
                    cursor += ROW_H;
                }
            }
            if (!pageHasContent) {
                starts[p] = -1;
                ends[p] = -1;
                continue;
            }
            starts[p] = sectionTop;
            if (open >= 0) {
                ends[open] = sectionTop;
            }
            open = p;
            y = cursor;
        }
        if (themed() && !searching && !built.isEmpty()) {
            Entry maintenance = new Entry(null, null, Kind.PLAIN, plain(
                    net.minecraft.network.chat.Component.translatableWithFallback(
                            "sandpaper.config.maintenance", "Settings files and reset")),
                    -1, true);
            maintenance.y = y + SECTION_GAP;
            maintenance.h = SECTION_H + RESET_HINT_H;
            built.add(maintenance);
            y = maintenance.y + maintenance.h;
        }
        if (open >= 0) {
            ends[open] = y;
        }
        this.entries = Collections.unmodifiableList(built);
        this.rows = built.toArray(Entry[]::new);
        layoutControls();
        this.sectionY = starts;
        this.sectionEnd = ends;
        shownTo = shownFrom;
        this.pageNames = names;
        hoverEntries.clear();
        hoverEntries.addAll(moving);
        hoverNext.clear();
        this.matchCounts = kept;
        this.contentHeight = y;
        this.emptyMessage = built.isEmpty()
                ? plain(net.minecraft.network.chat.Component.translatableWithFallback(
                        "sandpaper.config.nothingMatchesLead", "Nothing matches \""))
                        + query
                        + plain(net.minecraft.network.chat.Component.translatableWithFallback(
                                "sandpaper.config.nothingMatchesTail", "\"."))
                : "";
        clampScroll();
        focused = focused == null ? null : rowFor(built, focused.option);
        if (editingOption != null && rowFor(built, editingOption) == null) {
            stopEditing();
        }
        current = settle(current);
        syncThemeSpans();
        rebuiltRevision = seen;
    }
    private void queryChanged() {
        noteChange();
        pinnedPage = -1;
        if (query.isEmpty() && !draggingSlider) {
            rebuild();
            return;
        }
        pendingRebuild = true;
    }
    private void sync() {
        if (pendingRebuild && !draggingSlider) {
            rebuild();
        }
    }
    private static Entry rowFor(List<Entry> built, Opt option) {
        if (option == null) {
            return null;
        }
        for (Entry row : built) {
            if (row.option == option) {
                return row;
            }
        }
        return null;
    }
    private int settle(int wanted) {
        if (entries.isEmpty()) {
            return -1;
        }
        if (wanted >= 0 && wanted < sectionY.length && sectionY[wanted] >= 0) {
            return wanted;
        }
        return sectionAt(scroll);
    }
    public int focusLine(int offset) {
        return offset + Math.min(ROW_H * FOCUS_LEAD_ROWS, viewHeight() / 2);
    }
    public int sectionAt(int offset) {
        sync();
        int probe = focusLine(offset);
        if (probe >= shownFrom && probe < shownTo) {
            return shownSection;
        }
        int lastShown = -1;
        for (int i = 0; i < sectionY.length; i++) {
            if (sectionY[i] < 0) {
                continue;
            }
            lastShown = i;
            if (probe >= sectionY[i] && probe < sectionEnd[i]) {
                shownFrom = sectionY[i];
                shownTo = sectionEnd[i];
                shownSection = i;
                return i;
            }
        }
        return lastShown < 0 ? firstShown()
                : probe < 0 ? firstShown() : lastShown;
    }
    private int firstShown() {
        return entries.isEmpty() ? -1 : entries.get(0).section;
    }
    public int sectionStart(int index) {
        sync();
        if (index < 0 || index >= sectionY.length) {
            return 0;
        }
        if (sectionY[index] < 0) {
            throw new IllegalStateException("section " + index + " is hidden");
        }
        return sectionY[index];
    }
    public boolean sectionShown(int index) {
        sync();
        return index >= 0 && index < sectionY.length && sectionY[index] >= 0;
    }
    private int nextShown(int from, int by) {
        int n = pages.size();
        for (int step = 1; step <= n; step++) {
            int candidate = Math.floorMod(from + by * step, n);
            if (sectionShown(candidate)) {
                return candidate;
            }
        }
        return from;
    }
    private void clampScroll() {
        scroll = clampOffset(scroll, maxScroll());
    }
    private static int clampOffset(int offset, int max) {
        return Math.max(0, Math.min(offset, max));
    }
    private void placeSpecialRegions() {
        boolean special = themed() && themeSession.specialLayout();
        specialSearch = special ? SpecialWood.place(SpecialWood.SEARCH_SOURCE, width, height) : null;
        specialTabs = special ? SpecialWood.place(SpecialWood.TABS_SOURCE, width, height) : null;
        specialSettings = special ? SpecialWood.place(SpecialWood.SETTINGS_SOURCE, width, height) : null;
        specialFooter = special ? SpecialWood.place(SpecialWood.FOOTER_SOURCE, width, height) : null;
        if (!special) {
            Arrays.fill(tabsInset, 0);
            Arrays.fill(settingsInset, 0);
            Arrays.fill(footerInset, 0);
            return;
        }
        computeSpecialInsets();
        boolean small = specialTabs.w() < WOOD_TABS_W || specialSettings.w() < WOOD_SETTINGS_W
                || specialSearch.h() < WOOD_SEARCH_H || specialFooter.h() < WOOD_FOOTER_H;
        int need = specialTabsNeed();
        if (small || need > specialTabs.w()) {
            growSpecialRegions(need);
            computeSpecialInsets();
        }
    }

    private void computeSpecialInsets() {
        if (specialTabs == null || specialSettings == null || specialFooter == null) {
            return;
        }
        CornerArt.insets(specialCorner(SPECIAL_CORNER_PANEL, specialTabs), tabsInset);
        CornerArt.insets(specialCorner(SPECIAL_CORNER_PANEL, specialSettings), settingsInset);
        CornerArt.insets(specialCorner(SPECIAL_CORNER_FOOTER, specialFooter), footerInset);
    }

    // Widest header or tab the left column must hold.
    private int specialTabsNeed() {
        int need = 0;
        int left = Math.max(7, tabsInset[0]);
        int right = Math.max(3, tabsInset[1]);
        int tabRight = Math.max(8, tabsInset[1]);
        if (modNames.size() > 1) {
            for (int i = 0; i < modNames.size(); i++) {
                int text = specialTextWidth(upperHeader(modNames.get(i)));
                int w = Math.max(text + 14, text + left + right);
                if (w > need) {
                    need = w;
                }
            }
        }
        for (int i = 0; i < pages.size(); i++) {
            OptPage page = pages.get(i);
            int offset = page.icon() != null ? 21 : 7;
            int text = specialTextWidth(plain(page.name()));
            // Reserves space for mark, icon, and tab name.
            int past = page.icon() != null ? MARK_ROOM + 16 : MARK_ROOM;
            int w = Math.max(text + 11 + offset,
                    text + Math.max(3 + offset, tabsInset[0] + past) + tabRight);
            if (w > need) {
                need = w;
            }
        }
        return need;
    }

    private int specialTextWidth(String text) {
        return layoutSurface != null ? layoutSurface.textWidth(text) : themeSession.textWidth(text);
    }

    // Grows small regions, then centers the columns again.
    private void growSpecialRegions(int need) {
        int gap = Math.max(WOOD_EDGE, specialSettings.x() - specialTabs.right());
        int baseTabsW = Math.max(specialTabs.w(), WOOD_TABS_W);
        int settingsTarget = Math.max(specialSettings.w(), WOOD_SETTINGS_W);
        int baseSettingsW = Math.max(1, Math.min(settingsTarget,
                width - baseTabsW - gap - 2 * WOOD_EDGE));
        // Widening stops before shrinking the settings.
        int roomW = width - gap - 2 * WOOD_EDGE - baseSettingsW;
        int tabsW = Math.max(baseTabsW, Math.min(Math.max(baseTabsW, need), roomW));
        // A screen under the minimum shrinks settings only.
        int settingsW = Math.max(1, Math.min(settingsTarget,
                width - tabsW - gap - 2 * WOOD_EDGE));
        int total = tabsW + gap + settingsW;
        int left = Math.max(0, (width - total) / 2);
        int searchW = Math.min(total, Math.max(specialSearch.w(), WOOD_SEARCH_W));
        int searchH = Math.max(specialSearch.h(), WOOD_SEARCH_H);
        int footerH = Math.max(specialFooter.h(), WOOD_FOOTER_GROWN_H);
        int footerY = specialFooter.bottom() - footerH;
        int top = specialSearch.y() + searchH + 1;
        specialSearch = new SpecialWood.Region(left + total - searchW, specialSearch.y(), searchW, searchH);
        specialTabs = column(specialTabs, left, tabsW, top, footerY - WOOD_EDGE);
        specialSettings = column(specialSettings, left + tabsW + gap, settingsW, top, footerY - WOOD_EDGE);
        specialFooter = new SpecialWood.Region(left, footerY, total, footerH);
    }

    private static SpecialWood.Region column(SpecialWood.Region placed, int x, int w, int top, int bottom) {
        int y = Math.max(placed.y(), top);
        return new SpecialWood.Region(x, y, w, Math.max(1, Math.min(placed.bottom(), bottom) - y));
    }
    public SpecialWood.Region specialRegion(int which) {
        return switch (which) {
            case 0 -> specialSearch;
            case 1 -> specialTabs;
            case 2 -> specialSettings;
            default -> specialFooter;
        };
    }
    private void geometry() {
        placeSpecialRegions();
        geometryMenuW = themedGrid() ? Math.min(THEME_GRID_MAX, width - 2 * MARGIN)
                : width <= FULL_BLEED ? width
                : width >= FLOATING ? MENU_MAX
                : MENU_MIN + (int) ((float) (width - FULL_BLEED)
                        / (FLOATING - FULL_BLEED) * (MENU_MAX - MENU_MIN));
        geometryMenuX = menuX(geometryMenuW);
        geometryMenuRight = geometryMenuX + geometryMenuW;
        geometryContentX = geometryMenuX + MARGIN + LIST_W + MARGIN;
        geometryContentRight = geometryMenuRight - MARGIN;
        geometryRowRight = geometryContentRight - SCROLLBAR_OFFSET - SCROLLBAR_WIDTH;
        geometryBarX = geometryContentRight - 2 - SCROLLBAR_WIDTH;
        geometryFooterHeight = themed() ? THEME_FOOTER_H : Math.max(FOOTER_MIN, Math.min(FOOTER_MAX, height / 9));
        geometryContentBottom = height - MARGIN - geometryFooterHeight - MARGIN;
        geometryViewHeight = Math.max(ROW_H, geometryContentBottom - contentTop() - 5);
        geometryControlX = geometryRowRight - GUTTER - CONTROL_W;
        geometryValueRight = geometryControlX - GUTTER;
        geometryFieldX = geometryRowRight - GUTTER - FIELD_W;
        geometryNameX = geometryContentX + 4 + 8;
        geometryEnumRoom = Math.max(CONTROL_W,
                geometryRowRight - GUTTER - (geometryNameX + NAME_MIN + GUTTER));
        geometryValueRoom = Math.max(0,
                geometryValueRight - (geometryNameX + NAME_MIN + GUTTER));
        geometrySearchX = Math.max(geometryContentX, geometryMenuX + geometryMenuW / 2);
        geometrySearchRight = geometryMenuRight - MARGIN - 2;
        if (specialSettings != null) {
            geometryContentX = specialSettings.x();
            geometryContentRight = specialSettings.right();
            int innerRight = geometryContentRight - settingsInset[1];
            geometryBarX = Math.min(geometryContentRight - 2 - SCROLLBAR_WIDTH,
                    innerRight - SCROLLBAR_WIDTH);
            // A row that reaches past the bar takes its clicks.
            geometryRowRight = Math.min(geometryContentRight - SCROLLBAR_OFFSET - SCROLLBAR_WIDTH,
                    Math.min(innerRight + GUTTER, geometryBarX));
            geometryFooterHeight = specialFooter.h();
            geometryContentBottom = specialSettings.bottom();
            geometryViewHeight = Math.max(ROW_H, settingsClipBottom() - settingsListBase());
            geometryControlX = geometryRowRight - GUTTER - CONTROL_W;
            geometryValueRight = geometryControlX - GUTTER;
            geometryFieldX = geometryRowRight - GUTTER - FIELD_W;
            geometryNameX = geometryContentX + Math.max(4 + 8, settingsInset[0] + MARK_ROOM);
            geometryEnumRoom = Math.max(CONTROL_W, geometryRowRight - GUTTER - (geometryNameX + NAME_MIN + GUTTER));
            geometryValueRoom = Math.max(0, geometryValueRight - (geometryNameX + NAME_MIN + GUTTER));
            geometrySearchX = specialSearch.x();
            geometrySearchRight = specialSearch.right();
        }
    }
    private int listX() {
        return specialTabs != null ? specialTabs.x() : menuX() + MARGIN;
    }
    private int listW() {
        return specialTabs != null ? specialTabs.w() : LIST_W;
    }
    private int listTop() {
        return specialTabs != null ? specialTabs.y() : contentTop();
    }
    private int listBottom() {
        return specialTabs != null ? specialTabs.bottom() : contentBottom();
    }
    private int footerX() {
        return specialFooter != null ? specialFooter.x() : menuX() + MARGIN;
    }
    private int footerW() {
        return specialFooter != null ? specialFooter.w() : menuW() - 2 * MARGIN;
    }
    private int footerY() {
        return specialFooter != null ? specialFooter.y() : height - MARGIN - footerHeight();
    }
    public int menuW() {
        return geometryMenuW;
    }
    public int menuX() {
        return geometryMenuX;
    }
    private int menuX(int w) {
        return (width - w) / 2;
    }
    public int menuRight() {
        return geometryMenuRight;
    }
    public int contentX() {
        return geometryContentX;
    }
    public int contentRight() {
        return geometryContentRight;
    }
    public int rowRight() {
        return paintColumn == 0 && paintGrid ? columnDivider() - THEME_CHROME_GAP : geometryRowRight;
    }
    private int columnDivider() {
        return geometryContentX + (geometryRowRight - geometryContentX) / 2;
    }
    private int rowLeft(int column) {
        return column == 1 ? columnDivider() + THEME_CHROME_GAP : contentX();
    }
    public int barX() {
        return geometryBarX;
    }
    public int contentTop() {
        if (specialSettings != null) {
            return specialSettings.y();
        }
        return themed() ? searchTop() + searchHeight() + THEME_CHROME_GAP : MARGIN + HEADER_H;
    }
    public int footerHeight() {
        return geometryFooterHeight;
    }
    public int contentBottom() {
        return geometryContentBottom;
    }
    public int viewHeight() {
        return geometryViewHeight;
    }
    public int controlX() {
        return paintColumn < 0 ? geometryControlX : rowRight() - GUTTER - CONTROL_W;
    }
    public int valueRight() {
        return paintColumn < 0 ? geometryValueRight : controlX() - GUTTER;
    }
    public int fieldX() {
        return geometryFieldX;
    }
    private int themedFieldWidth(AeroSurface s, Entry e) {
        int room = rowRight() - 2 * GUTTER - nameX() - s.textWidth(e.name);
        return Math.max(THEME_FIELD_MIN, Math.min(FIELD_W, room));
    }
    private int themedEnumLimit(AeroSurface s, Entry e) {
        return rowRight() - GUTTER - 4 - nameX() - s.textWidth(nameOf(e.option));
    }
    private void noteCut(Entry e, String full, String shown) {
        if (e == hovered && !full.equals(shown)) {
            themedTip = themedTip.isEmpty() ? full : themedTip + " " + full;
        }
    }
    public int nameX() {
        // Uses column edge for second column, else inset.
        return paintColumn == 1 ? rowLeft(1) + 12 : geometryNameX;
    }
    public int chevronRoom(AeroSurface s) {
        Object face = s.faceKey();
        if (chevronFace != face || chevronRevision != localRevision) {
            chevronLeftWidth = s.textWidth("<");
            chevronRightWidth = s.textWidth(">");
            chevronFace = face;
            chevronRevision = localRevision;
        }
        lastChevronRight = chevronRightWidth;
        return 4 + Math.max(chevronLeftWidth, chevronRightWidth);
    }
    public int enumRoom() {
        return paintColumn < 0 ? geometryEnumRoom
                : Math.max(CONTROL_W, rowRight() - nameX() - NAME_MIN - 2 * GUTTER);
    }
    public int enumWidth(AeroSurface s, Entry e) {
        if (themed() && e != null && !e.isHeader() && paintColumn < 0) {
            int prevCol = paintColumn;
            boolean prevGrid = paintGrid;
            paintColumn = e.column;
            paintGrid = e.grid;
            try {
                return enumWidthCached(s, e, chevronRoom(s));
            } finally {
                paintColumn = prevCol;
                paintGrid = prevGrid;
            }
        }
        return enumWidthCached(s, e, chevronRoom(s));
    }
    private int enumWidthCached(AeroSurface s, Entry e, int chevronRoom) {
        int widest = 0;
        if (e != null && e.option instanceof Opt.Cycle<?> cycle) {
            long revision = cycle.labelRevision();
            Object face = s.faceKey();
            EnumLabelWidth cached = enumLabelWidths.get(e.option);
            if (cached == null || cached.revision() != revision || cached.face() != face) {
                for (int i = 0; i < cycle.count(); i++) {
                    widest = Math.max(widest, s.textWidth(plain(cycle.labelAt(i))));
                }
                enumLabelWidths.put(e.option, new EnumLabelWidth(revision, face, widest));
            } else {
                widest = cached.width();
            }
        }
        int want = e != null && e.option instanceof Opt.Cycle<?> ? widest + chevronRoom * 2
                : CONTROL_W;
        int room = enumRoom();
        if (paintColumn >= 0 && e != null && e.option != null) {
            room = Math.max(CONTROL_W, themedEnumLimit(s, e));
        }
        int width = Math.max(CONTROL_W, Math.min(room, want));
        if (e != null && e.kind == Kind.ENUM) {
            Integer cached = enumWidths.get(e.option);
            if (cached == null || cached.intValue() != width) {
                enumWidths.put(e.option, Integer.valueOf(width));
            }
        }
        return width;
    }
    public int enumX(AeroSurface s, Entry e) {
        if (themed() && e != null && !e.isHeader() && paintColumn < 0) {
            int prevCol = paintColumn;
            boolean prevGrid = paintGrid;
            paintColumn = e.column;
            paintGrid = e.grid;
            try {
                return enumLeft(enumWidth(s, e));
            } finally {
                paintColumn = prevCol;
                paintGrid = prevGrid;
            }
        }
        return enumLeft(enumWidth(s, e));
    }
    private int enumLeft(int width) {
        return rowRight() - GUTTER - width;
    }
    public int valueRoom() {
        return paintColumn < 0 ? geometryValueRoom : Math.max(0, valueRight() - nameX() - NAME_MIN - GUTTER);
    }
    private Fitted valueInColumn(AeroSurface s, Entry e, String value) {
        int room = Math.max(valueRoom(),
                valueRight() - nameX() - s.textWidth(e.name) - 2 * GUTTER);
        return fitMeasured(s, value, room);
    }
    private String fitName(AeroSurface s, Entry e, int room) {
        prepareCaches();
        Object face = s.faceKey();
        FitMemo memo = e.nameFit;
        if (memo == null) {
            memo = new FitMemo();
            e.nameFit = memo;
        } else if (memo.holds(e.name, room, face, cacheEntriesRevision)) {
            return memo.shown;
        }
        return memo.keep(e.name, room, face, cacheEntriesRevision, fit(s, e.name, room));
    }
    public String fit(AeroSurface s, String text, int room) {
        return fitMeasured(s, text, room).text();
    }
    private static final class Fitted {
        final String text;
        final int width;
        Fitted(String text, int width) {
            this.text = text;
            this.width = width;
        }
        public String text() { return text; }
        public int width() { return width; }
    }
    private Fitted fitMeasured(AeroSurface s, String text, int room) {
        prepareCaches();
        FitKey key = new FitKey(text, room);
        Fitted cached = fittedText.get(key);
        if (cached != null) {
            return cached;
        }
        Fitted fitted = fitMeasuredUncached(s, text, room);
        if (fittedText.size() >= FIT_CACHE_MAX) {
            fittedText.clear();
        }
        fittedText.put(key, fitted);
        return fitted;
    }
    private Fitted fitMeasuredUncached(AeroSurface s, String text, int room) {
        if (text == null || text.isEmpty() || room <= 0) {
            return new Fitted("", 0);
        }
        int width = s.textWidth(text);
        if (width <= room) {
            return new Fitted(text, width);
        }
        return switch (shaveRoute(text)) {
            case 1 -> shaveLinear(s, text, room);
            case 2 -> shaveCodePointSearch(s, text, room);
            default -> shaveSearch(s, text, room);
        };
    }
    private static int shaveRoute(String text) {
        boolean surrogate = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\u00A7') {
                return 1;
            }
            if (Character.isSurrogate(c)) {
                surrogate = true;
            }
        }
        return surrogate ? 2 : 0;
    }
    private Fitted shaveLinear(AeroSurface s, String text, int room) {
        return shave(s, text, room, CUT);
    }
    private Fitted shave(AeroSurface s, String kept, int room, String mark) {
        String candidate = kept.isEmpty() ? "" : kept + mark;
        int width = kept.isEmpty() ? 0 : s.textWidth(candidate);
        while (!kept.isEmpty() && width > room) {
            kept = kept.substring(0, formatUnitStart(kept));
            candidate = kept.isEmpty() ? "" : kept + mark;
            width = kept.isEmpty() ? 0 : s.textWidth(candidate);
        }
        return hasVisibleText(kept, kept.length()) ? new Fitted(candidate, width) : new Fitted("", 0);
    }
    private static boolean hasVisibleText(String text, int end) {
        for (int at = 0; at < end; at++) {
            char c = text.charAt(at);
            if (c == '\u00A7') {
                if (at + 1 < end) {
                    at++;
                }
            } else if (!Character.isWhitespace(c)) {
                return true;
            }
        }
        return false;
    }
    private Fitted shaveCodePointSearch(AeroSurface s, String text, int room) {
        int low = 0;
        int high = text.codePointCount(0, text.length());
        String candidate = "";
        int width = 0;
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            String attempt = text.substring(0, text.offsetByCodePoints(0, mid)) + CUT;
            int attemptWidth = s.textWidth(attempt);
            if (attemptWidth <= room) {
                low = mid;
                candidate = attempt;
                width = attemptWidth;
            } else {
                high = mid - 1;
            }
        }
        return candidate.isEmpty() || !hasVisibleText(candidate, candidate.length() - CUT.length())
                ? new Fitted("", 0) : new Fitted(candidate, width);
    }
    private Fitted shaveSearch(AeroSurface s, String text, int room) {
        int length = text.length();
        int failing = length;
        int step = 1;
        int n = length - step;
        String fitCandidate = "";
        int fitWidth = 0;
        while (n > 0) {
            String candidate = text.substring(0, n) + CUT;
            int candidateWidth = s.textWidth(candidate);
            if (candidateWidth <= room) {
                fitCandidate = candidate;
                fitWidth = candidateWidth;
                break;
            }
            failing = n;
            step *= 2;
            n = length - step;
        }
        int low = fitCandidate.isEmpty() ? 0 : n;
        int high = failing;
        while (high - low > 1) {
            int mid = (low + high) >>> 1;
            String candidate = text.substring(0, mid) + CUT;
            int candidateWidth = s.textWidth(candidate);
            if (candidateWidth <= room) {
                low = mid;
                fitCandidate = candidate;
                fitWidth = candidateWidth;
            } else {
                high = mid;
            }
        }
        return fitCandidate.isEmpty() || !hasVisibleText(fitCandidate, fitCandidate.length() - CUT.length())
                ? new Fitted("", 0) : new Fitted(fitCandidate, fitWidth);
    }
    public int searchX() {
        return geometrySearchX;
    }
    public int searchRight() {
        return geometrySearchRight;
    }
    public int searchTop() {
        if (specialSearch != null) {
            return specialSearch.y();
        }
        return themed() ? MARGIN + THEME_BANNER_H + THEME_CHROME_GAP : MARGIN;
    }
    private int searchHeight() {
        return specialSearch != null ? specialSearch.h() : HEADER_H - 4;
    }
    public int pageRows() {
        if (specialTabs != null) {
            return tabRowsFrom(tabsRowBase());
        }
        int room = listBottom() - listTop() - 8;
        if (room < PAGE_ROW_H) {
            return 0;
        }
        return Math.min(tabSlots.length, (room - PAGE_ROW_H) / PAGE_ROW_PITCH + 1);
    }
    public int pageTop(int rows) {
        sync();
        if (rows <= 0 || tabSlots.length <= rows) {
            return 0;
        }
        return Math.max(0, Math.min(tabSlots.length - rows, slotOfPage(current) - rows / 2));
    }
    private int slotOfPage(int page) {
        if (page >= 0 && page < pageSlots.length) {
            return pageSlots[page];
        }
        for (int at = 0; at < tabSlots.length; at++) {
            if (tabSlots[at] == page) {
                return at;
            }
        }
        return 0;
    }
    private String modOf(int page) {
        return page < 0 || page >= pages.size() ? null : pages.get(page).mod();
    }
    // Mod id first, then page title, else first page.
    public static int jumpTarget(List<String> modIds, List<OptPage> pages, String modId,
            String pageTitle) {
        if (modId != null) {
            for (int at = 0; at < modIds.size(); at++) {
                if (modId.equals(modIds.get(at))) {
                    return at;
                }
            }
        }
        if (pageTitle != null) {
            for (int at = 0; at < pages.size(); at++) {
                if (pageTitle.equalsIgnoreCase(plain(pages.get(at).name()))) {
                    return at;
                }
            }
        }
        return 0;
    }
    // Mod / Page for the page in view.
    public String breadcrumb() {
        sync();
        String mod = modOf(current);
        String page = current >= 0 && current < pages.size() ? plain(pages.get(current).name()) : "";
        if (page.isEmpty()) {
            return title;
        }
        return (mod == null ? title : mod) + " / " + page;
    }
    // Plain-English summary for a sidebar tab.
    public String tabInfo(int page) {
        if (page < 0 || page >= pages.size()) {
            return "";
        }
        OptPage tab = pages.get(page);
        String summary = tab.tipKey() == null ? ""
                : plain(net.minecraft.network.chat.Component.translatableWithFallback(
                        tab.tipKey(), ""));
        if (summary.isEmpty()) {
            OptPage.Group first = tab.groups().get(0);
            summary = first.description() == null ? "" : plain(first.description());
        }
        String lead = (modOf(page) == null ? title : modOf(page)) + " / " + plain(tab.name());
        return summary.isEmpty() ? lead : lead + ": " + summary;
    }
    private int pageRowTop(int slot) {
        return listTop() + tabsRowBase() + slot * PAGE_ROW_PITCH;
    }
    public int listOrigin() {
        sync();
        int slide = Math.round((1.0f - easeOut(pagePhase)) * 7.0f);
        if (specialSettings != null) {
            return settingsListBase() - scroll + slide;
        }
        return contentTop() + 3 - scroll + slide;
    }
    private int settingsListBase() {
        return contentTop() + Math.max(3, settingsInset[2] - 9);
    }
    private int settingsClipLeft() {
        return geometryContentX + Math.max(2, settingsInset[0]);
    }
    private int settingsClipRight() {
        return geometryContentRight - Math.max(2, settingsInset[1]);
    }
    int settingsClipTop() {
        return contentTop() + Math.max(2, settingsInset[2]);
    }
    int settingsClipBottom() {
        return geometryContentBottom - Math.max(2, settingsInset[3]);
    }
    private int tabRowsFrom(int base) {
        int room = specialTabs.h() - Math.max(4, tabsInset[3]) - base;
        return room < PAGE_ROW_H ? 0 : Math.min(tabSlots.length, (room - PAGE_ROW_H) / PAGE_ROW_PITCH + 1);
    }
    private int tabsRowBase() {
        if (specialTabs == null) {
            return 4;
        }
        // Computes top y offset for sidebar tab rows.
        int high = Math.max(4, tabsInset[2] - 4);
        boolean headerStaysOnTop = tabSlots.length > 0 && tabSlots[0] < 0 && tabRowsFrom(high) >= tabSlots.length;
        return headerStaysOnTop ? high : Math.max(4, tabsInset[2]);
    }
    public int rowTop(Entry e) {
        sync();
        return listOrigin() + e.y;
    }
    private BlendedPalette activePalette() {
        return themeSession != null ? themeSession.activePalette() : DEFAULT_PALETTE;
    }
    private BlendedPalette paletteForSection(int section) {
        if (themeSession == null) {
            return DEFAULT_PALETTE;
        }
        return section < 0 ? themeSession.activePalette() : themeSession.pagePalette(section);
    }
    public void paintThemed(AeroSurface aeroSurface, int mouseX, int mouseY, long nowNanos) {
        if (!themed()) {
            return;
        }
        sync();
        long revision = currentRevision();
        themeSession.frameBounds(width, height, contentTop(), contentBottom());
        themeSession.stepFrame(themeSession.frameSeconds(nowNanos), viewHeight(), FOCUS_LEAD_ROWS * ROW_H,
                mouseX, mouseY, inside(mouseX, mouseY, 0, 0, width, height));
        if (!draggingSlider && !draggingBar && themeSession.specialLayout() != (specialSettings != null)) {
            noteChange();
            geometry();
            layoutControls();
            syncThemeSpans();
            themeSession.frameBounds(width, height, contentTop(), contentBottom());
        }
        syncThemedScroll();
        ThemedFrames session = themeSession instanceof ThemedFrames found ? found : null;
        boolean live = session != null && session.underlayLive();
        StoredFrame stored = themedFrame;
        if (live && stored != null && stored.live && session.frameRevision() >= 0L) {
            // Live backdrop and toy paint first, then the chrome replays.
            themeSession.paintBackdropAndCenterpiece(width, height);
            if (storedMatches(stored, session, revision, mouseX, mouseY, aeroSurface)) {
                session.replayFrame(stored.log, aeroSurface);
                lastNanos = nowNanos;
                return;
            }
            themedFrame = null;
            paintThemedMiss(aeroSurface, session, true, true, revision, mouseX, mouseY, nowNanos);
            return;
        }
        if (!live && session != null && stored != null && !stored.live
                && storedMatches(stored, session, revision, mouseX, mouseY, aeroSurface)) {
            session.replayFrame(stored.log, aeroSurface);
            lastNanos = nowNanos;
            return;
        }
        themedFrame = null;
        paintThemedMiss(aeroSurface, session, live, false, revision, mouseX, mouseY, nowNanos);
    }
    private boolean storedMatches(StoredFrame stored, ThemedFrames session, long revision, int mouseX,
            int mouseY, AeroSurface aeroSurface) {
        long themeRevision = session.frameRevision();
        return themeRevision >= 0L && stored.revision == revision && stored.themeRevision == themeRevision
                && stored.width == width && stored.height == height && stored.face == aeroSurface.faceKey()
                && stored.hover == hoverKey(stored.hover, mouseX, mouseY, stored.tipShown, stored.edges);
    }
    // Returns held itself when every field still matches.
    private HoverKey hoverKey(HoverKey held, int mouseX, int mouseY, boolean tipShown, int[] edges) {
        Entry row = entryUnderPointer(mouseX, mouseY);
        int zones = 0;
        zones |= inside(mouseX, mouseY, searchX(), searchTop(), searchRight() - searchX(), searchHeight()) ? 1 : 0;
        zones |= overBar(mouseX, mouseY, scrollTrackTop(), scrollTrackHeight()) ? 2 : 0;
        zones |= inside(mouseX, mouseY, menuX() + MARGIN, MARGIN, menuW() - 2 * MARGIN, THEME_BANNER_H) ? 4 : 0;
        // The lit banner corner needs its own bit.
        zones |= inside(mouseX, mouseY, menuX() + menuW() - MARGIN - ThemeHost.BANNER_PEEK_ZONE, MARGIN,
                ThemeHost.BANNER_PEEK_ZONE, THEME_BANNER_H) ? 128 : 0;
        int buttonWidth = themedButtonWidth();
        int buttonX = themedButtonX(0);
        int buttonY = footerButtonY();
        for (int button = 0; button < 4; button++) {
            zones |= inside(mouseX, mouseY, buttonX, buttonY, buttonWidth, FOOTER_BTN_H) ? 8 << button : 0;
            buttonX += buttonWidth + THEME_CHROME_GAP;
        }
        boolean exact = tipShown || (row != null && edges == null);
        int keyX = exact ? mouseX : row == null ? 0 : edgeBits(edges, mouseX, mouseY);
        int page = pageAt(mouseX, mouseY);
        int keyY = exact ? mouseY : 0;
        if (held != null && Objects.equals(held.row(), row) && held.page() == page && held.zones() == zones
                && held.mouseX() == keyX && held.mouseY() == keyY) {
            return held;
        }
        return new HoverKey(row, page, zones, keyX, keyY);
    }

    private int edgeBits(int[] edges, int mouseX, int mouseY) {
        int bits = 0;
        for (int i = 0; i * 4 < edges.length; i++) {
            bits |= inside(mouseX, mouseY, edges[i * 4], edges[i * 4 + 1], edges[i * 4 + 2],
                    edges[i * 4 + 3]) ? 1 << i : 0;
        }
        return bits;
    }
    private void paintThemedMiss(AeroSurface aeroSurface, ThemedFrames session, boolean live,
            boolean underlayDrawn, long revision, int mouseX, int mouseY, long nowNanos) {
        FrameLog log = null;
        AeroSurface target = aeroSurface;
        boolean recording = false;
        refusalCacheActive = true;
        refusalCached = false;
        try {
            advance(nowNanos, mouseX, mouseY);
            themedTip = "";
            hoverRectCount = 0;
            // Record only at rest: a moving frame is never stored.
            boolean cacheable = session != null && session.frameRevision() >= 0L
                    && aeroSurface instanceof AeroSurface.Backdrop && atRest();
            if (cacheable && !live) {
                log = freshLog();
                target = new RecordingBackdrop((AeroSurface.Backdrop) aeroSurface, log);
                session.beginFrameLog(log);
                recording = true;
            }
            if (!underlayDrawn) {
                themeSession.paintBackdropAndCenterpiece(width, height);
            }
            if (cacheable && live) {
                log = freshLog();
                target = new RecordingBackdrop((AeroSurface.Backdrop) aeroSurface, log);
                session.beginFrameLog(log);
                recording = true;
            }
            if (specialSearch != null) {
                int crumbX = specialTabs.x() + 6;
                themeSession.text(fitCrumb(target, specialSearch.x() - 4 - crumbX), crumbX,
                        specialSearch.y() + (specialSearch.h() - themeSession.lineHeight()) / 2 + 1,
                        themeSession.activePalette().textPrimary, true);
            } else {
                themeSession.paintBanner(menuX() + MARGIN, MARGIN, menuW() - 2 * MARGIN,
                        THEME_BANNER_H, breadcrumb(), mouseX, mouseY);
            }
            paintThemedBody(target, mouseX, mouseY);
            paintThemedFooter(target, mouseX, mouseY);
            paintSpecialFrames();
            paintThemedTip(target, mouseX, mouseY);
            long drawnRevision = session == null ? -1L : session.frameRevision();
            if (log != null && drawnRevision >= 0L && atRest() && log.complete()) {
                boolean tipShown = !themedTip.isEmpty();
                int[] edges = hoverRectCount > HOVER_RECTS_MAX ? null
                        : Arrays.copyOf(hoverRects, hoverRectCount * 4);
                themedFrame = new StoredFrame(log, currentRevision(),
                        hoverKey(null, mouseX, mouseY, tipShown, edges), tipShown, live, width, height,
                        aeroSurface.faceKey(), drawnRevision);
                themedFrame.edges = edges;
            }
        } finally {
            if (recording) {
                session.endFrameLog();
            }
            refusalCacheActive = false;
        }
    }
    // Two reused logs: never write the stored one.
    private FrameLog freshLog() {
        FrameLog held = themedFrame == null ? null : themedFrame.log;
        if (logA == null) {
            logA = new FrameLog();
        }
        FrameLog pick = logA;
        if (held == logA) {
            if (logB == null) {
                logB = new FrameLog();
            }
            pick = logB;
        }
        pick.reset();
        return pick;
    }
    private boolean atRest() {
        if (pagePhase < 1.0f || draggingSlider || draggingBar || hasCenterpieceCapture()) {
            return false;
        }
        // Invariant: each row with hover above zero is listed.
        if (hovered != null && hovered.hover != 1.0f) {
            return false;
        }
        for (int i = 0; i < hoverEntries.size(); i++) {
            if (hoverEntries.get(i) != hovered) {
                return false;
            }
        }
        for (int page = 0; page < pageHover.length; page++) {
            float target = page == hoveredPage ? 1.0f : 0.0f;
            if (pageHover[page] != target) {
                return false;
            }
        }
        return true;
    }
    // A long title stops short of the search box.
    private String fitCrumb(AeroSurface s, int room) {
        String full = breadcrumb();
        Object face = s.faceKey();
        return crumbFit.holds(full, room, face, 0L) ? crumbFit.shown
                : crumbFit.keep(full, room, face, 0L, fit(s, full, room));
    }

    private void paintSpecialFrames() {
        if (specialSettings != null) {
            themeSession.paintFrame(specialTabs.x(), specialTabs.y(), specialTabs.w(), specialTabs.h(),
                    specialCorner(SPECIAL_CORNER_PANEL, specialTabs));
            themeSession.paintFrame(specialSettings.x(), specialSettings.y(), specialSettings.w(),
                    specialSettings.h(), specialCorner(SPECIAL_CORNER_PANEL, specialSettings));
            themeSession.paintFrame(specialFooter.x(), specialFooter.y(), specialFooter.w(), specialFooter.h(),
                    specialCorner(SPECIAL_CORNER_FOOTER, specialFooter));
        }
    }
    private double specialScale() {
        return specialSettings.w() / (double) SpecialWood.SETTINGS_SOURCE.w();
    }
    private int specialCorner(int designSize, SpecialWood.Region region) {
        int half = Math.max(1, Math.min(region.w(), region.h()) / 2);
        return Math.clamp(Math.round(designSize * specialScale()), 1, half);
    }
    private void paintGlass(int x, int y, int w, int h) {
        if (specialSettings == null) {
            themeSession.paintInfoPanel(x, y, w, h);
            return;
        }
        int inset = Math.max(1, (int) Math.round(SPECIAL_GLASS_INSET * specialScale()));
        themeSession.paintGlassPanel(x + inset, y + inset, w - 2 * inset, h - 2 * inset);
    }
    private void paintThemedTip(AeroSurface s, int mouseX, int mouseY) {
        if (themedTip.isEmpty()) {
            return;
        }
        String tip = fit(s, themedTip, width - 12);
        if (tip.isEmpty()) {
            return;
        }
        int w = themeSession.textWidth(tip) + 8;
        int h = themeSession.lineHeight() + 6;
        int x = Math.max(2, Math.min(mouseX + 10, width - w - 2));
        int y = Math.max(2, Math.min(mouseY + 12, height - h - 2));
        themeSession.paintInfoPanel(x, y, w, h);
        themeSession.text(tip, x + 4, y + 3, themeSession.activePalette().textPrimary, false);
    }
    private void syncThemeSpans() {
        if (themed()) {
            themeSession.syncSpans(sectionY, sectionEnd, pages.size());
            themeSession.scrollPhysics().configureBounds(maxScroll());
        }
    }
    private void syncThemedScroll() {
        scroll = clampOffset((int) Math.round(themeSession.scrollPhysics().displayScrollPx()), maxScroll());
        if (pinnedPage >= 0 && !sectionShown(pinnedPage)) {
            pinnedPage = -1;
        }
        int seen = current;
        current = pinnedPage >= 0 ? pinnedPage : sectionAt(scroll);
        if (current != seen) {
            noteChange();
        }
    }
    private void paintThemedBody(AeroSurface s, int mouseX, int mouseY) {
        paintHeader(s, mouseX, mouseY);
        paintPageList(s);
        int x = contentX();
        int y = contentTop();
        int w = contentRight() - x;
        int bottom = contentBottom();
        BlendedPalette active = activePalette();
        paintGlass(x, y, w, bottom - y);
        int clipLeft = specialSettings != null ? settingsClipLeft() : x + 2;
        int clipRight = specialSettings != null ? settingsClipRight() : x + w - 2;
        int clipTop = specialSettings != null ? settingsClipTop() : y + 2;
        int clipBottom = specialSettings != null ? settingsClipBottom() : bottom - 2;
        themeSession.clip(clipLeft, clipTop, clipRight, clipBottom);
        int lineH = themeSession.lineHeight();
        try {
            if (entries.isEmpty()) {
                int emptyX = x + (specialSettings != null ? Math.max(12, settingsInset[0]) : 12);
                int emptyY = y + (specialSettings != null ? Math.max(12, settingsInset[2]) : 12);
                if (emptyY + lineH <= clipBottom) {
                    themeSession.text(emptyMessage, emptyX, emptyY, active.textSecondary, false);
                }
            }
            int origin = listOrigin();
            int loopTop = specialSettings != null ? clipTop : y;
            int loopBottom = specialSettings != null ? clipBottom : bottom;
            int first = firstEntryReaching(loopTop - origin, true);
            for (int i = first; i < rows.length && origin + rows[i].y < loopBottom; i++) {
                Entry e = rows[i];
                int top = origin + e.y;
                BlendedPalette colours = paletteForSection(e.section);
                if (e.isHeader()) {
                    int textY = top + (Math.min(e.h, SECTION_H) - lineH) / 2;
                    int width = Math.max(0, rowRight() - x - 2 * GUTTER);
                    String name = upperHeader(e.header);
                    int lineX = x + (specialSettings != null ? Math.max(GUTTER, settingsInset[0]) : GUTTER);
                    themeSession.paintSectionDivider(name, lineX, textY,
                            Math.max(0, width - (lineX - x - GUTTER)), colours);
                    if (e.section < 0) {
                        int hintLeft = x + (specialSettings != null
                                ? Math.max(GUTTER, settingsInset[0]) : GUTTER);
                        int hintWidth = Math.max(0, rowRight() - GUTTER - hintLeft);
                        List<String> hint = resetHintLines(s, hintWidth);
                        int hintY = top + SECTION_H;
                        for (int line = 0; line < hint.size(); line++) {
                            themeSession.text(hint.get(line), hintLeft, hintY,
                                    colours.textSecondary, false);
                            hintY += lineH;
                        }
                    }
                } else {
                    paintThemedRow(s, e, top);
                }
            }
        } finally {
            themeSession.unclip();
        }
        paintScrollbar(s, mouseX, mouseY);
    }
    private void paintThemedRow(AeroSurface s, Entry e, int y) {
        paintColumn = e.column;
        paintGrid = e.grid;
        try {
            paintRow(s, e, rowLeft(e.column), y);
        } finally {
            paintColumn = -1;
            paintGrid = false;
        }
    }
    private void paintThemedFooter(AeroSurface s, int mouseX, int mouseY) {
        BlendedPalette colours = themeSession.activePalette();
        int x = footerX();
        int w = footerW();
        int y = footerY();
        int buttonWidth = themedButtonWidth();
        paintGlass(x, y, w, footerHeight());
        int lineH = s.lineHeight();
        int infoX = specialFooter != null ? x + Math.max(5, footerInset[0]) : x + 5;
        int infoY = specialFooter != null ? y + Math.max(4, footerInset[2]) : y + 4;
        int infoRight = specialFooter != null ? x + w - Math.max(5, footerInset[1]) : x + w - 5;
        int infoWidth = Math.max(0, infoRight - infoX);
        int hintX = specialFooter != null ? x + Math.max(5, footerInset[0]) : x + 5;
        int hintY = footerButtonY() + (FOOTER_BTN_H - lineH) / 2;
        if (specialFooter != null) {
            hintY = Math.min(hintY, y + footerHeight() - Math.max(2, footerInset[3]) - lineH);
        }
        String hint = hintLine(s, labels().keyHint(), themedButtonX(0) - THEME_CHROME_GAP - hintX);
        // Bounds help text above the hint and buttons.
        int helpBottom = hint.isEmpty() ? footerButtonY() : Math.min(footerButtonY(), hintY);
        int lines = specialFooter != null ? Math.max(1, (helpBottom - infoY) / lineH)
                : Math.max(1, (footerHeight() - FOOTER_BTN_H - 10) / lineH);
        themeSession.clip(infoX, infoY, infoRight, infoY + lines * lineH);
        try {
            for (String line : footerLines(s, themedFooterInfo(), infoWidth, lines)) {
                themeSession.text(line, infoX, infoY, colours.textSecondary, false);
                infoY += lineH;
            }
        } finally {
            themeSession.unclip();
        }
        if (!hint.isEmpty()) {
            themeSession.text(hint, hintX, hintY, colours.textMuted, false);
        }
        Labels words = labels();
        paintThemedButton(words.reset(), themedButtonX(0), buttonWidth, mouseX, mouseY, false, false);
        paintThemedButton(words.cancel(), themedButtonX(1), buttonWidth,
                mouseX, mouseY, false, false);
        int edits = countThemedEdits();
        if (themedApplyEdits != edits) {
            themedApplyEdits = edits;
            themedApplyLabel = edits == 0 ? words.apply() : words.applyLead() + edits + words.applyTail();
        }
        paintThemedButton(themedApplyLabel, themedButtonX(2), buttonWidth,
                mouseX, mouseY, edits > 0, false);
        paintThemedButton(words.done(), themedButtonX(3), buttonWidth,
                mouseX, mouseY, false, false);
    }
    private String themedFooterInfo() {
        if (editingOption != null) {
            String refused = refusalFor(editingOption, editing);
            if (refused != null) {
                footerBody = refused;
                return refused;
            }
        }
        if (hovered == null && hoveredPage >= 0) {
            footerBody = tabInfo(hoveredPage);
            return footerBody;
        }
        Entry described = hovered == null ? focused : hovered;
        if (described == null) {
            footerBody = themedEngagedLabel;
            return themedEngagedLabel;
        }
        Opt option = described.option;
        if (described != themedDescribed) {
            themedDescribed = described;
            String description = option == null ? plain(described.group.description())
                    : plain(option.description());
            themedDescription = option == null && description.isEmpty()
                    ? described.header : description;
        }
        footerBody = themedDescription;
        return themedDescription;
    }
    private int countThemedEdits() {
        prepareCaches();
        long revision = currentRevision();
        if (editCountRevision == revision) {
            return editCount;
        }
        int edits = 0;
        for (int p = 0; p < pages.size(); p++) {
            List<OptPage.Group> groups = pages.get(p).groups();
            for (int g = 0; g < groups.size(); g++) {
                List<Opt> options = groups.get(g).options();
                for (int i = 0; i < options.size(); i++) {
                    if (options.get(i).edited()) {
                        edits++;
                    }
                }
            }
        }
        editCount = edits;
        editCountRevision = revision;
        return edits;
    }
    private void paintThemedButton(String label, int x, int width, int mouseX, int mouseY,
            boolean accent, boolean selected) {
        int y = footerButtonY();
        BlendedPalette colours = themeSession.activePalette();
        themeSession.paintActiveControl(x, y, width, FOOTER_BTN_H,
                inside(mouseX, mouseY, x, y, width, FOOTER_BTN_H), false, accent);
        themeSession.clip(x, y, x + width, y + FOOTER_BTN_H);
        try {
            String shown = footerLabelFor(label, width);
            themeSession.text(shown, x + (width - themeSession.textWidth(shown)) / 2,
                    y + (FOOTER_BTN_H - themeSession.lineHeight()) / 2,
                    selected ? colours.accentBright : colours.textPrimary, false);
        } finally {
            themeSession.unclip();
        }
    }
    private String footerLabelFor(String label, int width) {
        String shown = label;
        int space = shown.lastIndexOf(' ');
        while (space > 0 && themeSession.textWidth(shown) > width) {
            shown = shown.substring(0, space);
            space = shown.lastIndexOf(' ');
        }
        return shown;
    }
    private int themedSlots() {
        return THEME_FOOTER_BUTTONS;
    }
    private int themedButtonWidth() {
        int room = footerW() - (themedSlots() - 1) * THEME_CHROME_GAP;
        return Math.clamp(room / themedSlots(), 1, FOOTER_BTN_W);
    }
    private int themedButtonX(int slot) {
        int buttonWidth = themedButtonWidth();
        int totalWidth = themedSlots() * buttonWidth + (themedSlots() - 1) * THEME_CHROME_GAP;
        return footerX() + (footerW() - totalWidth) / 2 + slot * (buttonWidth + THEME_CHROME_GAP);
    }
    private boolean clickThemedFooter(int mx, int my) {
        int y = footerButtonY();
        int buttonWidth = themedButtonWidth();
        if (inside(mx, my, themedButtonX(0), y, buttonWidth, FOOTER_BTN_H)) {
            commitEditing();
            focused = null;
            searchFocused = false;
            focusZone = 1;
            setQuery("");
            sync();
            pinnedPage = -1;
            if (themed()) {
                themeSession.scrollPhysics().jumpTo(0.0);
            } else {
                scroll = 0;
            }
            return true;
        }
        if (inside(mx, my, themedButtonX(1), y, buttonWidth, FOOTER_BTN_H)) {
            if (themed()) {
                themeSession.playCancel();
            } else {
                pressAction.run();
            }
            cancelAction.run();
            return true;
        }
        boolean apply = inside(mx, my, themedButtonX(2), y, buttonWidth, FOOTER_BTN_H);
        boolean done = inside(mx, my, themedButtonX(3), y, buttonWidth, FOOTER_BTN_H);
        if (apply || done) {
            commitEditing();
            if (themed()) {
                themeSession.playApply();
            } else {
                pressAction.run();
            }
            if (apply) {
                applyAction.run();
            } else {
                doneAction.run();
            }
        }
        return apply || done;
    }
    private boolean overThemedChrome(int mx, int my) {
        if (specialSettings != null) {
            return specialSearch.contains(mx, my) || specialTabs.contains(mx, my)
                    || specialSettings.contains(mx, my) || specialFooter.contains(mx, my);
        }
        return inside(mx, my, menuX() + MARGIN, MARGIN, menuW() - 2 * MARGIN, contentTop() - MARGIN)
                || inside(mx, my, menuX() + MARGIN, contentTop(), LIST_W, contentBottom() - contentTop())
                || inside(mx, my, contentX(), contentTop(), contentRight() - contentX(), contentBottom() - contentTop())
                || inside(mx, my, menuX() + MARGIN, height - MARGIN - footerHeight(),
                        menuW() - 2 * MARGIN, footerHeight());
    }
    private void advance(long nowNanos, int mouseX, int mouseY) {
        pointerX = mouseX;
        pointerY = mouseY;
        long delta = lastNanos == 0 ? 16_000_000L : Math.max(0, nowNanos - lastNanos);
        lastNanos = nowNanos;
        float hoverStep = (float) delta / HOVER_NANOS;
        float pageStep = (float) delta / PAGE_NANOS;
        if (pagePhase < 1.0f) {
            pagePhase = clamp01(pagePhase + pageStep);
        }
        Opt previousHover = hovered == null ? null : hovered.option;
        int previousPage = hoveredPage;
        boolean blockHeld = hasCenterpieceCapture();
        Entry underPointer = blockHeld ? null : entryUnderPointer(mouseX, mouseY);
        hovered = underPointer != null && !underPointer.isHeader() ? underPointer
                : underPointer != null && !underPointer.isSection() ? underPointer : null;
        hoveredPage = blockHeld ? -1 : pageAt(mouseX, mouseY);
        Opt hoveredOption = hovered == null ? null : hovered.option;
        if (themed() && ((hoveredOption != null && hoveredOption != previousHover)
                || (hoveredPage >= 0 && hoveredPage != previousPage))) {
            themeSession.playHover();
        }
        if (hovered != null && hovered.option != null) {
            float was = hovered.hover;
            hovered.hover = approach(was, 1.0f, hoverStep);
            if (hovered.hover != was) {
                rememberHover(hovered);
            }
        }
        hoverNext.clear();
        if (hovered != null && hovered.hover != 0.0f) {
            hoverNext.add(hovered);
        }
        for (int i = 0; i < hoverEntries.size(); i++) {
            Entry e = hoverEntries.get(i);
            if (e == hovered) {
                continue;
            }
            float target = 0.0f;
            float was = e.hover;
            e.hover = approach(was, target, hoverStep);
            if (e.option != null && e.hover != was) {
                rememberHover(e);
            }
            if (e.hover != 0.0f) {
                hoverNext.add(e);
            }
        }
        List<Entry> swapped = hoverEntries;
        hoverEntries = hoverNext;
        hoverNext = swapped;
        hoverNext.clear();
        for (int i = 0; i < pageHover.length; i++) {
            pageHover[i] = approach(pageHover[i], i == hoveredPage ? 1.0f : 0.0f, hoverStep);
        }
    }
    private static float approach(float current, float target, float step) {
        if (current < target) {
            return Math.min(target, current + step);
        }
        return Math.max(target, current - step);
    }
    private void rememberHover(Entry e) {
        Hover hover = hovers.get(e.option);
        if (hover == null) {
            hovers.put(e.option, new Hover(e.hover));
        } else {
            hover.value = e.hover;
        }
    }
    private void paintHeader(AeroSurface s, int mouseX, int mouseY) {
        int y = searchTop();
        int h = searchHeight();
        int sx = searchX();
        int sw = searchRight() - sx;
        boolean over = inside(mouseX, mouseY, sx, y, sw, h);
        themeSession.paintActiveControl(sx, y, sw, h, searchFocused || over, false, false);
        BlendedPalette active = activePalette();
        if (searchFocused || over) {
            innerGlow(s, sx, y, sw, h, searchFocused ? 1.0f : 0.45f, active.controlSheenHover);
        }
        String shown = query.isEmpty() ? labels().searchHint() : query;
        int colour = query.isEmpty() ? active.textMuted : active.textPrimary;
        int queryWidth = searchFocused ? caretWidth(s, query, query.length()) : 0;
        int shift = searchFocused ? followCaret(queryWidth, 0, true, sx + 6, sx + sw - 2) : 0;
        s.clip(sx + 2, y, sx + sw - 2, y + h);
        try {
            s.text(shown, sx + 6 - shift, y + (h - s.lineHeight()) / 2 + 1, colour, false);
            if (searchFocused) {
                int cx = sx + 6 + queryWidth - shift;
                s.fill(cx, y + 3, cx + 1, y + h - 3, active.accentPrimary);
            }
        } finally {
            s.unclip();
        }
    }
    private void paintPageList(AeroSurface s) {
        int x = listX();
        int y = listTop();
        int h = listBottom() - y;
        int listW = listW();
        int lineH = s.lineHeight();
        paintGlass(x, y, listW, h);
        BlendedPalette activePalette = activePalette();
        boolean special = specialTabs != null;
        int clipLeft = special ? x + tabsInset[0] : x;
        int clipRight = special ? x + listW - tabsInset[1] : x + listW;
        int clipTop = special ? y + tabsInset[2] : y;
        int clipBottom = special ? y + h - tabsInset[3] : y + h;
        s.clip(clipLeft, clipTop, clipRight, clipBottom);
        try {
            int rows = pageRows();
            int first = pageTop(rows);
            int ry = pageRowTop(0);
            String activeMod = modOf(current);
            for (int slot = first; slot < first + rows; slot++) {
                int i = tabSlots[slot];
                int oldRx = x + 3;
                int oldRw = listW - 6;
                int rowRight = special ? Math.min(oldRx + oldRw, clipRight) : oldRx + oldRw;
                int rx = special ? Math.max(oldRx, clipLeft) : oldRx;
                int rw = rowRight - rx;
                int textY = ry + (PAGE_ROW_H - lineH) / 2 + 1;
                if (i < 0) {
                    String mod = modNames.get(-1 - i);
                    int tone = mod.equals(activeMod) ? activePalette.accentPrimary
                            : activePalette.textMuted;
                    int textX = special ? Math.max(oldRx + 4, clipLeft) : oldRx + 4;
                    int headerRight = special ? Math.min(oldRx + oldRw, clipRight) : oldRx + oldRw;
                    int headerRoom = special ? headerRight - textX : rw - 8;
                    s.text(fitted(s, slot, upperHeader(mod), headerRoom), textX,
                            textY, tone, false);
                    if (rw > 0) {
                        s.fill(rx, ry + PAGE_ROW_H - 1, rx + rw, ry + PAGE_ROW_H, tone);
                    }
                    ry += PAGE_ROW_PITCH;
                    continue;
                }
                boolean active = i == current && sectionShown(i);
                float lift = pageHover[i];
                if (rw > 0) {
                    if (active) {
                        roundedRect(s, rx, ry, rw, PAGE_ROW_H, RADIUS_ROW,
                                activePalette.controlApplyRest,
                                mixArgb(activePalette.controlApplyRest, activePalette.infoFill, 0.55f));
                        glossBand(s, rx, ry, rw, PAGE_ROW_H, 0.85f, activePalette.controlSheenApply);
                        s.fill(rx, ry, rx + 2, ry + PAGE_ROW_H, activePalette.accentPrimary);
                    } else if (lift > 0.01f) {
                        flatRoundedRect(s, rx, ry, rw, PAGE_ROW_H, RADIUS_ROW,
                                scaleAlpha(activePalette.controlHover, lift * 0.55f));
                    }
                }
                int count = matchCount(i);
                boolean dead = count == 0;
                int colour = active ? activePalette.textPrimary
                        : dead ? activePalette.textMuted
                        : mixArgb(activePalette.textSecondary, activePalette.textPrimary, lift);
                String name = pageNames[i];
                String icon = pages.get(i).icon();
                String tag = count > 0 ? countLabel(count) : "";
                int tagWidth = tag.isEmpty() ? 0 : s.textWidth(tag);
                int badge = tag.isEmpty() ? 5 : 8 + tagWidth;
                int oldTextRight = oldRx + oldRw - badge;
                int textRight = special ? Math.min(oldTextRight, clipRight) : oldTextRight;
                s.clip(rx, ry, textRight, ry + PAGE_ROW_H);
                try {
                    boolean iconDrawn = false;
                    if (icon != null) {
                        int iconX = special ? Math.max(oldRx + 5, rx + MARK_ROOM) : oldRx + 5;
                        int iconY = special ? Math.max(ry + (PAGE_ROW_H - 12) / 2, clipTop)
                                : ry + (PAGE_ROW_H - 12) / 2;
                        iconDrawn = s.trySprite(icon, iconX, iconY, 12, 12, colour);
                    }
                    int oldNameX = oldRx + (iconDrawn ? 21 : 7);
                    int past = iconDrawn ? MARK_ROOM + 16 : MARK_ROOM;
                    int nameX = special ? Math.max(oldNameX, rx + past) : oldNameX;
                    s.text(fitted(s, slot, name, textRight - nameX), nameX,
                            textY, colour, false);
                } finally {
                    s.unclip();
                }
                if (!tag.isEmpty()) {
                    int oldTagX = oldRx + oldRw - 5 - tagWidth;
                    int tagX = special ? Math.min(oldTagX, clipRight - tagWidth) : oldTagX;
                    if (!special || tagX >= clipLeft) {
                        s.text(tag, tagX, textY, activePalette.accentPrimary, false);
                    }
                }
                ry += PAGE_ROW_PITCH;
            }
        } finally {
            s.unclip();
        }
    }
    private void paintScrollbar(AeroSurface s, int mouseX, int mouseY) {
        int max = maxScroll();
        int trackX = barX();
        int trackY = scrollTrackTop();
        int trackH = scrollTrackHeight();
        if (trackH <= 0) {
            return;
        }
        BlendedPalette active = activePalette();
        s.fill(trackX, trackY, trackX + SCROLLBAR_WIDTH, trackY + trackH,
                scaleAlpha(active.infoFill, 0.45f));
        if (max <= 0) {
            return;
        }
        int barH = barHeight(trackH);
        int barY = thumbTop(trackY, trackH, barH, scroll, max);
        boolean over = draggingBar || overBar(mouseX, mouseY, trackY, trackH);
        roundedRect(s, trackX, barY, SCROLLBAR_WIDTH, barH, RADIUS_ROW,
                scaleAlpha(active.accentPrimary, over ? 1.0f : 0.72f),
                scaleAlpha(active.controlApplyRest, over ? 1.0f : 0.72f));
        lippedRect(s, trackX, barY, SCROLLBAR_WIDTH, barH, RADIUS_ROW,
                scaleAlpha(active.accentBright, 0.55f), active.railShade);
    }
    private int barHeight(int trackH) {
        int track = Math.max(0, trackH);
        return Math.min(track,
                Math.max(16, track * viewHeight() / Math.max(1, contentHeight)));
    }
    private int scrollTrackTop() {
        int pad = specialSettings != null ? Math.max(4, settingsInset[2]) : 4;
        return contentTop() + pad;
    }
    private int scrollTrackHeight() {
        int topPad = specialSettings != null ? Math.max(4, settingsInset[2]) : 4;
        int bottomPad = specialSettings != null ? Math.max(4, settingsInset[3]) : 4;
        return Math.max(0, contentBottom() - contentTop() - topPad - bottomPad);
    }
    private static int thumbTop(int trackY, int trackH, int barH, int scroll, int max) {
        return trackY + (int) ((long) (trackH - barH) * scroll / max);
    }
    private String nameOf(Opt option) {
        String name = rowNames.get(option);
        if (name == null) {
            name = plain(option.name());
            if (rowNames.size() >= ROW_NAMES_MAX) {
                rowNames.clear();
            }
            rowNames.put(option, name);
        }
        return name;
    }
    private String fitted(AeroSurface s, int slot, String text, int room) {
        Object face = s.faceKey();
        FitMemo memo = tabFits[slot];
        if (memo == null) {
            memo = new FitMemo();
            tabFits[slot] = memo;
        } else if (memo.holds(text, room, face, 0L)) {
            return memo.shown;
        }
        return memo.keep(text, room, face, 0L, fitHeader(s, text, room));
    }
    private static String fitHeader(AeroSurface s, String text, int room) {
        if (s.textWidth(text) <= room) {
            return text;
        }
        String gap = "...";
        for (int keep = text.length() - 1; keep >= 2; keep--) {
            int tail = keep / 2;
            int head = keep - tail;
            String cut = text.substring(0, head).stripTrailing() + gap
                    + text.substring(text.length() - tail).stripLeading();
            if (s.textWidth(cut) <= room) {
                return cut;
            }
        }
        return "";
    }
    private static final String HINT_KEY_LINE = "F3  F2";
    private static String hintLine(AeroSurface s, String full, int room) {
        if (s.textWidth(full) <= room) {
            return full;
        }
        return s.textWidth(HINT_KEY_LINE) <= room ? HINT_KEY_LINE : "";
    }
    private String upperHeader(String header) {
        String upper = upperHeaders.get(header);
        if (upper == null) {
            upper = header.toUpperCase(Locale.ROOT);
            if (upperHeaders.size() >= UPPER_HEADERS_MAX) {
                upperHeaders.clear();
            }
            upperHeaders.put(header, upper);
        }
        return upper;
    }
    private String countLabel(int count) {
        int slot = count & (countLabelKeys.length - 1);
        if (countLabelKeys[slot] != count) {
            countLabelKeys[slot] = count;
            countLabelValues[slot] = Integer.toString(count);
        }
        return countLabelValues[slot];
    }
    private void layoutControls() {
        boolean styled = themed();
        try {
            for (Entry entry : entries) {
                if (!entry.isHeader()) {
                    paintColumn = styled ? entry.column : -1;
                    paintGrid = styled && entry.grid;
                    layoutControl(entry, layoutSurface);
                }
            }
        } finally {
            paintColumn = -1;
            paintGrid = false;
        }
    }
    private void layoutControl(Entry e, AeroSurface metrics) {
        int inset = e.kind == Kind.ENUM && metrics != null ? chevronRoom(metrics) : 0;
        layoutControl(e, metrics, inset);
    }
    private void layoutControl(Entry e, AeroSurface metrics, int chevronRoom) {
        int right = rowRight() - GUTTER;
        int top = 2;
        int bottom = e.h - 3;
        int width = FIELD_W;
        switch (e.kind) {
            case TOGGLE -> {
                width = 28;
                right = controlX() + (CONTROL_W + width) / 2;
                top = (e.h - 1 - 12) / 2;
                bottom = top + 12;
            }
            case SLIDER -> {
                width = CONTROL_W;
                top = (e.h - 1 - 5) / 2 - SLIDER_KNOB_RISE;
                bottom = top + 5 + 2 * SLIDER_KNOB_RISE;
            }
            case ENUM -> {
                width = CONTROL_W;
                if (metrics != null) {
                    width = enumWidthCached(metrics, e, chevronRoom);
                }
            }
            case STRING, COLOUR, NUMBER, BUTTON -> {
                if (metrics != null && paintColumn >= 0) {
                    if (e.name == null) {
                        e.name = nameOf(e.option);
                    }
                    width = themedFieldWidth(metrics, e);
                }
            }
            default -> {
                return;
            }
        }
        e.controlX0 = right - width;
        e.controlX1 = right;
        e.controlY0 = top;
        e.controlY1 = bottom;
        e.laidRevision = metrics == null ? -1L : localRevision;
        e.laidFace = metrics == null ? null : metrics.faceKey();
        e.laidColumn = paintColumn;
        e.laidLabels = choiceRevision(e);
    }
    private static long choiceRevision(Entry e) {
        return e.kind == Kind.ENUM && e.option instanceof Opt.Cycle<?> cycle ? cycle.labelRevision() : 0L;
    }
    private boolean laidOut(Entry e, AeroSurface s) {
        return e.laidRevision == localRevision && e.laidFace == s.faceKey() && e.laidColumn == paintColumn
                && e.laidLabels == choiceRevision(e);
    }
    private void paintRow(AeroSurface s, Entry e, int x, int y) {
        Opt option = e.option;
        boolean on = option.available();
        float lift = easeOut(e.hover);
        String value = option == editingOption ? editing : valueTextCached(option);
        BlendedPalette row = paletteForSection(e.section);
        int rx = specialSettings != null ? Math.max(x + 4, settingsClipLeft()) : x + 4;
        boolean changed = option.changed();
        if (changed) {
            s.fill(rx, y + 2, rx + 2, y + e.h - 3, row.textModified);
        }
        int textY = y + (e.h - 1 - s.lineHeight()) / 2 + 1;
        if (e.name == null) {
            e.name = nameOf(option);
        }
        int inset = e.kind == Opt.Kind.ENUM ? chevronRoom(s) : 0;
        if (!laidOut(e, s)) {
            layoutControl(e, s, inset);
        }
        int enumW = e.controlX1 - e.controlX0;
        int rightChevron = lastChevronRight;
        String column = "";
        String columnFull = "";
        int columnWidth = 0;
        int nameRight = switch (e.kind) {
            case STRING, COLOUR, NUMBER, BUTTON -> e.controlX0 - GUTTER;
            case ENUM -> e.controlX0 - 4;
            default -> {
                Fitted fitted = valueInColumn(s, e, value);
                column = fitted.text();
                columnWidth = fitted.width();
                columnFull = value;
                yield valueRight() - columnWidth - GUTTER;
            }
        };
        s.clip(x + 6, y, nameRight, y + e.h);
        try {
            String shownName = fitName(s, e, nameRight - nameX());
            noteCut(e, e.name, shownName);
            noteCut(e, columnFull, column);
            int nameColour = on ? row.textPrimary : row.textMuted;
            s.text(shownName, nameX(), textY, nameColour, false);
        } finally {
            s.unclip();
        }
        switch (e.kind) {
            case TOGGLE -> paintToggle(s, e, y, textY, on, lift, column, columnWidth,
                    changed);
            case SLIDER -> paintSlider(s, e, y, textY, on, lift, column, columnWidth,
                    changed);
            case ENUM -> paintEnum(s, e, y, textY, on, lift, value, enumW, inset,
                    rightChevron);
            case STRING, COLOUR, NUMBER -> paintField(s, e, y, textY, on, lift, value);
            case BUTTON -> paintButton(s, e, y, textY, on, lift, value);
        }
    }
    private static int valueColour(BlendedPalette p, boolean on, boolean changed) {
        if (!on) {
            return p.textMuted;
        }
        return changed ? p.textModified : p.textPrimary;
    }
    private void paintToggle(AeroSurface s, Entry e, int y, int textY, boolean on,
            float lift, String value, int valueWidth, boolean changed) {
        Opt option = e.option;
        boolean state = option instanceof Opt.Bool flag
                && Boolean.TRUE.equals(flag.pending());
        BlendedPalette p = paletteForSection(e.section);
        s.text(value, valueRight() - valueWidth, textY, valueColour(p, on, changed), false);
        int tw = e.controlX1 - e.controlX0;
        int th = e.controlY1 - e.controlY0;
        int tx = e.controlX0;
        int ty = y + e.controlY0;
        if (e.controlY1 <= e.controlY0 || e.controlX1 <= e.controlX0) {
            tw = 28;
            th = 12;
            tx = controlX() + (CONTROL_W - tw) / 2;
            ty = y + (e.h - 1 - th) / 2;
        }
        if (themeSession != null) {
            paintThemedControl(e, tx, ty, tw, th, on, false);
        }
        int kw = 10;
        int kx = state ? tx + tw - kw - 1 : tx + 1;
        int knobTop = state && on ? p.accentBright : p.textMuted;
        int knobBottom = state && on ? p.accentPrimary : p.frameTintDisabled;
        roundedRect(s, kx, ty + 1, kw, th - 2, 1, knobTop, knobBottom);
        glossBand(s, kx, ty + 1, kw, th - 2, 1.0f, p.controlSheenHover);
    }
    private void paintSlider(AeroSurface s, Entry e, int y, int textY, boolean on,
            float lift, String value, int valueWidth, boolean changed) {
        Opt option = e.option;
        Opt.Ranged slider = (Opt.Ranged) option;
        BlendedPalette p = paletteForSection(e.section);
        s.text(value, valueRight() - valueWidth, textY, valueColour(p, on, changed), false);
        int tx = e.controlX0;
        int tw = e.controlX1 - e.controlX0;
        int th = 5;
        int ty = y + e.controlY0 + SLIDER_KNOB_RISE;
        if (e.controlY1 <= e.controlY0 || e.controlX1 <= e.controlX0) {
            tx = controlX();
            tw = CONTROL_W;
            ty = y + (e.h - 1 - th) / 2;
        }
        if (themeSession != null) {
            paintThemedControl(e, tx, ty, tw, th, on, false);
        }
        double span = slider.max() - slider.min();
        float t = span <= 0 ? 0.0f
                : (float) ((slider.number() - slider.min()) / span);
        t = clamp01(t);
        int filled = Math.round(tw * t);
        if (filled > 1 && on) {
            roundedRect(s, tx, ty, filled, th, 1,
                    p.accentPrimary, p.controlApplyRest);
            glossBand(s, tx, ty, filled, th, 0.8f + lift * 0.2f, p.controlSheenApply);
        }
        int kx = tx + Math.max(0, Math.min(tw - 5, filled - 2));
        int kh = th + 2 * SLIDER_KNOB_RISE;
        int ky = ty - SLIDER_KNOB_RISE;
        roundedRect(s, kx, ky, 5, kh, 1,
                on ? p.accentBright : p.textMuted, on ? p.accentPrimary : p.frameTintDisabled);
        glossBand(s, kx, ky, 5, kh, 1.0f, p.controlSheenHover);
    }
    private void paintEnum(AeroSurface s, Entry e, int y, int textY, boolean on,
            float lift, String value, int cw, int inset, int rightChevron) {
        int cx = e.controlX0;
        int ch = e.controlY1 - e.controlY0;
        int cy = y + e.controlY0;
        paintThemedControl(e, cx, cy, cw, ch, on, false);
        BlendedPalette p = paletteForSection(e.section);
        int colour = on ? p.textPrimary : p.textMuted;
        Fitted cut = fitMeasured(s, value, cw - inset * 2);
        noteCut(e, value, cut.text());
        paintClippedControlLabel(s, cut.text(), cut.width(), cx + inset, cy, cw - inset * 2, ch, textY, colour);
        s.text("<", cx + 3, textY, colour, false);
        s.text(">", cx + cw - 3 - rightChevron, textY, colour, false);
    }
    private void paintField(AeroSurface s, Entry e, int y, int textY, boolean on,
            float lift, String shown) {
        Opt option = e.option;
        boolean editingThis = option == editingOption;
        int fx = e.controlX0;
        int fw = e.controlX1 - e.controlX0;
        int fh = e.controlY1 - e.controlY0;
        int fy = y + e.controlY0;
        BlendedPalette p = paletteForSection(e.section);
        if (e.kind == Kind.COLOUR) {
            int swatch = 14;
            paintThemedControl(e, fx, fy, fw, fh, on, editingThis);
            boolean invalid = editingThis && refusalFor(option, shown) != null;
            if (invalid) {
                innerGlow(s, fx, fy, fw, fh, 1.0f, scaleAlpha(p.textInvalid, 0.45f));
            }
            int argb = colourOf(option);
            int shipped = option instanceof Opt.Colour colour ? colour.shipped() : 0xFF000000;
            int shippedX = fx + swatch + 5;
            drawSwatch(s, fx + 2, fy + 2, swatch, fh - 4, argb, p);
            drawSwatch(s, shippedX, fy + 2, swatch, fh - 4, shipped, p);
            int left = shippedX + swatch + 7;
            s.clip(left - 1, fy, fx + fw - 3, fy + fh);
            try {
                if (editingThis) {
                    int caretPx = caretWidth(s, shown, caret);
                    editScroll = followCaret(caretPx, editScroll, caret >= shown.length(), left,
                            fx + fw - 3);
                    s.text(shown, left - editScroll, textY,
                            !on ? p.textMuted
                                    : invalid ? p.textInvalid : p.textPrimary, false);
                    int cx = left + caretPx - editScroll;
                    s.fill(cx, fy + 2, cx + 1, fy + fh - 2,
                            invalid ? p.textInvalid : p.accentPrimary);
                } else {
                    String text = fitMeasured(s, shown, fx + fw - 3 - left).text();
                    noteCut(e, shown, text);
                    s.text(text, left, textY, on ? p.textPrimary : p.textMuted, false);
                }
            } finally {
                s.unclip();
            }
            return;
        }
        paintThemedControl(e, fx, fy, fw, fh, on, editingThis);
        boolean invalid = editingThis && refusalFor(option, shown) != null;
        if (invalid) {
            innerGlow(s, fx, fy, fw, fh, 1.0f, scaleAlpha(p.textInvalid, 0.45f));
        } else if (editingThis) {
            innerGlow(s, fx, fy, fw, fh, 1.0f, p.controlSheenHover);
        } else if (lift > 0.01f) {
            innerGlow(s, fx, fy, fw, fh, lift * 0.5f, p.controlSheenHover);
        }
        s.clip(fx + 3, fy, fx + fw - 3, fy + fh);
        try {
            int colour = !on ? p.textMuted
                    : invalid ? p.textInvalid
                    : shown.isEmpty() ? p.textMuted : p.textPrimary;
            String display = shown.isEmpty() && !editingThis ? labels().notSet() : shown;
            int left = fx + 5;
            if (editingThis) {
                int caretPx = caretWidth(s, shown, caret);
                editScroll = followCaret(caretPx, editScroll, caret >= shown.length(), left,
                        fx + fw - 3);
                s.text(display, left - editScroll, textY, colour, false);
                int cx = left + caretPx - editScroll;
                s.fill(cx, fy + 2, cx + 1, fy + fh - 2,
                        invalid ? p.textInvalid : p.accentPrimary);
            } else {
                String text = fitMeasured(s, display, fx + fw - 3 - left).text();
                noteCut(e, display, text);
                s.text(text, left, textY, colour, false);
            }
        } finally {
            s.unclip();
        }
    }
    private void paintThemedControl(Entry e, int x, int y, int width, int height, boolean on, boolean editing) {
        if (on && e == hovered) {
            noteHoverRect(x, y, width, height);
        }
        boolean underPointer = on && e == hovered && inside(pointerX, pointerY, x, y, width, height);
        themeSession.paintPageControl(e.section, x, y, width, height, e == focused || underPointer || editing,
                !on, false);
    }
    private void noteHoverRect(int x, int y, int width, int height) {
        if (hoverRectCount < HOVER_RECTS_MAX) {
            int at = hoverRectCount * 4;
            hoverRects[at] = x;
            hoverRects[at + 1] = y;
            hoverRects[at + 2] = width;
            hoverRects[at + 3] = height;
        }
        hoverRectCount++;
    }

    private static void paintClippedControlLabel(AeroSurface s, String label, int labelWidth,
            int x, int y, int width, int height, int textY, int colour) {
        s.clip(x, y, x + width, y + height);
        try {
            s.text(label, x + Math.max(0, width - labelWidth) / 2, textY, colour, false);
        } finally {
            s.unclip();
        }
    }
    private int caretWidth(AeroSurface s, String text, int index) {
        Object face = s.faceKey();
        if (face != caretFace || text != caretText || index != caretIndex) {
            caretWidth = s.textWidth(text.substring(0, Math.min(index, text.length())));
            caretFace = face;
            caretText = text;
            caretIndex = index;
        }
        return caretWidth;
    }
    private static int followCaret(int caretPx, int editScroll, boolean atEnd, int left, int right) {
        int inner = right - left;
        if (caretPx - editScroll > inner - 1) {
            editScroll = caretPx - (inner - 1);
        }
        if (inner > 0 && caretPx < editScroll) {
            editScroll = caretPx;
        }
        if (atEnd) {
            editScroll = Math.min(editScroll, Math.max(0, caretPx - (inner - 1)));
        }
        return editScroll;
    }
    private static void drawSwatch(AeroSurface s, int x, int y, int w, int h, int argb,
            BlendedPalette p) {
        s.fill(x, y, x + w / 2, y + h, 0xFFE8F4F6);
        s.fill(x + w / 2, y, x + w, y + h, 0xFF101A1E);
        flatRoundedRect(s, x, y, w, h, 1, argb);
        lippedRect(s, x, y, w, h, 1, p.railBright, p.railShade);
        glossBand(s, x, y, w, h, 0.9f, p.controlSheenHover);
    }
    private static int colourOf(Opt option) {
        return option instanceof Opt.Colour colour ? colour.argb() : 0xFF000000;
    }
    private void paintButton(AeroSurface s, Entry e, int y, int textY, boolean on,
            float lift, String label) {
        int bw = e.controlX1 - e.controlX0;
        int bx = e.controlX0;
        int bh = e.controlY1 - e.controlY0;
        int by = y + e.controlY0;
        paintThemedControl(e, bx, by, bw, bh, on, false);
        BlendedPalette colours = paletteForSection(e.section);
        Fitted cut = fitMeasured(s, label, bw - 8);
        noteCut(e, label, cut.text());
        paintClippedControlLabel(s, cut.text(), cut.width(), bx + 4, by, bw - 8, bh, textY,
                on ? colours.textPrimary : colours.textMuted);
    }
    private static final int FOOTER_BTN_W = 54;
    private static final int FOOTER_BTN_H = 16;
    private int footerButtonY() {
        return footerY() + footerHeight() - FOOTER_BTN_H - 5;
    }
    private List<String> footerLines(AeroSurface s, String body, int width, int lines) {
        Object face = wrapFace(s);
        if (!body.equals(wrapText) || width != wrapWidth || lines != wrapLines || face != wrapFace) {
            wrapped = wrap(s, body, width, lines);
            wrapText = body;
            wrapWidth = width;
            wrapLines = lines;
            wrapFace = face;
        }
        return wrapped;
    }
    // Same face the theme text draws through.
    private List<String> resetHintLines(AeroSurface s, int width) {
        String text = labels().resetHint();
        Object face = wrapFace(s);
        if (!text.equals(resetHintText) || width != resetHintWidth || face != resetHintFace) {
            List<String> lines = wrap(s, text, width, RESET_HINT_LINES);
            resetHintWrap = lines.isEmpty() ? List.of(text) : lines;
            resetHintText = text;
            resetHintWidth = width;
            resetHintFace = face;
        }
        return resetHintWrap;
    }
    public void forgetFooterWrap() {
        noteChange();
        wrapText = null;
        wrapFace = null;
        resetHintText = null;
        enumLabelWidths.clear();
        enumWidths.clear();
        caretFace = null;
        caretText = null;
        caretIndex = 0;
        caretWidth = 0;
        layoutControls();
    }
    private static float clamp01(float v) {
        return v < 0.0f ? 0.0f : (v > 1.0f ? 1.0f : v);
    }
    private static float easeOut(float t) {
        float c = clamp01(t);
        float inv = 1.0f - c;
        return 1.0f - inv * inv * inv;
    }
    private static int scaleAlpha(int argb, float factor) {
        if (factor == 1.0f) {
            return argb;
        }
        if (factor == 0.0f) {
            return argb & 0x00FFFFFF;
        }
        int a = Math.round(((argb >>> 24) & 0xFF) * clamp01(factor));
        return (a << 24) | (argb & 0x00FFFFFF);
    }
    private static int mixArgb(int a, int b, float t) {
        if (t == 0.0f) {
            return a;
        }
        if (t == 1.0f) {
            return b;
        }
        float k = clamp01(t);
        int aa = (a >>> 24) & 0xFF;
        int ar = (a >>> 16) & 0xFF;
        int ag = (a >>> 8) & 0xFF;
        int ab = a & 0xFF;
        int ba = (b >>> 24) & 0xFF;
        int br = (b >>> 16) & 0xFF;
        int bg = (b >>> 8) & 0xFF;
        int bb = b & 0xFF;
        return (Math.round(aa + (ba - aa) * k) << 24)
                | (Math.round(ar + (br - ar) * k) << 16)
                | (Math.round(ag + (bg - ag) * k) << 8)
                | Math.round(ab + (bb - ab) * k);
    }
    private static int[] radiusTable(int r) {
        return r <= 1 ? R1 : R2;
    }
    private static int rowInset(int row, int h, int[] table) {
        if (row < table.length) {
            return table[row];
        }
        int bottom = h - 1 - row;
        return bottom < table.length ? table[bottom] : 0;
    }
    private static void roundedRect(AeroSurface s, int x, int y, int w, int h, int r, int top, int bottom) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int[] table = radiusTable(Math.min(r, Math.min(w, h) / 2));
        int span = Math.max(1, h - 1);
        int row = 0;
        while (row < h) {
            int inset = rowInset(row, h, table);
            int end = row + 1;
            // Rows between the two corner tables share zero inset.
            if (inset == 0) {
                end = Math.max(end, h - table.length);
            }
            while (end < h && rowInset(end, h, table) == inset) {
                end++;
            }
            if (x + inset < x + w - inset) {
                float t0 = (row - 0.5f) / span;
                float t1 = (end - 0.5f) / span;
                if (end - row > 2 && edgeInRange(top, bottom, t0) && edgeInRange(top, bottom, t1)) {
                    s.gradient(x + inset, y + row, x + w - inset, y + end,
                            mixEdge(top, bottom, t0), mixEdge(top, bottom, t1));
                } else {
                    for (int line = row; line < end; line++) {
                        s.fill(x + inset, y + line, x + w - inset, y + line + 1,
                                mixArgb(top, bottom, h <= 1 ? 0.0f : (float) line / span));
                    }
                }
            }
            row = end;
        }
    }
    private static boolean edgeInRange(int a, int b, float t) {
        for (int shift = 24; shift >= 0; shift -= 8) {
            int ca = (a >>> shift) & 0xFF;
            float c = ca + (((b >>> shift) & 0xFF) - ca) * t;
            if (c < 0.0f || c > 255.0f) {
                return false;
            }
        }
        return true;
    }
    private static int mixEdge(int a, int b, float t) {
        int out = 0;
        for (int shift = 24; shift >= 0; shift -= 8) {
            int ca = (a >>> shift) & 0xFF;
            int cb = (b >>> shift) & 0xFF;
            out |= Math.round(ca + (cb - ca) * t) << shift;
        }
        return out;
    }
    private static void flatRoundedRect(AeroSurface s, int x, int y, int w, int h, int r, int argb) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int[] table = radiusTable(Math.min(r, Math.min(w, h) / 2));
        int row = 0;
        while (row < h) {
            int inset = rowInset(row, h, table);
            int end = row + 1;
            // Rows between the two corner tables share zero inset.
            if (inset == 0) {
                end = Math.max(end, h - table.length);
            }
            while (end < h && rowInset(end, h, table) == inset) {
                end++;
            }
            if (x + inset < x + w - inset) {
                s.fill(x + inset, y + row, x + w - inset, y + end, argb);
            }
            row = end;
        }
    }
    private static void lippedRect(AeroSurface s, int x, int y, int w, int h, int r, int topEdge, int botEdge) {
        if (w < 4 || h < 4) {
            return;
        }
        int[] table = radiusTable(Math.min(r, Math.min(w, h) / 2));
        int ti = table[0];
        s.fill(x + ti, y, x + w - ti, y + 1, topEdge);
        s.fill(x + ti, y + h - 1, x + w - ti, y + h, botEdge);
    }
    private static void glossBand(AeroSurface s, int x, int y, int w, int h, float strength, int sheenArgb) {
        if (w <= 2 || h <= 4 || strength <= 0.0f) {
            return;
        }
        int band = Math.max(2, (h - 2) / 3);
        for (int row = 0; row < band; row++) {
            float fade = 1.0f - (float) row / band;
            int col = scaleAlpha(sheenArgb, strength * fade * 0.55f);
            s.fill(x + 1, y + 1 + row, x + w - 1, y + 2 + row, col);
        }
    }
    private static void innerGlow(AeroSurface s, int x, int y, int w, int h, float strength, int colour) {
        if (w <= 4 || h <= 4 || strength <= 0.0f) {
            return;
        }
        for (int i = 0; i < 3; i++) {
            int ix = x + 1 + i;
            int iy = y + 1 + i;
            int iw = w - 2 - 2 * i;
            int ih = h - 2 - 2 * i;
            if (iw <= 2 || ih <= 2) {
                return;
            }
            int c = scaleAlpha(colour, strength * (1.0f - i * 0.34f));
            s.fill(ix, iy, ix + iw, iy + 1, c);
            s.fill(ix, iy + ih - 1, ix + iw, iy + ih, c);
            s.fill(ix, iy + 1, ix + 1, iy + ih - 1, c);
            s.fill(ix + iw - 1, iy + 1, ix + iw, iy + ih - 1, c);
        }
    }
    public List<String> wrap(AeroSurface s, String text, int maxWidth, int maxLines) {
        List<String> out = new ArrayList<>();
        if (maxWidth <= 8) {
            return out;
        }
        if (maxLines <= 0) {
            return out;
        }
        boolean dropped = false;
        int marked = -1;
        StringBuilder line = new StringBuilder();
        boolean formatted = text.indexOf('\u00A7') >= 0;
        int end = text.length();
        String carried = "";
        while (end > 0 && text.charAt(end - 1) == ' ') {
            end--;
        }
        int spaceWidth = formatted ? 0 : s.textWidth(" ");
        int lineBound = 0;
        for (int from = 0; from < end;) {
            int b = text.indexOf(' ', from);
            if (b < 0 || b > end) {
                b = end;
            }
            String word = text.substring(from, b);
            from = b + 1;
            boolean boldCarry = carried.contains(BOLD_FORMAT);
            int wordWidth = s.textWidth(boldCarry ? carried + word : word);
            if (wordWidth > maxWidth) {
                if (!line.isEmpty()) {
                    lineBound = 0;
                    String finished = line.toString();
                    if (formatOnly(finished)) {
                        line.setLength(0);
                        carried = activeFormat(finished);
                    } else {
                        if (pushLine(out, line, finished, maxLines)) {
                            dropped = textLeftUndrawn(word, b, end);
                            break;
                        }
                        carried = activeFormat(finished);
                    }
                }
                marked = out.size();
                String carriedBeforeWord = carried;
                boolean prefixAfterShave = !carriedBeforeWord.isEmpty()
                        && !carriedBeforeWord.contains(BOLD_FORMAT) && word.indexOf('\u00A7') < 0;
                String finished = shaveToColumn(s, prefixAfterShave ? word : carriedBeforeWord + word,
                        maxWidth);
                if (prefixAfterShave && !finished.isEmpty()) {
                    finished = carriedBeforeWord + finished;
                }
                if (pushLine(out, line, finished, maxLines)) {
                    dropped = b < end;
                    break;
                }
                carried = activeFormat(carriedBeforeWord + word);
                continue;
            }
            if (line.isEmpty()) {
                if (!word.isEmpty()) {
                    line.append(carried).append(word);
                    carried = "";
                    if (!formatted) {
                        lineBound = wordWidth;
                    }
                }
                continue;
            }
            int before = line.length();
            line.append(' ').append(word);
            int bound = lineBound + spaceWidth + wordWidth;
            boolean over = formatted ? s.textWidth(line.toString()) > maxWidth
                    : bound >= maxWidth && s.textWidth(line.toString()) > maxWidth;
            if (over) {
                line.setLength(before);
                String finished = line.toString();
                if (formatOnly(finished)) {
                    line.setLength(0);
                } else if (pushLine(out, line, finished, maxLines)) {
                    dropped = textLeftUndrawn(word, b, end);
                    break;
                }
                carried = activeFormat(finished);
                if (!word.isEmpty()) {
                    String continuation = carried.contains(BOLD_FORMAT) ? carried + word : null;
                    if (continuation != null && s.textWidth(continuation) > maxWidth) {
                        marked = out.size();
                        if (pushLine(out, line, shaveToColumn(s, continuation, maxWidth), maxLines)) {
                            dropped = b < end;
                            break;
                        }
                        carried = activeFormat(continuation);
                    } else {
                        line.append(carried).append(word);
                        carried = "";
                    }
                }
                lineBound = wordWidth;
            } else {
                lineBound = bound;
            }
        }
        if (out.size() < maxLines && !line.isEmpty()) {
            out.add(line.toString());
        }
        if (dropped && marked != out.size() - 1) {
            out.set(out.size() - 1,
                    shaveToColumn(s, out.get(out.size() - 1), maxWidth));
        }
        return out;
    }
    private static boolean pushLine(List<String> out, StringBuilder line, String finished,
            int maxLines) {
        out.add(finished);
        line.setLength(0);
        return out.size() == maxLines;
    }
    private static boolean textLeftUndrawn(String word, int breakAt, int end) {
        return !word.isEmpty() || breakAt < end;
    }
    private static String activeFormat(CharSequence text) {
        char colour = 0;
        int styles = 0;
        for (int at = 0; at + 1 < text.length(); at++) {
            if (text.charAt(at) == '\u00A7') {
                char code = Character.toLowerCase(text.charAt(++at));
                if (code >= '0' && code <= '9' || code >= 'a' && code <= 'f') {
                    colour = code;
                    styles = 0;
                } else if (code >= 'k' && code <= 'o') {
                    styles |= 1 << (code - 'k');
                } else if (code == 'r') {
                    colour = 0;
                    styles = 0;
                }
            }
        }
        if (colour == 0 && styles == 0) {
            return "";
        }
        StringBuilder active = new StringBuilder(12);
        if (colour != 0) {
            active.append('\u00A7').append(colour);
        }
        for (int style = 0; style < 5; style++) {
            if ((styles & 1 << style) != 0) {
                active.append('\u00A7').append((char) ('k' + style));
            }
        }
        return active.toString();
    }
    private static Object wrapFace(AeroSurface s) {
        return s.faceKey();
    }
    private String shaveToColumn(AeroSurface s, String last, int maxWidth) {
        if (last.indexOf(' ') < 0 && last.indexOf('\u00A7') < 0
                && s.textWidth(last) > maxWidth) {
            int low = 0;
            int high = last.codePointCount(0, last.length());
            while (low < high) {
                int mid = (low + high + 1) >>> 1;
                String prefix = last.substring(0, last.offsetByCodePoints(0, mid));
                if (s.textWidth(prefix) <= maxWidth) {
                    low = mid;
                } else {
                    high = mid - 1;
                }
            }
            last = last.substring(0, last.offsetByCodePoints(0, low));
        } else if (last.indexOf(' ') < 0 && s.textWidth(last) > maxWidth) {
            int kept = 0;
            while (kept < last.length()) {
                int next = formatUnitEnd(last, kept);
                if (next == kept || s.textWidth(last.substring(0, next)) > maxWidth) {
                    break;
                }
                kept = next;
            }
            last = last.substring(0, kept);
        }
        return shave(s, last, maxWidth, " " + CUT).text();
    }
    private static int formatUnitEnd(String text, int at) {
        int next = text.offsetByCodePoints(at, 1);
        if (text.codePointAt(at) == '\u00A7') {
            return next == text.length() ? at : text.offsetByCodePoints(next, 1);
        }
        return next;
    }
    private static boolean formatOnly(String text) {
        return !text.isEmpty() && !hasVisibleText(text, text.length());
    }
    private static int formatUnitStart(String text) {
        int end = text.length();
        int signs = signRunBefore(text, end);
        if (signs > 0) {
            return (signs & 1) == 0 ? end - 2 : end - 1;
        }
        int cut = text.offsetByCodePoints(end, -1);
        return (signRunBefore(text, cut) & 1) == 1 ? cut - 1 : cut;
    }
    private static int signRunBefore(String text, int at) {
        int run = 0;
        while (run < at && text.charAt(at - run - 1) == '\u00A7') {
            run++;
        }
        return run;
    }
    public static boolean inside(int mx, int my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }
    private int firstEntryReaching(int line, boolean bottoms) {
        int low = 0;
        int high = rows.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            Entry e = rows[middle];
            if ((bottoms ? e.y + e.h : e.y) < line) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }
    public Entry entryAt(int mx, int my) {
        sync();
        Entry e = entryUnderPointer(mx, my);
        return e != null && !e.isHeader() ? e : null;
    }
    private Entry entryUnderPointer(int mx, int my) {
        if (specialSettings != null) {
            if (mx < settingsClipLeft() || mx >= rowRight()
                    || my < settingsClipTop() || my >= settingsClipBottom()) {
                return null;
            }
        } else if (mx < contentX() + 2 || mx >= rowRight()
                || my < contentTop() + 2 || my >= contentBottom() - 2) {
            return null;
        }
        int top = listOrigin();
        int want = my - top;
        int low = firstEntryReaching(want + 1, false);
        if (low == 0) {
            return null;
        }
        Entry e = entries.get(low - 1);
        if (e.grid) {
            if (e.column == 1 && mx < columnDivider() && low > 1) {
                e = entries.get(low - 2);
            }
            int right = e.column == 0 ? columnDivider() - THEME_CHROME_GAP : geometryRowRight;
            if (mx < rowLeft(e.column) || mx >= right) {
                return null;
            }
        }
        return want < e.y + e.h ? e : null;
    }
    public int pageAt(int mx, int my) {
        sync();
        int x = listX();
        int left = x;
        int right = x + listW();
        int top = listTop();
        int bottom = listBottom();
        if (specialTabs != null) {
            left = x + tabsInset[0];
            right = x + listW() - tabsInset[1];
            top = listTop() + tabsInset[2];
            bottom = listBottom() - tabsInset[3];
        }
        if (mx < left || mx >= right || my < top || my >= bottom) {
            return -1;
        }
        int rows = pageRows();
        int slot = (my - pageRowTop(0)) / PAGE_ROW_PITCH;
        if (slot < 0 || slot >= rows) {
            return -1;
        }
        int ry = pageRowTop(slot);
        if (my < ry || my >= ry + PAGE_ROW_H) {
            return -1;
        }
        int shown = tabSlots[pageTop(rows) + slot];
        return shown < 0 ? -1 : shown;
    }
    public void selectPage(int index) {
        sync();
        if (index < 0 || index >= pages.size() || !sectionShown(index)) {
            return;
        }
        noteChange();
        focused = null;
        current = index;
        if (themed()) {
            pinnedPage = index;
            themeSession.scrollPhysics().jumpTo(sectionStart(index));
        } else {
            scroll = clampOffset(sectionStart(index), maxScroll());
        }
        pagePhase = 0.0f;
        commitEditing();
    }
    private void jumpPage(int index) {
        int previous = current;
        selectPage(index);
        if (!themed()) {
            pressAction.run();
        } else if (index != previous) {
            themeSession.playPageJump(index > previous);
        }
    }
    void restorePage(int index) {
        selectPage(index);
        if (themed()) {
            themeSession.scrollPhysics().snapTo(sectionStart(index));
            scroll = clampOffset(sectionStart(index), maxScroll());
        }
        noteChange();
        pagePhase = 1.0f;
    }
    private boolean overBar(int mx, int my, int trackY, int trackH) {
        // Checks pointer inside row end through scrollbar.
        return inside(mx, my, geometryRowRight, trackY,
                geometryBarX + SCROLLBAR_WIDTH + 2 - geometryRowRight, trackH);
    }
    private void grabBar(int my) {
        int y = scrollTrackTop();
        int trackH = scrollTrackHeight();
        int barH = barHeight(trackH);
        int barY = thumbTop(y, trackH, barH, scroll, Math.max(1, maxScroll()));
        draggingBar = true;
        barGrab = my >= barY && my < barY + barH ? my - barY : barH / 2;
        dragBar(my);
    }
    private void dragBar(int my) {
        int y = scrollTrackTop();
        int trackH = scrollTrackHeight();
        int barH = barHeight(trackH);
        int room = Math.max(1, trackH - barH);
        int at = Math.max(0, Math.min(room, my - barGrab - y));
        pinnedPage = -1;
        scroll = (int) ((long) at * maxScroll() / room);
        if (themed()) {
            themeSession.scrollPhysics().snapTo(scroll);
        }
        clampScroll();
        current = sectionAt(scroll);
    }
    public boolean click(int mx, int my, int button) {
        boolean left = button == InputConstants.MOUSE_BUTTON_LEFT;
        if (!left && button != InputConstants.MOUSE_BUTTON_RIGHT) {
            return false;
        }
        noteChange();
        sync();
        if (themed() && !overThemedChrome(mx, my)) {
            return passToCenterpiece(button, mx, my);
        }
        if (left && clickLeftChrome(mx, my)) {
            return true;
        }
        Entry e = entryAt(mx, my);
        if (e == null || (left && themed() && (!e.option.available() || !overEnabledControl(e, mx, my)))) {
            if (left) {
                commitEditing();
            }
            return passToCenterpiece(button, mx, my);
        }
        searchFocused = false;
        focusZone = 1;
        if (focused != e && editingOption != null) {
            Opt clicked = e.option;
            commitEditing();
            syncEditorRows();
            e = rowFor(entries, clicked);
            if (e == null) {
                return true;
            }
        }
        focused = e;
        Opt option = e.option;
        if (!option.available()) {
            return true;
        }
        if (left) {
            clickRow(e, mx);
        } else {
            resetRow(option);
        }
        return true;
    }
    private boolean clickLeftChrome(int mx, int my) {
        if (clickThemedFooter(mx, my)) {
            return true;
        }
        int p = pageAt(mx, my);
        if (p >= 0) {
            if (sectionShown(p)) {
                jumpPage(p);
                searchFocused = false;
                focusZone = 0;
            }
            return true;
        }
        int sx = searchX();
        if (inside(mx, my, sx, searchTop(), searchRight() - sx, searchHeight())) {
            searchFocused = true;
            commitEditing();
            focusZone = 2;
            return true;
        }
        leaveSearch();
        if (maxScroll() > 0 && overBar(mx, my, scrollTrackTop(), scrollTrackHeight())) {
            commitEditing();
            grabBar(my);
            return true;
        }
        return false;
    }
    private void resetRow(Opt option) {
        if (editingOption == option) {
            stopEditing();
        }
        if (option instanceof Opt.Text field && field.refusal(field.defaultValue()) != null) {
            openEditor(option, field.defaultValue());
            return;
        }
        Object before = pendingOf(option);
        option.reset();
        if (valueChanged(option, before)) {
            if (themed()) {
                themeSession.playOptionDefault();
            } else {
                pressAction.run();
            }
        }
    }
    private void clickRow(Entry e, int mx) {
        Opt option = e.option;
        Object before = pendingOf(option);
        switch (e.kind) {
            case TOGGLE -> {
                toggle(option);
                playStepIfChanged(option, before, Boolean.TRUE.equals(pendingOf(option)));
            }
            case ENUM -> {
                int middle = e.controlX0 + (e.controlX1 - e.controlX0) / 2;
                int direction = mx < middle ? -1 : 1;
                cycle(option, direction);
                playStepIfChanged(option, before, direction > 0);
            }
            case SLIDER -> {
                if (mx >= e.controlX0) {
                    draggingSlider = true;
                    dragOption = option;
                    dragFrom = before;
                    dragSlider(mx);
                }
            }
            case BUTTON -> {
                if (option instanceof Opt.Action b) {
                    pressAction.run();
                    buttonAction.accept(b);
                }
            }
            case STRING, COLOUR, NUMBER -> startEditing(option);
        }
    }
    private boolean passToCenterpiece(int button, int mx, int my) {
        if (button != InputConstants.MOUSE_BUTTON_LEFT || !themed()) {
            return false;
        }
        centerpieceX = mx;
        centerpieceY = my;
        return themeSession.handleCenterpieceClick(mx, my);
    }
    private boolean overEnabledControl(Entry e, int mx, int my) {
        int rowTop = listOrigin() + e.y;
        return mx >= e.controlX0 && mx < e.controlX1
                && my >= rowTop + e.controlY0 && my < rowTop + e.controlY1;
    }
    private boolean hasCenterpieceCapture() {
        return themeSession != null && themeSession.hasCenterpieceCapture();
    }
    public boolean dragging() {
        return draggingSlider || draggingBar || hasCenterpieceCapture();
    }
    public void drag(int mx, int my) {
        noteChange();
        sync();
        if (hasCenterpieceCapture()) {
            centerpieceX = mx;
            centerpieceY = my;
            themeSession.handleCenterpieceDrag(mx, my);
        } else if (draggingBar) {
            dragBar(my);
        } else if (draggingSlider) {
            dragSlider(mx);
        }
    }
    public void release() {
        noteChange();
        if (hasCenterpieceCapture()) {
            themeSession.handleCenterpieceUp(centerpieceX, centerpieceY);
        }
        boolean moved = draggingSlider && !Objects.equals(dragFrom, pendingOf(dragOption));
        draggingSlider = false;
        dragOption = null;
        dragFrom = null;
        draggingBar = false;
        if (moved) {
            if (themed()) {
                themeSession.playSliderSettle();
            } else {
                pressAction.run();
            }
        }
    }
    private static double snapToInterval(double raw, double min, double interval) {
        if (!(interval > 0)) {
            return raw;
        }
        double steps = (raw - min) / interval;
        if (!(Math.abs(steps) < 0x1p52)) {
            return raw;
        }
        long stop = Math.round(steps);
        double half = interval / 2.0;
        if (Math.abs(stop) > (1L << 29)) {
            double residual = Math.fma(-(double) stop, interval, raw - min);
            while (residual >= half) {
                stop++;
                residual -= interval;
            }
            while (residual < -half) {
                stop--;
                residual += interval;
            }
            return Math.fma((double) stop, interval, min);
        }
        return min + stop * interval;
    }
    private static double snapLargeRange(double raw, double min, double max, double interval, boolean floats) {
        BigDecimal exactMin = new BigDecimal(min);
        BigDecimal exactMax = new BigDecimal(max);
        BigDecimal exactInterval = new BigDecimal(interval);
        BigDecimal difference = new BigDecimal(raw).subtract(exactMin);
        BigDecimal[] parts = difference.divideAndRemainder(exactInterval);
        BigDecimal stop = parts[0];
        BigDecimal twiceRemainder = parts[1].add(parts[1]);
        // A midpoint rounds toward positive infinity.
        if (twiceRemainder.compareTo(exactInterval) >= 0) {
            stop = stop.add(BigDecimal.ONE);
        } else if (twiceRemainder.compareTo(exactInterval.negate()) < 0) {
            stop = stop.subtract(BigDecimal.ONE);
        }
        BigDecimal snapped = exactMin.add(stop.multiply(exactInterval));
        if (snapped.compareTo(exactMax) > 0 && !(floats && snapped.floatValue() == (float) max)) {
            snapped = snapped.subtract(exactInterval).max(exactMin);
        }
        return snapped.doubleValue();
    }
    private static double snappedValue(Opt.Ranged slider, double raw) {
        double min = slider.min();
        double max = slider.max();
        double interval = slider.interval();
        double bounded = raw > max ? max : (raw < min ? min : raw);
        if (!(interval > 0)) {
            return bounded;
        }
        double steps = (bounded - min) / interval;
        if (!(Math.abs(steps) < 0x1p52)) {
            return snapLargeRange(bounded, min, max, interval, slider instanceof Opt.Floats);
        }
        double snapped = snapToInterval(bounded, min, interval);
        if (slider instanceof Opt.Floats && snapped != 0.0
                && Math.abs(snapped) <= interval / 2.0) {
            double stop = Math.round(steps);
            if (Math.abs(stop) <= (1L << 29)
                    && (float) min + (float) (stop * interval) == 0.0f) {
                return 0.0;
            }
        }
        if (snapped > max) {
            if (slider instanceof Opt.Floats && (float) snapped == (float) max) {
                return max;
            }
            return Math.max(min, snapped - interval);
        }
        return snapped;
    }
    private void dragSlider(int mx) {
        if (focused == null || focused.kind != Kind.SLIDER || focused.option != dragOption
                || !focused.option.available()) {
            return;
        }
        Opt.Ranged slider = (Opt.Ranged) focused.option;
        double t = ((double) mx - focused.controlX0) / Math.max(1, CONTROL_W - 1);
        double min = slider.min();
        double max = slider.max();
        double raw = min;
        if (t >= 1.0) {
            raw = max;
        } else if (t > 0.0) {
            raw = min + t * (max - min);
        }
        slider.setNumber(snappedValue(slider, raw));
    }
    public boolean scroll(double amount) {
        sync();
        int max = maxScroll();
        if (max == 0) {
            return false;
        }
        noteChange();
        if (themed()) {
            pinnedPage = -1;
            themeSession.scrollPhysics().onWheel(amount);
            syncThemedScroll();
            return true;
        }
        scroll = clampOffset(scroll - (int) Math.round(amount * ROW_H), max);
        current = sectionAt(scroll);
        return true;
    }
    private static Object pendingOf(Opt option) {
        return option instanceof Opt.Value<?> value ? value.pending() : null;
    }
    private boolean valueChanged(Opt option, Object before) {
        boolean changed = !Objects.equals(before, pendingOf(option));
        if (changed && themed() && !query.isEmpty()) {
            pendingRebuild = true;
        }
        return changed;
    }
    private void playStepIfChanged(Opt option, Object before, boolean forward) {
        if (valueChanged(option, before)) {
            if (themed()) {
                themeSession.playOptionStep(forward);
            } else {
                pressAction.run();
            }
        }
    }
    private static void toggle(Opt option) {
        if (option instanceof Opt.Bool flag) {
            flag.set(!Boolean.TRUE.equals(flag.pending()));
        }
    }
    private static void setBoolean(Opt option, boolean value) {
        if (option instanceof Opt.Bool flag) {
            flag.set(value);
        }
    }
    private static void cycle(Opt option, int by) {
        if (option instanceof Opt.Cycle<?> cycling) {
            int length = Math.max(1, cycling.count());
            int at = cycling.index();
            int from = at < 0 ? (by < 0 ? length : -1) : at;
            cycling.setIndex(Math.floorMod(from + by, length));
        }
    }
    private void nudgeSlider(Opt option, int by) {
        Opt.Ranged slider = (Opt.Ranged) option;
        double interval = slider.interval() > 0 ? slider.interval() : 1.0;
        double currentValue = slider.number();
        double snapped = snappedValue(slider, currentValue + by * interval);
        if ((by > 0 && snapped > currentValue) || (by < 0 && snapped < currentValue)) {
            slider.setNumber(snapped);
        }
    }
    public static final int FIELD_MAX = 256;
    private static boolean typeable(int c) {
        return c >= ' ';
    }
    private void startEditing(Opt option) {
        if (option == editingOption) {
            return;
        }
        openEditor(option, valueText(option));
    }
    private void openEditor(Opt option, String text) {
        noteChange();
        editingOption = option;
        editDirty = false;
        editing = text;
        caret = editing.length();
        editScroll = 0;
    }
    public void stopEditing() {
        noteChange();
        editingOption = null;
        editDirty = false;
        editing = "";
        caret = 0;
        editScroll = 0;
    }
    private static boolean numberAccepted(Opt option, String text) {
        boolean negative = text.startsWith("-");
        int from = negative ? 1 : 0;
        while (from < text.length() - 1 && text.charAt(from) == '0') {
            from++;
        }
        if (text.length() == from || text.length() - from > 10) {
            return false;
        }
        long value = 0;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
            value = value * 10 + c - '0';
        }
        if (negative) {
            value = -value;
        }
        Opt.Ranged bounds = (Opt.Ranged) option;
        return value >= bounds.min() && value <= bounds.max();
    }
    public boolean editingInvalid() {
        return editingOption != null && refusalFor(editingOption, editing) != null;
    }
    private String refusalFor(Opt option, String text) {
        if (refusalCacheActive && refusalCached && option == refusalOption
                && text == refusalText) {
            return refusalResult;
        }
        String result;
        if (option.kind() == Kind.NUMBER) {
            result = numberAccepted(option, text) ? null : refusal(option, text);
        } else if (option instanceof Opt.Colour colour) {
            result = colour.accepts(text) ? null : colourRefusal(text);
        } else {
            result = option instanceof Opt.Text field ? field.refusal(text) : null;
        }
        if (refusalCacheActive) {
            refusalCached = true;
            refusalOption = option;
            refusalText = text;
            refusalResult = result;
        }
        return result;
    }
    private static String refusal(Opt option, String text) {
        Opt.Ranged bounds = (Opt.Ranged) option;
        return plain(net.minecraft.network.chat.Component.translatableWithFallback(
                "sandpaper.config.numberRefused",
                "%s is not a whole number between %s and %s. Leave this field to "
                        + "restore the set value.",
                text.isEmpty()
                        ? plain(net.minecraft.network.chat.Component.translatableWithFallback(
                                "sandpaper.config.emptyBox", "An empty box"))
                        : "\"" + text + "\"",
                Long.toString((long) bounds.min()),
                Long.toString((long) bounds.max())));
    }
    private static String colourRefusal(String text) {
        return plain(net.minecraft.network.chat.Component.translatableWithFallback(
                "sandpaper.config.colourRefused",
                "%s is not a colour. Use a name, or six or eight hex digits. "
                        + "Leave this field to restore the set colour.",
                text.isEmpty() ? "An empty box" : "\"" + text + "\""));
    }
    private void syncEditorRows() {
        if (!draggingSlider && (pendingRebuild || (!query.isEmpty() && rebuiltRevision != Opt.revision()))) {
            rebuild();
        }
    }
    public void commitEditing() {
        if (editingOption == null) {
            return;
        }
        syncEditorRows();
        if (editingOption == null) {
            return;
        }
        if (!editDirty || !editingOption.available()) {
            stopEditing();
            return;
        }
        if (editingOption.kind() == Kind.NUMBER) {
            if (numberAccepted(editingOption, editing)) {
                ((Opt.Ranged) editingOption).setNumber(Long.parseLong(editing));
                if (themed() && !query.isEmpty()) {
                    pendingRebuild = true;
                }
            }
            stopEditing();
            return;
        }
        Opt.Editable field = (Opt.Editable) editingOption;
        if (field.accepts(editing)) {
            field.setFromString(editing);
            if (themed() && !query.isEmpty()) {
                pendingRebuild = true;
            }
        }
        stopEditing();
    }
    public boolean charTyped(char c) {
        return codepointTyped(c);
    }
    public boolean codepointTyped(int codepoint) {
        noteChange();
        int units = Character.charCount(codepoint);
        if (searchFocused) {
            if (!typeable(codepoint)) {
                return true;
            }
            if (query.length() + units > FIELD_MAX) {
                return true;
            }
            query = query + Character.toString(codepoint);
            queryChanged();
            return true;
        }
        if (editingOption == null || !typeable(codepoint)) {
            return false;
        }
        if (editing.length() + units > FIELD_MAX) {
            return true;
        }
        editing = editing.substring(0, caret) + Character.toString(codepoint)
                + editing.substring(caret);
        caret += units;
        editDirty = true;
        return true;
    }
    public boolean backspace() {
        noteChange();
        if (searchFocused) {
            if (!query.isEmpty()) {
                query = query.substring(0, query.offsetByCodePoints(query.length(), -1));
                queryChanged();
            }
            return true;
        }
        if (editingOption == null || caret == 0) {
            return false;
        }
        int from = editing.offsetByCodePoints(caret, -1);
        editing = editing.substring(0, from) + editing.substring(caret);
        caret = from;
        editDirty = true;
        return true;
    }
    public boolean delete() {
        noteChange();
        if (editingOption == null || caret >= editing.length()) {
            return false;
        }
        editing = editing.substring(0, caret)
                + editing.substring(editing.offsetByCodePoints(caret, 1));
        editDirty = true;
        return true;
    }
    public boolean paste(String text) {
        noteChange();
        if (!pasteTarget()) {
            return false;
        }
        if (text == null || text.isEmpty()) {
            return false;
        }
        if (searchFocused) {
            String room = typeableRun(text, FIELD_MAX - query.length());
            if (!room.isEmpty()) {
                query = query + room;
                queryChanged();
            }
            return true;
        }
        String room = typeableRun(text, FIELD_MAX - editing.length());
        if (!room.isEmpty()) {
            editing = editing.substring(0, caret) + room + editing.substring(caret);
            caret += room.length();
            editDirty = true;
        }
        return true;
    }
    public boolean pasteTarget() {
        return searchFocused || editingOption != null;
    }
    private static String typeableRun(String text, int room) {
        if (room <= 0) {
            return "";
        }
        int kept = 0;
        if (text.length() <= room) {
            while (kept < text.length()) {
                int c = text.codePointAt(kept);
                if (!typeable(c)) {
                    break;
                }
                kept += Character.charCount(c);
            }
            if (kept == text.length()) {
                return text;
            }
        }
        StringBuilder out = new StringBuilder(Math.min(text.length(), room)).append(text, 0, kept);
        for (int i = kept; i < text.length() && out.length() < room; ) {
            int c = text.codePointAt(i);
            int units = Character.charCount(c);
            i += units;
            if (!typeable(c)) {
                continue;
            }
            if (out.length() + units > room) {
                break;
            }
            out.appendCodePoint(c);
        }
        return out.toString();
    }
    public String copy() {
        if (searchFocused) {
            return query.isEmpty() ? null : query;
        }
        return editingOption == null || editing.isEmpty() ? null : editing;
    }
    public String cut() {
        String taken = copy();
        if (taken == null) {
            return null;
        }
        noteChange();
        if (searchFocused) {
            query = "";
            queryChanged();
        } else {
            editing = "";
            caret = 0;
            editDirty = true;
        }
        return taken;
    }
    public void setQuery(String text) {
        this.query = text == null ? "" : typeableRun(text, FIELD_MAX);
        queryChanged();
    }
    public void moveCaret(int by) {
        noteChange();
        int at = Math.max(0, Math.min(editing.length(), caret));
        for (int step = by; step > 0 && at < editing.length(); step--) {
            at += Character.charCount(editing.codePointAt(at));
        }
        for (int step = by; step < 0 && at > 0; step++) {
            at -= Character.charCount(editing.codePointBefore(at));
        }
        caret = at;
    }
    public boolean caretHome() {
        if (editingOption == null) {
            return false;
        }
        noteChange();
        caret = 0;
        return true;
    }
    public boolean caretEnd() {
        if (editingOption == null) {
            return false;
        }
        noteChange();
        caret = editing.length();
        return true;
    }
    public boolean arrow(int dx, int dy) {
        noteChange();
        sync();
        if (editingOption != null && dx != 0) {
            moveCaret(dx);
            return true;
        }
        if (dy != 0) {
            if (focusZone == 0) {
                int target = nextShown(current, dy);
                if (sectionShown(target)) {
                    jumpPage(target);
                }
                return true;
            }
            moveFocus(dy);
            return true;
        }
        if (searchFocused || focusZone == 0 || focused == null
                || !focused.option.available()) {
            return false;
        }
        Opt option = focused.option;
        Object before = pendingOf(option);
        switch (focused.kind) {
            case SLIDER -> nudgeSlider(focused.option, dx);
            case ENUM -> cycle(focused.option, dx);
            case TOGGLE -> setBoolean(focused.option, dx > 0);
            default -> {
                return false;
            }
        }
        playStepIfChanged(option, before, dx > 0);
        return true;
    }
    private void moveFocus(int dy) {
        int size = entries.size();
        int at = -1;
        for (int i = 0; focused != null && i < size; i++) {
            if (entries.get(i) == focused) {
                at = i;
                break;
            }
        }
        int step = dy > 0 ? 1 : -1;
        long left = at < 0 ? 1 : Math.abs((long) dy);
        int i = at >= 0 ? at : step > 0 ? size - 1 : 0;
        int rows = 0;
        for (int walked = 0; left > 0; walked++) {
            if (walked == size) {
                if (rows == 0) {
                    return;
                }
                // One lap done; skip the other whole laps.
                left = (left - 1) % rows + 1;
                walked = 0;
                rows = 0;
            }
            i = Math.floorMod(i + step, size);
            if (!entries.get(i).isHeader()) {
                rows++;
                left--;
            }
        }
        Entry target = entries.get(i);
        Entry previous = focused;
        commitEditing();
        sync();
        target = rowFor(entries, target.option);
        if (target == null && previous != null) {
            target = rowFor(entries, previous.option);
        }
        if (target == null) {
            focused = null;
            focusZone = 0;
            searchFocused = false;
            current = settle(current);
            return;
        }
        focused = target;
        focusZone = 1;
        searchFocused = false;
        scrollTo(focused);
    }
    private void scrollTo(Entry e) {
        pinnedPage = -1;
        int view = viewHeight();
        int topLead = 0;
        if (specialSettings != null) {
            topLead = Math.max(0, settingsClipTop() + 2 - settingsListBase());
        }
        if (e.y - topLead < scroll) {
            scroll = e.y - topLead;
        } else if (e.y + e.h > scroll + view) {
            scroll = e.y + e.h - view;
        }
        clampScroll();
        if (sectionAt(scroll) != e.section) {
            scroll = clampOffset(sectionStart(e.section), maxScroll());
            if (e.y + e.h > scroll + view) {
                scroll = clampOffset(e.y + e.h - view, maxScroll());
            }
        }
        if (themed()) {
            themeSession.scrollPhysics().snapTo(scroll);
        }
        current = e.section;
    }
    private void leaveSearch() {
        if (searchFocused) {
            searchFocused = false;
            focusZone = focused == null ? 0 : 1;
        }
    }
    public boolean activate() {
        noteChange();
        sync();
        if (searchFocused) {
            leaveSearch();
            return true;
        }
        if (editingOption != null) {
            if (editingInvalid()) {
                return true;
            }
            commitEditing();
            return true;
        }
        if (focusZone == 0 || focused == null || !focused.option.available()) {
            return false;
        }
        Opt option = focused.option;
        Object before = pendingOf(option);
        Kind kind = focused.kind;
        switch (kind) {
            case TOGGLE -> toggle(focused.option);
            case ENUM -> cycle(focused.option, 1);
            case STRING, COLOUR, NUMBER -> startEditing(focused.option);
            case BUTTON -> {
                if (focused.option instanceof Opt.Action b) {
                    pressAction.run();
                    buttonAction.accept(b);
                }
            }
            default -> {
                return false;
            }
        }
        playStepIfChanged(option, before, kind != Kind.TOGGLE || Boolean.TRUE.equals(pendingOf(option)));
        return true;
    }
    public void cycleZone(int direction) {
        noteChange();
        focusZone = Math.floorMod(focusZone + (direction < 0 ? -1 : 1), 3);
        searchFocused = focusZone == 2;
        if (focusZone != 1) {
            commitEditing();
        }
    }
    public String narration() {
        sync();
        if (searchFocused) {
            return plain(net.minecraft.network.chat.Component.translatableWithFallback(
                    "sandpaper.config.searchNarration", "Search all mod settings. ")) + query;
        }
        if (pages.isEmpty()) {
            return plain(net.minecraft.network.chat.Component.translatableWithFallback(
                    "sandpaper.config.noSettings", "No settings on this screen"));
        }
        if (focused == null || focusZone == 0) {
            if (current < 0) {
                return emptyMessage;
            }
            return plain(pages.get(current).name())
                    + plain(net.minecraft.network.chat.Component.translatableWithFallback(
                            "sandpaper.config.sectionMark", " section, "))
                    + (current + 1)
                    + plain(net.minecraft.network.chat.Component.translatableWithFallback(
                            "sandpaper.config.sectionOf", " of "))
                    + pages.size();
        }
        Opt option = focused.option;
        String value = valueText(option);
        String told = plain(pages.get(focused.section).name()) + ", "
                + plain(option.name()) + ", " + value;
        if (!option.available()) {
            told = told + plain(net.minecraft.network.chat.Component.translatableWithFallback(
                    "sandpaper.config.unavailable", ", unavailable"));
        }
        return told;
    }
}

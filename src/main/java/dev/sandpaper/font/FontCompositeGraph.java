package dev.sandpaper.font;

import dev.sandpaper.font.FontSafetyGate.Bad;

final class FontCompositeGraph {
    static final int MAX_COMPONENTS_PER_GLYPH = 1024;
    static final int MAX_FACE_COMPONENTS = 131_072;
    private static final int MAX_DEPTH = 8;
    private static final int MAX_OUTLINE_COUNT = 0xFFFF;
    private static final int PARENT_SHIFT = 16;
    private static final int CHILD_SHIFT = 33;
    private static final int POINT_FIELD = 0x1FFFF;

    record Bounds(int simplePoints, int simpleContours, int compositePoints, int compositeContours,
            int components, int depth) {
    }

    private static final class Expansion {
        final int points;
        final int contours;
        final int components;
        final int depth;
        Expansion(int points, int contours, int components, int depth) {
            this.points = points;
            this.contours = contours;
            this.components = components;
            this.depth = depth;
        }
        int points() { return points; }
        int contours() { return contours; }
        int components() { return components; }
        int depth() { return depth; }
    }

    private static final Expansion EMPTY = new Expansion(0, 0, 0, 0);

    // Fields are unsigned 16 bit; point -1 stores 0.
    static long component(int glyph, int parentPoint, int childPoint) {
        return glyph | (long) (parentPoint + 1) << PARENT_SHIFT | (long) (childPoint + 1) << CHILD_SHIFT;
    }

    // Points and contours each fit 16 bits.
    static int shape(int points, int contours) {
        return points << 16 | contours;
    }

    private final int[] shapes;
    private final long[][] parts;
    private final boolean[] visiting;
    private final Expansion[] expansions;

    private FontCompositeGraph(int[] shapes, long[][] parts) {
        this.shapes = shapes;
        this.parts = parts;
        visiting = new boolean[shapes.length];
        expansions = new Expansion[shapes.length];
    }

    static Bounds measure(int[] shapes, long[][] parts) throws Bad {
        return new FontCompositeGraph(shapes, parts).measure();
    }

    private Bounds measure() throws Bad {
        int simplePoints = 0;
        int simpleContours = 0;
        int compositePoints = 0;
        int compositeContours = 0;
        int components = 0;
        int depth = 0;
        int faceComponents = 0;
        for (int glyph = 0; glyph < shapes.length; glyph++) {
            long[] own = parts[glyph];
            if (own == null) {
                simplePoints = Math.max(simplePoints, shapes[glyph] >>> 16);
                simpleContours = Math.max(simpleContours, shapes[glyph] & 0xFFFF);
            } else {
                Expansion result = visit(glyph, MAX_DEPTH);
                faceComponents += result.components();
                if (faceComponents > MAX_FACE_COMPONENTS) {
                    throw new Bad("face composite expansion budget");
                }
                compositePoints = Math.max(compositePoints, result.points());
                compositeContours = Math.max(compositeContours, result.contours());
                components = Math.max(components, own.length);
                depth = Math.max(depth, result.depth());
            }
        }
        return new Bounds(simplePoints, simpleContours, compositePoints, compositeContours, components, depth);
    }

    private Expansion visit(int glyph, int remaining) throws Bad {
        if (glyph < 0 || glyph >= shapes.length) {
            throw new Bad("composite glyph reference");
        }
        long[] own = parts[glyph];
        if (own == null && shapes[glyph] == 0) {
            return EMPTY;
        }
        if (visiting[glyph]) {
            throw new Bad("composite glyph cycle");
        }
        Expansion known = expansions[glyph];
        if (known != null) {
            if (known.depth() > remaining) {
                throw new Bad("composite glyph depth");
            }
            return known;
        }
        if (own == null) {
            Expansion simple = new Expansion(shapes[glyph] >>> 16, shapes[glyph] & 0xFFFF, 0, 0);
            expansions[glyph] = simple;
            return simple;
        }
        if (remaining == 0) {
            throw new Bad("composite glyph depth");
        }
        visiting[glyph] = true;
        Expansion result = expand(own, remaining);
        visiting[glyph] = false;
        expansions[glyph] = result;
        return result;
    }

    private Expansion expand(long[] entries, int remaining) throws Bad {
        int points = 0;
        int contours = 0;
        int components = 0;
        int depth = 0;
        for (long entry : entries) {
            Expansion child = visit((int) entry & 0xFFFF, remaining - 1);
            int parentPoint = (int) (entry >>> PARENT_SHIFT & POINT_FIELD) - 1;
            int childPoint = (int) (entry >>> CHILD_SHIFT & POINT_FIELD) - 1;
            if (parentPoint >= points || childPoint >= child.points()) {
                throw new Bad("composite glyph point reference");
            }
            points += child.points();
            contours += child.contours();
            components += 1 + child.components();
            if (components > MAX_COMPONENTS_PER_GLYPH || points > MAX_OUTLINE_COUNT || contours > MAX_OUTLINE_COUNT) {
                throw new Bad("composite glyph expansion budget");
            }
            depth = Math.max(depth, 1 + child.depth());
        }
        return new Expansion(points, contours, components, depth);
    }
}

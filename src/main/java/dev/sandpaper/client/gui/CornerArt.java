package dev.sandpaper.client.gui;

import java.util.Arrays;

// Corner art footprint from atlas alpha and frame draw math.
final class CornerArt {
    private static final int TILE = 160;
    private static final float PAD_X_RATIO = 0.05F;
    private static final float PAD_Y_RATIO = 0.00625F;
    private static final String MASK = ""
            + "1:9-9;2:9-12;3:9-16,30-31,39-42,56-67,76-80,87-90,107-113,130-132,139-144,156-158;4:10-21,30-32,"
            + "38-43,52-70,73-81,88-91,105-115,128-132,136-146,154-158;5:10-25,29-32,37-42,50-82,88-95,101-116,"
            + "123-123,127-130,135-149,152-156;6:10-26,30-32,36-40,48-82,89-117,122-123,126-129,134-155;7:11-28"
            + ",31-31,36-40,47-81,89-118,122-129,134-138,144-155;8:11-29,34-39,46-67,72-79,91-109,115-119,122-1"
            + "28,133-136,145-154;9:11-30,33-39,44-54,58-69,73-81,92-108,116-120,122-128,131-135,141-142,145-14"
            + "9,151-152;10:11-30,33-39,44-50,62-70,74-84,96-107,117-127,131-134,140-143,145-149;11:11-39,43-48"
            + ",63-70,75-86,96-101,103-107,111-112,117-127,130-134,140-143,145-148;12:11-39,42-46,56-57,65-71,7"
            + "6-88,97-100,104-107,110-113,118-126,129-133,140-148;13:12-38,41-45,50-51,56-60,66-72,76-93,104-1"
            + "07,110-114,118-126,129-132,140-147;14:12-38,41-44,48-52,55-61,67-73,77-94,104-114,118-125,128-13"
            + "2,141-146;15:12-38,40-43,46-61,68-73,77-80,82-96,105-114,118-131,142-145;16:12-38,40-43,45-62,68"
            + "-74,78-80,83-90,93-97,100-100,105-113,118-131;17:13-37,39-62,69-74,78-80,84-92,100-101,106-112,1"
            + "17-129;18:13-61,69-75,78-79,85-94,100-104,108-110,117-128;19:14-64,69-75,78-78,86-96,98-104,116-"
            + "128;20:14-64,69-75,87-90,92-99,102-103,115-127;21:15-64,69-75,88-100,114-126;22:10-64,69-75,88-1"
            + "04,111-124;23:9-65,69-75,81-84,89-123;24:11-65,69-75,80-85,89-122;25:12-65,69-75,80-85,89-96,99-"
            + "121;26:16-44,48-63,69-74,79-84,88-97,103-117;27:15-43,49-63,68-74,80-83,88-91,93-98,106-114;28:1"
            + "5-43,49-62,67-74,78-91,95-99;29:13-43,49-52,54-61,67-73,77-90;30:12-44,49-53,55-60,66-73,76-76,8"
            + "1-90;31:11-22,24-45,49-53,57-57,65-72,82-89;32:10-19,23-45,49-54,63-71,84-87;33:10-13,21-45,50-5"
            + "7,61-71;34:10-13,20-46,50-70;35:10-12,18-48,51-69;36:11-12,17-32,37-49,52-67;37:16-21,23-31,37-4"
            + "9,53-65;38:15-20,22-30,38-38,40-49,55-63;39:15-19,21-30,38-38,41-49;40:14-18,21-30,42-50;41:13-1"
            + "7,20-30,35-37,44-50;42:13-17,20-40,45-50;43:12-16,20-41,48-51;44:12-16,20-43,51-51;45:11-16,20-3"
            + "5,37-44,52-52;46:11-16,21-36,39-44;47:10-16,21-37,39-45;48:10-16,22-37,40-45;49:10-16,20-37,40-4"
            + "5;50:10-16,20-38,40-45;51:10-16,20-37,40-45;52:10-16,20-37,40-45;53:10-17,21-36,40-45;54:10-17,2"
            + "1-36,40-45;55:10-18,22-35,40-45;56:10-18,24-25,27-34,39-45;57:10-19,27-33,38-44;58:10-20,28-29,3"
            + "7-44;59:10-21,36-43;60:10-23,35-43;61:11-26,32-42;62:11-41;63:11-41;64:12-16,18-40;65:12-16,20-3"
            + "9;66:12-17,21-37;67:11-18,23-35;68:11-19,26-33;69:11-20,37-38;70:11-21,36-37;71:11-25,35-37;72:1"
            + "1-26,35-37;73:11-19,21-25,33-37;74:12-14,16-19,22-25,31-37;75:13-13,16-20,30-37;76:17-21,30-38;7"
            + "7:17-22,30-38;78:17-23,30-39;79:18-24,30-34,36-39;80:11-11,18-25,32-33,36-39;81:11-12,19-26,36-3"
            + "9;82:11-13,19-29,34-38;83:11-14,20-38;84:11-15,20-37;85:11-16,20-36;86:11-16,19-27,30-34;87:11-1"
            + "6,19-23,25-28,30-34;88:13-17,20-23,26-35;89:13-18,21-24,27-35;90:14-18,21-24,27-35;91:14-19,22-2"
            + "3,27-35;92:14-19,22-23,27-31,33-35;93:13-19,23-23,28-32,35-35;94:13-18,26-26,28-32;95:13-18,26-2"
            + "6,29-32;96:12-18,26-27,29-33;97:12-18,26-27,30-33;98:11-22,27-28,30-33;99:11-23,27-28,30-34;100:"
            + "11-24,27-27,30-34;101:11-25,30-34;102:10-16,21-25,30-34;103:10-15,21-25,30-34;104:10-15,19-25,30"
            + "-34;105:10-14,19-25,30-34;106:10-14,19-25,30-34;107:10-15,19-24,29-34;108:11-15,20-23,29-34;109:"
            + "11-15,28-34;110:11-16,27-34;111:12-17,26-34;112:13-33;113:14-33;114:15-33;115:15-32;116:14-32;11"
            + "7:13-31;118:13-25,27-31;119:15-24,27-30;120:15-22,26-30;121:14-21,26-29;122:13-19,25-28;123:12-1"
            + "7,24-27;124:11-16,22-26;125:11-15,21-25;126:11-14,20-25;127:11-13,19-24;128:11-12,18-23;129:17-2"
            + "2;130:16-20;131:15-19;132:14-17;133:13-17;134:12-16;135:11-16;136:11-15;137:11-15,19-21;138:10-1"
            + "4,18-23;139:10-14,18-23;140:10-14,17-24;141:10-15,18-24;142:11-16,20-24;143:11-24;144:11-23;145:"
            + "12-23;146:12-22;147:13-21;148:14-17;149:14-17;150:14-18;151:14-18;152:14-18;153:14-17;154:14-17;"
            + "155:14-16;156:13-15;157:13-14";
    private static final boolean[] ALPHA = new boolean[TILE * TILE];

    static {
        for (String row : MASK.split(";")) {
            int colon = row.indexOf(':');
            int y = Integer.parseInt(row.substring(0, colon));
            for (String run : row.substring(colon + 1).split(",")) {
                int dash = run.indexOf('-');
                int x0 = Integer.parseInt(run.substring(0, dash));
                int x1 = Integer.parseInt(run.substring(dash + 1));
                for (int x = x0; x <= x1; x++) {
                    ALPHA[y * TILE + x] = true;
                }
            }
        }
    }

    private CornerArt() {
    }

    // Normalized local rectangles per quadrant, outward corner at zero.
    static int[] rects(int corner, int quadrant) {
        int size = Math.max(1, corner);
        int padX = Math.round(TILE * PAD_X_RATIO);
        int padY = Math.round(TILE * PAD_Y_RATIO);
        int sourceW = TILE - padX;
        int sourceH = TILE - 2 * padY;
        int drawW = Math.max(1, Math.round((float) size * sourceW / TILE));
        int drawH = Math.max(1, Math.round((float) size * sourceH / TILE));
        boolean right = (quadrant & 1) != 0;
        boolean bottom = (quadrant & 2) != 0;
        int[] out = new int[drawH * (drawW + 1) * 2];
        int count = 0;
        for (int ly = 0; ly < drawH; ly++) {
            int dy = bottom ? drawH - 1 - ly : ly;
            int ry0 = Math.max(0, (int) Math.floor((double) dy * sourceH / drawH));
            int ry1 = Math.min(sourceH, (int) Math.ceil((double) (dy + 1) * sourceH / drawH));
            int start = -1;
            for (int lx = 0; lx <= drawW; lx++) {
                boolean hit = false;
                if (lx < drawW) {
                    int dx = right ? drawW - 1 - lx : lx;
                    int rx0 = Math.max(0, (int) Math.floor((double) dx * sourceW / drawW));
                    int rx1 = Math.min(sourceW, (int) Math.ceil((double) (dx + 1) * sourceW / drawW));
                    for (int ry = ry0; ry < ry1 && !hit; ry++) {
                        int ty = bottom ? sourceH - 1 - ry : ry;
                        for (int rx = rx0; rx < rx1; rx++) {
                            int tx = right ? sourceW - 1 - rx : rx;
                            if (ALPHA[(padY + ty) * TILE + padX + tx]) {
                                hit = true;
                                break;
                            }
                        }
                    }
                }
                if (hit && start < 0) {
                    start = lx;
                } else if (!hit && start >= 0) {
                    out[count++] = start;
                    out[count++] = ly;
                    out[count++] = lx - start;
                    out[count++] = 1;
                    start = -1;
                }
            }
        }
        return Arrays.copyOf(out, count);
    }

    // Minimal side insets clearing every opaque footprint pixel.
    static void insets(int corner, int[] out) {
        int size = Math.max(1, corner);
        int padX = Math.round(TILE * PAD_X_RATIO);
        int padY = Math.round(TILE * PAD_Y_RATIO);
        int sourceW = TILE - padX;
        int sourceH = TILE - 2 * padY;
        int drawW = Math.max(1, Math.round((float) size * sourceW / TILE));
        int[] topLeft = profile(rects(size, 0), drawW);
        int[] bottomLeft = profile(rects(size, 2), drawW);
        int[] topRight = profile(rects(size, 1), drawW);
        int[] bottomRight = profile(rects(size, 3), drawW);
        int bestL = 0;
        int bestR = 0;
        int bestT = 0;
        int bestB = 0;
        int bestCost = Integer.MAX_VALUE;
        for (int left = 0; left <= drawW; left++) {
            for (int right = 0; right <= drawW; right++) {
                int top = Math.max(topLeft[left], topRight[right]);
                int bottom = Math.max(bottomLeft[left], bottomRight[right]);
                int cost = left + right + top + bottom;
                if (cost < bestCost) {
                    bestCost = cost;
                    bestL = left;
                    bestR = right;
                    bestT = top;
                    bestB = bottom;
                }
            }
        }
        out[0] = bestL;
        out[1] = bestR;
        out[2] = bestT;
        out[3] = bestB;
    }

    private static int[] profile(int[] rects, int drawW) {
        int[] needed = new int[drawW + 1];
        for (int i = 0; i < rects.length; i += 4) {
            int lx = rects[i];
            int ly = rects[i + 1];
            int w = rects[i + 2];
            int h = rects[i + 3];
            int reach = Math.min(drawW, lx + w - 1);
            for (int m = 0; m <= reach; m++) {
                if (ly + h > needed[m]) {
                    needed[m] = ly + h;
                }
            }
        }
        return needed;
    }
}

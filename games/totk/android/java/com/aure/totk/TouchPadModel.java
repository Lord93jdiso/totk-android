package com.aure.totk;

/** Geometry and axis maths of the on-screen controller, with no Android types so the host tests can run it
 * (games/totk/tests/touch/TouchPadProbe.java and tests/test_android_touch.py). The layout is TOTKDroid's classic
 * scheme: u = height / 100, both sticks float where a finger lands, the face buttons sit in a diamond on the right,
 * the d-pad mirrors it on the left, the shoulders run along the top and the stick clicks sit in the bottom corners. */
public final class TouchPadModel {
    private TouchPadModel() { }

    /** Switch button bits, the same order as runtime/frontend_android.c's SW_* enum. */
    public static final int A = 0, B = 1, X = 2, Y = 3, LS = 4, RS = 5, L = 6, R = 7, ZL = 8, ZR = 9,
            PLUS = 10, MINUS = 11, LEFT = 12, UP = 13, RIGHT = 14, DOWN = 15;
    /** Camera modes from the menu. */
    public static final int STICK = 0, DRAG = 1;

    public static final int NONE = -1, LEFT_STICK = -2, RIGHT_STICK = -3;

    /** One hit target: a circle (radius), a rectangle (halfWidth/halfHeight), or a stick area. */
    public static final class Control {
        public final float x, y, radius, halfWidth, halfHeight;
        public final int bit;
        public final String label;
        public final boolean rect;

        Control(float x, float y, float radius, float halfWidth, float halfHeight, int bit, String label, boolean rect) {
            this.x = x; this.y = y; this.radius = radius; this.halfWidth = halfWidth; this.halfHeight = halfHeight;
            this.bit = bit; this.label = label; this.rect = rect;
        }
        public boolean hit(float px, float py) {
            if (rect) return Math.abs(px - x) <= halfWidth && Math.abs(py - y) <= halfHeight;
            float dx = px - x, dy = py - y, r = radius * 1.25f;   // thumbs, not precise fingertips
            return dx * dx + dy * dy <= r * r;
        }
    }

    public static final class Layout {
        public final float width, height, unit, stickRadius, leftX, leftY, rightX, rightY;
        public final float leftStickRadius, rightStickRadius;
        public final Control[] controls;
        Layout(float width, float height, float unit, float stickRadius, float leftX, float leftY, float rightX,
               float rightY, float leftStickRadius, float rightStickRadius, Control[] controls) {
            this.width = width; this.height = height; this.unit = unit; this.stickRadius = stickRadius;
            this.leftX = leftX; this.leftY = leftY; this.rightX = rightX; this.rightY = rightY;
            this.leftStickRadius = leftStickRadius; this.rightStickRadius = rightStickRadius; this.controls = controls;
        }
    }

    /** Build the fixed controls for a landscape surface of w x h pixels. */
    public static Layout layout(float w, float h) {
        float u = h / 100f;
        float radius = h * 0.13f, button = 7.5f * u;
        float lx = 22 * u, rx = w - 24 * u, sy = h - 27 * u, d = 13 * u;   // stick rests and face-button diamond
        float px = 15 * u, py = h - 58 * u, dg = 7.5f * u;                 // d-pad diamond above the left stick
        Control[] c = {
            new Control(rx + d, sy, button, 0, 0, A, "A", false),
            new Control(rx, sy + d, button, 0, 0, B, "B", false),
            new Control(rx, sy - d, button, 0, 0, X, "X", false),
            new Control(rx - d, sy, button, 0, 0, Y, "Y", false),
            new Control(11.5f * u, 20 * u, 0, 7.5f * u, 3.5f * u, L, "L", true),
            new Control(11.5f * u, 10 * u, 0, 7.5f * u, 3.5f * u, ZL, "ZL", true),
            new Control(w - 11.5f * u, 20 * u, 0, 7.5f * u, 3.5f * u, R, "R", true),
            new Control(w - 11.5f * u, 10 * u, 0, 7.5f * u, 3.5f * u, ZR, "ZR", true),
            new Control(w / 2 - 9 * u, h - 7 * u, 4.5f * u, 0, 0, MINUS, "−", false),
            new Control(w / 2 + 9 * u, h - 7 * u, 4.5f * u, 0, 0, PLUS, "+", false),
            new Control(px, py - dg, 3.8f * u, 0, 0, UP, "▲", false),
            new Control(px, py + dg, 3.8f * u, 0, 0, DOWN, "▼", false),
            new Control(px - dg, py, 3.8f * u, 0, 0, LEFT, "◀", false),
            new Control(px + dg, py, 3.8f * u, 0, 0, RIGHT, "▶", false),
            new Control(40 * u, h - 8 * u, 4.5f * u, 0, 0, LS, "L3", false),
            new Control(w - 50 * u, h - 8 * u, 4.5f * u, 0, 0, RS, "R3", false),
        };
        return new Layout(w, h, u, radius, 22 * u, sy, w - 64 * u, sy, radius, radius, c);
    }

    /** The classic layout with the player's saved positions and sizes applied. */
    public static Layout layout(float w, float h, TouchLayout custom) {
        return custom == null ? layout(w, h) : custom.apply(w, h);
    }

    /** The control under a point: a button bit, a stick area, or NONE. The left stick takes the whole left half, the
     * right one the whole right half, exactly like TOTKDroid's larger touch areas. */
    public static int hit(Layout layout, float x, float y) {
        for (int i = layout.controls.length - 1; i >= 0; i--)
            if (layout.controls[i].hit(x, y)) return layout.controls[i].bit;
        if (x < layout.width / 2) return LEFT_STICK;
        if (x >= layout.width / 2) return RIGHT_STICK;
        return NONE;
    }

    /** 0 -> 0.5x, 50 -> 2x, 100 -> 10x, smoothly. Used for both camera modes; the old 0.25..4 range turned too slowly. */
    public static float sensitivity(int value) {
        float v = Math.max(0, Math.min(100, value)) / 50f;
        return v <= 1 ? 0.5f + 1.5f * v : 2f * (float) Math.pow(5.0, v - 1);
    }

    /** A held stick's tilt: dx is right, dy is down (Android), so up is positive in the returned y axis. The magnitude
     * is scaled by the camera sensitivity and capped at full tilt; the direction is unchanged. */
    public static int[] stickAxes(float dx, float dy, float radius, float sensitivity) {
        float nx = dx / radius, ny = -dy / radius;
        float m = (float) Math.hypot(nx, ny);
        if (m < 0.0001f || radius <= 0) return new int[]{0, 0};
        float tilt = Math.min(1f, m * sensitivity) / m;
        return new int[]{clamp(nx * tilt * 32767f), clamp(ny * tilt * 32767f)};
    }

    /** The drag camera's sample (TOTKDroid's touch_controls.mm drag_frame): a drag of 80 % of the screen height per
     * second, divided by sensitivity, is full tilt. out[0] is right, out[1] is up. */
    public static float[] dragVelocity(float dx, float dy, float dt, float height, float sensitivity) {
        float full = Math.max(1f, height * 0.8f / Math.max(0.01f, sensitivity));
        float safe = dt > 0 && dt < 0.25f ? dt : 1f / 30f;
        float vx = (dx / safe) / full, vy = (-dy / safe) / full;
        if (vx == 0) vx = 0; if (vy == 0) vy = 0;   // no negative zero in the state we send to native
        return new float[]{vx, vy};
    }

    /** Smooth two frames of a drag, then map speed to the stick: below the game's dead zone the camera is still. */
    public static float smooth(float previous, float sample) { return 0.5f * previous + 0.5f * sample; }
    public static int[] dragAxes(float vx, float vy) {
        float m = (float) Math.hypot(vx, vy);
        if (m < 0.01f) return new int[]{0, 0};
        float out = Math.min(1f, 0.15f + 0.85f * m), k = out / m;
        return new int[]{clamp(vx * k * 32767f), clamp(vy * k * 32767f)};
    }

    private static int clamp(float v) {
        return (int) Math.max(-32767, Math.min(32767, Math.round(v)));
    }
}

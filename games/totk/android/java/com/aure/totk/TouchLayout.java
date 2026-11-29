package com.aure.totk;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** The player's saved touch layout: a position (as a fraction of the screen) and a size multiplier per control, plus
 * the two sticks' resting places. Plain Java and a tiny line format in <files>/touch_layout.txt, written by the in-game
 * editor and read by both the editor and the pad, so no Android or menu process ownership is involved. */
public final class TouchLayout {
    public static final String KEY_LEFT_STICK = "STICK_L", KEY_RIGHT_STICK = "STICK_R";

    public static final class Entry {
        public float x, y, scale;
        Entry(float x, float y, float scale) { this.x = x; this.y = y; this.scale = scale; }
    }

    private final Map<String, Entry> entries = new HashMap<>();

    public static TouchLayout parse(String text) {
        TouchLayout layout = new TouchLayout();
        if (text == null) return layout;
        for (String line : text.split("\\r?\\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#") || s.startsWith("v=")) continue;
            int eq = s.indexOf('=');
            if (eq <= 0) continue;
            String[] parts = s.substring(eq + 1).split(",");
            if (parts.length != 3) continue;
            try {
                layout.set(s.substring(0, eq), Float.parseFloat(parts[0]), Float.parseFloat(parts[1]), Float.parseFloat(parts[2]));
            } catch (NumberFormatException bad) {
                // A truncated hand-edited line is ignored; every other entry survives.
            }
        }
        return layout;
    }

    /** One line per control: key=x,y,scale. Anything unparseable falls back to the classic layout. */
    public String serialize() {
        StringBuilder out = new StringBuilder("v=1\n");
        for (Map.Entry<String, Entry> e : entries.entrySet())
            out.append(String.format(Locale.US, "%s=%.4f,%.4f,%.3f\n", e.getKey(), e.getValue().x, e.getValue().y, e.getValue().scale));
        return out.toString();
    }

    public void set(String key, float x, float y, float scale) {
        if (key == null || key.isEmpty()) return;
        entries.put(key, new Entry(clamp(x, 0.02f, 0.98f), clamp(y, 0.02f, 0.98f), clamp(scale, 0.5f, 2f)));
    }
    public void remove(String key) { entries.remove(key); }
    public Entry get(String key) { return entries.get(key); }
    public boolean isEmpty() { return entries.isEmpty(); }
    public TouchLayout copy() {
        TouchLayout copy = new TouchLayout();
        for (Map.Entry<String, Entry> e : entries.entrySet()) copy.set(e.getKey(), e.getValue().x, e.getValue().y, e.getValue().scale);
        return copy;
    }

    /** Build the classic layout with the player's overrides applied. */
    public TouchPadModel.Layout apply(float w, float h) {
        TouchPadModel.Layout base = TouchPadModel.layout(w, h);
        TouchPadModel.Control[] controls = new TouchPadModel.Control[base.controls.length];
        for (int i = 0; i < controls.length; i++) {
            TouchPadModel.Control old = base.controls[i];
            Entry e = entries.get(old.label);
            controls[i] = e == null ? old : new TouchPadModel.Control(e.x * w, e.y * h,
                    old.radius * e.scale, old.halfWidth * e.scale, old.halfHeight * e.scale,
                    old.bit, old.label, old.rect);
        }
        float leftX = base.leftX, leftY = base.leftY, rightX = base.rightX, rightY = base.rightY;
        float leftR = base.leftStickRadius, rightR = base.rightStickRadius;
        Entry left = entries.get(KEY_LEFT_STICK), right = entries.get(KEY_RIGHT_STICK);
        if (left != null) { leftX = left.x * w; leftY = left.y * h; leftR = base.stickRadius * left.scale; }
        if (right != null) { rightX = right.x * w; rightY = right.y * h; rightR = base.stickRadius * right.scale; }
        return new TouchPadModel.Layout(w, h, base.unit, base.stickRadius, leftX, leftY, rightX, rightY,
                leftR, rightR, controls);
    }

    private static float clamp(float value, float lo, float hi) { return Math.max(lo, Math.min(hi, value)); }
}

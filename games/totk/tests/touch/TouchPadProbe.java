package com.aure.totk;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Host driver for tests/test_android_touch.py: one command per line, one answer line per command. The model is the
 * same class the Android overlay uses, but has no Android dependencies, so it runs on a plain JVM. */
public final class TouchPadProbe {
    public static void main(String[] args) throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        for (String line; (line = in.readLine()) != null;) {
            String[] w = line.trim().split("\\s+");
            String answer;
            switch (w[0]) {
                case "layout": {
                    TouchPadModel.Layout l = TouchPadModel.layout(Float.parseFloat(w[1]), Float.parseFloat(w[2]));
                    StringBuilder b = new StringBuilder();
                    b.append(String.format(Locale.US, "unit=%.3f radius=%.3f left=%.3f,%.3f right=%.3f,%.3f controls=%d",
                            l.unit, l.stickRadius, l.leftX, l.leftY, l.rightX, l.rightY, l.controls.length));
                    for (TouchPadModel.Control c : l.controls)
                        b.append(String.format(Locale.US, " %s=%.3f,%.3f", c.label, c.x, c.y));
                    answer = b.toString();
                    break;
                }
                case "hit":
                    answer = String.valueOf(TouchPadModel.hit(TouchPadModel.layout(Float.parseFloat(w[1]), Float.parseFloat(w[2])),
                            Float.parseFloat(w[3]), Float.parseFloat(w[4])));
                    break;
                case "sens":
                    answer = String.format(Locale.US, "%.6f", TouchPadModel.sensitivity(Integer.parseInt(w[1])));
                    break;
                case "stick": {
                    int[] a = TouchPadModel.stickAxes(Float.parseFloat(w[1]), Float.parseFloat(w[2]), Float.parseFloat(w[3]),
                            Float.parseFloat(w[4]));
                    answer = a[0] + "," + a[1];
                    break;
                }
                case "drag": {
                    float[] a = TouchPadModel.dragVelocity(Float.parseFloat(w[1]), Float.parseFloat(w[2]), Float.parseFloat(w[3]),
                            Float.parseFloat(w[4]), Float.parseFloat(w[5]));
                    answer = String.format(Locale.US, "%.6f,%.6f", a[0], a[1]);
                    break;
                }
                case "axes": {
                    int[] a = TouchPadModel.dragAxes(Float.parseFloat(w[1]), Float.parseFloat(w[2]));
                    answer = a[0] + "," + a[1];
                    break;
                }
                case "smooth":
                    answer = String.format(Locale.US, "%.6f", TouchPadModel.smooth(Float.parseFloat(w[1]), Float.parseFloat(w[2])));
                    break;
                case "custom": {   // custom w h KEY=x,y,scale ...
                    float cw = Float.parseFloat(w[1]), ch = Float.parseFloat(w[2]);
                    TouchLayout custom = new TouchLayout();
                    for (int i = 3; i < w.length; i++) {
                        String[] kv = w[i].split("="), v = kv[1].split(",");
                        custom.set(kv[0], Float.parseFloat(v[0]), Float.parseFloat(v[1]), Float.parseFloat(v[2]));
                    }
                    TouchPadModel.Layout l = custom.apply(cw, ch);
                    answer = String.format(Locale.US, "left=%.3f,%.3f,%.3f right=%.3f,%.3f,%.3f",
                            l.leftX, l.leftY, l.leftStickRadius, l.rightX, l.rightY, l.rightStickRadius);
                    for (TouchPadModel.Control c : l.controls)
                        if (c.label.equals("A") || c.label.equals("L"))
                            answer += String.format(Locale.US, " %s=%.3f,%.3f,%.3f", c.label, c.x, c.y,
                                    c.rect ? c.halfWidth : c.radius);
                    answer += " empty=" + custom.isEmpty();
                    break;
                }
                case "roundtrip": {   // roundtrip KEY=x,y,scale ...
                    TouchLayout first = new TouchLayout();
                    for (int i = 1; i < w.length; i++) {
                        String[] kv = w[i].split("="), v = kv[1].split(",");
                        first.set(kv[0], Float.parseFloat(v[0]), Float.parseFloat(v[1]), Float.parseFloat(v[2]));
                    }
                    String text = first.serialize();
                    TouchLayout second = TouchLayout.parse(text);
                    answer = second.serialize().equals(text) && TouchLayout.parse("v=1\nbad\n").isEmpty() ? "ok" : "bad " + text;
                    break;
                }
                default: answer = "unknown command " + w[0];
            }
            System.out.println(answer);
        }
    }
}

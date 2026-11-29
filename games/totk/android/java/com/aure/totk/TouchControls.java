package com.aure.totk;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

/** TOTKDroid's classic on-screen controller as an Android panel window over the game. NativeActivity takes the
 * activity's surface and input queue, so a view inside that window is never drawn and never receives touch; a
 * TYPE_APPLICATION_PANEL child of the activity's window token is. No native renderer is touched: the pad sends its
 * state through TotkActivity's JNI entry points, where frontend_android.c merges it with the physical controller.
 * The three menu options, an optional saved layout and the editor flag are read from private files on every resume. */
final class TouchControls {
    interface Sink {
        void set(int buttons, int lx, int ly, int rx, int ry);
        void clear();
    }

    private static final String TAG = "TotkTouch";
    private final Activity activity;
    private final Sink sink;
    private final Runnable openMenu;
    private final WindowManager windows;
    private final InputManager inputs;
    private final Vibrator vibrator;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final InputManager.InputDeviceListener deviceListener = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) { updateGamepad(); }
        @Override public void onInputDeviceRemoved(int id) { updateGamepad(); }
        @Override public void onInputDeviceChanged(int id) { updateGamepad(); }
    };
    private boolean enabled, focused, attached, gamepad, editRequested;
    private int cameraMode = TouchPadModel.STICK, sensitivity = 50, haptics = 1;
    private float sensitivityScale = 1f;
    private TouchLayout custom = new TouchLayout();
    private PadView view;

    TouchControls(Activity activity, Sink sink, Runnable openMenu) {
        this.activity = activity;
        this.sink = sink;
        this.openMenu = openMenu;
        windows = activity.getWindowManager();
        inputs = (InputManager) activity.getSystemService(Context.INPUT_SERVICE);
        vibrator = (Vibrator) activity.getSystemService(Context.VIBRATOR_SERVICE);
        if (inputs != null) inputs.registerInputDeviceListener(deviceListener, handler);
        gamepad = gamepadConnected();
    }

    /** Re-read the menu's options, the saved layout and the editor flag. Safe on every resume. */
    void configure() {
        Map<String, String> values = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new FileReader(new File(activity.getFilesDir(), "settings.env")))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).trim();
                if (key.startsWith("TOTK_TOUCH")) values.put(key, line.substring(eq + 1).trim());
            }
        } catch (IOException | SecurityException absent) {
            // No menu file yet: an absent file is the shipping default (no touch layer).
        }
        boolean on = "1".equals(values.get("TOTK_TOUCH"));
        int mode = "drag".equals(values.get("TOTK_TOUCH_CAMERA")) ? TouchPadModel.DRAG : TouchPadModel.STICK;
        int sens = number(values.get("TOTK_TOUCH_SENS"), 50);
        String haptic = values.get("TOTK_TOUCH_HAPTICS");
        int strength = haptic == null ? 1 : haptic.equals("off") ? 0 : haptic.equals("normal") ? 2 : haptic.equals("strong") ? 3 : 1;
        enabled = on; cameraMode = mode; sensitivity = sens; haptics = strength;
        sensitivityScale = TouchPadModel.sensitivity(sens);
        try {
            custom = TouchLayout.parse(new String(Files.readAllBytes(new File(activity.getFilesDir(), "touch_layout.txt").toPath()),
                    StandardCharsets.UTF_8));
        } catch (IOException | SecurityException absent) { custom = new TouchLayout(); }
        File flag = new File(activity.getFilesDir(), "touch_edit.txt");
        if (flag.isFile()) {
            editRequested = on;
            if (!flag.delete()) Log.w(TAG, "could not consume the layout-edit flag");
        }
        if (view != null) {
            view.configure(mode, sensitivityScale, haptics, custom);
            view.invalidate();
        }
        // The menu's Edit row works on a live game too: its flag is consumed here, after resume, without a restart.
        if (editRequested && attached && view != null) { view.enterEdit(custom); editRequested = false; }
        if (!on) detach();
        else if (focused) attach();
    }

    private static int number(String text, int fallback) {
        try {
            int value = Integer.parseInt(text);
            return value >= 0 && value <= 100 ? value : fallback;
        } catch (NumberFormatException | NullPointerException bad) {
            return fallback;
        }
    }

    /** The game window is usually not added yet during onCreate; onWindowFocusChanged is the first safe point. */
    void focus(boolean hasFocus) {
        focused = hasFocus;
        if (!hasFocus) detach();
        else if (enabled) attach();
    }
    void resume() { if (enabled && focused) attach(); }
    void pause() { focus(false); }
    void destroy() {
        if (inputs != null) inputs.unregisterInputDeviceListener(deviceListener);
        detach();
        view = null;
    }

    private void attach() {
        if (attached || !enabled || !focused || activity.isFinishing()) return;
        View decor = activity.getWindow().getDecorView();
        if (decor.getWindowToken() == null) return;
        if (view == null) view = new PadView(activity);
        view.gamepad(gamepad);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.token = decor.getWindowToken();
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.setTitle("TotK touch controls");
        lp.setFitInsetsTypes(0);              // the game is fullscreen: no system-bar inset on the control layout
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        try {
            windows.addView(view, lp);
            attached = true;
            if (editRequested) { view.enterEdit(custom); editRequested = false; }
        } catch (RuntimeException failed) {
            Log.w(TAG, "could not show the on-screen controls", failed);
            view.release();
        }
    }

    private void detach() {
        if (view != null) { view.exitEdit(false); view.release(); }
        if (attached) {
            attached = false;
            try { windows.removeViewImmediate(view); }
            catch (RuntimeException failed) { Log.w(TAG, "could not remove the on-screen controls", failed); }
        }
        sink.clear();   // no button or stick may stay held across focus loss
    }

    private void saveLayout(TouchLayout layout) {
        custom = layout.copy();
        try {
            File file = new File(activity.getFilesDir(), "touch_layout.txt");
            Files.write(file.toPath(), custom.serialize().getBytes(StandardCharsets.UTF_8));
        } catch (IOException failed) { Log.w(TAG, "could not save the touch layout", failed); }
    }

    private boolean gamepadConnected() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(id);
            int sources = device == null ? 0 : device.getSources();
            if ((sources & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK)) != 0) return true;
        }
        return false;
    }

    private void updateGamepad() {
        boolean now = gamepadConnected();
        if (now == gamepad) return;
        gamepad = now;
        if (view != null) view.gamepad(now);
    }

    /** The actual control layer. All its state is UI-thread only; the native side protects its own copy with a mutex. */
    private final class PadView extends View {
        private static final int INK = 0x66ffffff, FILL = 0x26ffffff, LIME = 0xffd4ea74, PRESSED = 0x88d4ea74;
        private static final int BUTTON = 0, LEFT = 1, RIGHT = 2, DRAG = 3;
        private static final int EDIT_SAVE = 100, EDIT_DEFAULT = 101, EDIT_CANCEL = 102, EDIT_SMALLER = 103, EDIT_BIGGER = 104;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Map<Integer, Finger> fingers = new HashMap<>();
        private int leftId = -1, rightId = -1, dragId = -1, buttons, lx, ly, rx, ry, lastButtons;
        private float dragX, dragY, dragVx, dragVy;
        private long lastFrameNanos;
        private boolean concealed, framePosted, editing, draggingControl;
        private int selected = -1;
        private TouchLayout customLayout = new TouchLayout(), originalLayout = new TouchLayout();
        private final Runnable hide = () -> {
            if (!fingers.isEmpty() || editing) return;
            concealed = true;
            release();
            send();
            invalidate();
        };
        private final Choreographer.FrameCallback frame = new Choreographer.FrameCallback() {
            @Override public void doFrame(long nanos) {
                if (dragId < 0 || editing) { framePosted = false; return; }
                float dt = lastFrameNanos == 0 ? 1f / 30f : (nanos - lastFrameNanos) / 1e9f;
                lastFrameNanos = nanos;
                float[] v = TouchPadModel.dragVelocity(dragX, dragY, dt, Math.max(1f, getHeight()), sensitivityScale);
                dragX = dragY = 0;
                dragVx = TouchPadModel.smooth(dragVx, v[0]);
                dragVy = TouchPadModel.smooth(dragVy, v[1]);
                int[] axes = TouchPadModel.dragAxes(dragVx, dragVy);
                rx = axes[0]; ry = axes[1];
                send();
                Choreographer.getInstance().postFrameCallback(this);
            }
        };
        private static final class Finger {
            int mode, bit;
            float ox, oy, x, y;
        }
        PadView(Activity context) {
            super(context);
            setWillNotDraw(false);
        }

        void configure(int mode, float scale, int hapticStrength, TouchLayout saved) {
            cameraMode = mode; sensitivityScale = scale; haptics = hapticStrength;
            if (!editing) customLayout = saved.copy();
        }

        void gamepad(boolean connected) {
            if (connected && fingers.isEmpty() && !editing) {
                concealed = true;
                release();
                send();
            } else if (!connected) concealed = false;
            invalidate();
        }

        void release() {
            fingers.clear();
            leftId = rightId = dragId = -1;
            buttons = lx = ly = rx = ry = lastButtons = 0;
            dragX = dragY = dragVx = dragVy = 0;
            lastFrameNanos = 0;
        }

        void enterEdit(TouchLayout saved) {
            editing = true; concealed = false;
            originalLayout = saved.copy(); customLayout = saved.copy();
            draggingControl = false; selected = -1;
            leftId = rightId = dragId = -1; fingers.clear();
            buttons = lx = ly = rx = ry = lastButtons = 0;
            dragX = dragY = dragVx = dragVy = 0;
            sink.clear();
            removeCallbacks(hide);
            invalidate();
        }

        /** save=true writes the layout; save=false restores the one that was there when editing started. */
        void exitEdit(boolean save) {
            if (!editing) return;
            if (save) saveLayout(customLayout);
            else { customLayout = originalLayout.copy(); custom = customLayout; }
            editing = false; draggingControl = false; selected = -1;
            fingers.clear(); buttons = lx = ly = rx = ry = lastButtons = 0;
            leftId = rightId = dragId = -1; dragId = -1;
            dragX = dragY = dragVx = dragVy = 0;
            send();
            hideLater();
            invalidate();
        }

        private void send() { if (!editing) sink.set(buttons, lx, ly, rx, ry); }

        private void buzz(int bit) {
            if (haptics == 0 || vibrator == null || !vibrator.hasVibrator()) return;
            int ms = haptics == 1 ? 8 : haptics == 2 ? 15 : 30;
            int amp = haptics == 1 ? 50 : haptics == 2 ? 110 : 220;
            if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createOneShot(ms, amp));
            else vibrator.vibrate(ms);
        }

        private void hideLater() {
            removeCallbacks(hide);
            if (gamepad && fingers.isEmpty() && !editing) postDelayed(hide, 3000);
        }

        private TouchPadModel.Layout padLayout() {
            return TouchPadModel.layout(Math.max(1f, getWidth()), Math.max(1f, getHeight()), customLayout);
        }

        private void updateAxes() {
            TouchPadModel.Layout layout = padLayout();
            lx = ly = rx = ry = 0;
            Finger f = fingers.get(leftId);
            if (f != null) {
                int[] axes = TouchPadModel.stickAxes(f.x - f.ox, f.y - f.oy, layout.leftStickRadius, 1f);
                lx = axes[0]; ly = axes[1];
            }
            if (cameraMode == TouchPadModel.STICK) {
                f = fingers.get(rightId);
                if (f != null) {
                    int[] axes = TouchPadModel.stickAxes(f.x - f.ox, f.y - f.oy, layout.rightStickRadius, sensitivityScale);
                    rx = axes[0]; ry = axes[1];
                }
            }
        }

        /** Hit the editor's bar, or -1. */
        private int editBar(float x, float y) {
            float u = Math.max(1f, getHeight()) / 100f, cx = getWidth() / 2;
            if (Math.abs(y - 20 * u) <= 4.5f * u) {
                if (Math.abs(x - (cx - 18 * u)) <= 8 * u) return EDIT_SAVE;
                if (Math.abs(x - cx) <= 8 * u) return EDIT_DEFAULT;
                if (Math.abs(x - (cx + 18 * u)) <= 8 * u) return EDIT_CANCEL;
            }
            if (Math.abs(y - 32 * u) <= 4.5f * u) {
                if (Math.abs(x - (cx - 7 * u)) <= 5 * u) return EDIT_SMALLER;
                if (Math.abs(x - (cx + 7 * u)) <= 5 * u) return EDIT_BIGGER;
            }
            return -1;
        }

        /** The control under a point in edit mode: 0..n-1 for buttons, n for the left stick, n+1 for the right one. */
        private int editControl(float x, float y) {
            TouchPadModel.Layout layout = padLayout();
            for (int i = 0; i < layout.controls.length; i++)
                if (layout.controls[i].hit(x, y)) return i;
            if (Math.hypot(x - layout.leftX, y - layout.leftY) <= layout.leftStickRadius * 1.3f) return layout.controls.length;
            if (Math.hypot(x - layout.rightX, y - layout.rightY) <= layout.rightStickRadius * 1.3f) return layout.controls.length + 1;
            return -1;
        }

        private String editKey(int index, TouchPadModel.Layout layout) {
            if (index == layout.controls.length) return TouchLayout.KEY_LEFT_STICK;
            if (index == layout.controls.length + 1) return TouchLayout.KEY_RIGHT_STICK;
            return layout.controls[index].label;
        }

        private void scaleSelected(float factor) {
            if (selected < 0) return;
            TouchPadModel.Layout layout = padLayout();
            String key = editKey(selected, layout);
            TouchLayout.Entry e = customLayout.get(key);
            float x = e == null ? (key.equals(TouchLayout.KEY_LEFT_STICK) ? layout.leftX : key.equals(TouchLayout.KEY_RIGHT_STICK)
                    ? layout.rightX : layout.controls[Math.min(selected, layout.controls.length - 1)].x) / getWidth() : e.x;
            float y = e == null ? (key.equals(TouchLayout.KEY_LEFT_STICK) ? layout.leftY : key.equals(TouchLayout.KEY_RIGHT_STICK)
                    ? layout.rightY : layout.controls[Math.min(selected, layout.controls.length - 1)].y) / getHeight() : e.y;
            float scale = e == null ? 1f : e.scale;
            customLayout.set(key, x, y, scale * factor);
            invalidate();
        }

        private boolean handleEdit(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                int index = event.getActionIndex(), id = event.getPointerId(index);
                float x = event.getX(index), y = event.getY(index);
                concealed = false;
                int bar = editBar(x, y);
                if (bar >= 0) {
                    switch (bar) {
                        case EDIT_SAVE: exitEdit(true); break;
                        case EDIT_DEFAULT: customLayout = new TouchLayout(); selected = -1; break;
                        case EDIT_CANCEL: exitEdit(false); break;
                        case EDIT_SMALLER: scaleSelected(0.9f); break;
                        case EDIT_BIGGER: scaleSelected(1.1f); break;
                    }
                    return true;
                }
                selected = editControl(x, y);
                draggingControl = selected >= 0;
                fingers.put(id, new Finger());
                invalidate();
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE && draggingControl && selected >= 0) {
                int id = event.getPointerId(0);
                if (!fingers.containsKey(id)) return true;
                TouchPadModel.Layout layout = padLayout();
                String key = editKey(selected, layout);
                TouchLayout.Entry old = customLayout.get(key);
                float scale = old == null ? 1f : old.scale;
                customLayout.set(key, event.getX(0) / Math.max(1f, getWidth()), event.getY(0) / Math.max(1f, getHeight()), scale);
                invalidate();
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_CANCEL) {
                fingers.remove(event.getPointerId(event.getActionIndex()));
                draggingControl = false;
                return true;
            }
            return true;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (editing) return handleEdit(event);
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                int index = event.getActionIndex(), id = event.getPointerId(index);
                removeCallbacks(hide);
                concealed = false;
                float x = event.getX(index), y = event.getY(index);
                float u = Math.max(1f, getHeight()) / 100f;
                if (Math.hypot(x - getWidth() / 2, y - 6 * u) <= 4.5f * u) {
                    openMenu.run();   // the in-game launcher button
                    return true;
                }
                TouchPadModel.Layout layout = padLayout();
                int hit = TouchPadModel.hit(layout, x, y);
                Finger f = new Finger();
                f.x = f.ox = x; f.y = f.oy = y;
                if (hit >= 0) {
                    f.mode = BUTTON; f.bit = hit; buttons |= 1 << hit;
                    buzz(1 << hit);
                } else if (hit == TouchPadModel.LEFT_STICK && leftId < 0) {
                    f.mode = LEFT; leftId = id;
                } else if (hit == TouchPadModel.RIGHT_STICK && rightId < 0 && dragId < 0) {
                    if (cameraMode == TouchPadModel.DRAG) {
                        f.mode = DRAG; dragId = id;
                        if (!framePosted) {
                            framePosted = true; lastFrameNanos = 0;
                            Choreographer.getInstance().postFrameCallback(frame);
                        }
                    } else { f.mode = RIGHT; rightId = id; }
                } else return true;
                lastButtons = buttons;
                fingers.put(id, f);
                updateAxes();
                send();
                invalidate();
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                for (int i = 0; i < event.getPointerCount(); i++) {
                    Finger f = fingers.get(event.getPointerId(i));
                    if (f == null) continue;
                    float x = event.getX(i), y = event.getY(i);
                    if (f.mode == DRAG) { dragX += x - f.x; dragY += y - f.y; }
                    f.x = x; f.y = y;
                }
                updateAxes(); send(); invalidate();
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP
                    || action == MotionEvent.ACTION_CANCEL) {
                if (action == MotionEvent.ACTION_CANCEL) release();
                else {
                    Finger f = fingers.remove(event.getPointerId(event.getActionIndex()));
                    if (f != null) {
                        if (f.mode == BUTTON) buttons &= ~(1 << f.bit);
                        else if (f.mode == LEFT) { leftId = -1; lx = ly = 0; }
                        else if (f.mode == RIGHT) { rightId = -1; rx = ry = 0; }
                        else if (f.mode == DRAG) { dragId = -1; dragX = dragY = dragVx = dragVy = 0; rx = ry = 0; }
                    }
                }
                lastButtons = buttons;
                if (fingers.isEmpty()) hideLater();
                send(); invalidate();
                return true;
            }
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            if (concealed) return;
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            TouchPadModel.Layout layout = padLayout();
            float stroke = Math.max(1f, h * 0.0025f);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(stroke); paint.setColor(INK);
            Finger left = fingers.get(leftId), right = fingers.get(rightId);
            if (left != null) drawStick(c, left.ox, left.oy, left.x, left.y, layout.leftStickRadius, stroke);
            else drawStick(c, layout.leftX, layout.leftY, layout.leftX, layout.leftY, layout.leftStickRadius, stroke);
            if (cameraMode == TouchPadModel.STICK) {
                if (right != null) drawStick(c, right.ox, right.oy, right.x, right.y, layout.rightStickRadius, stroke);
                else drawStick(c, layout.rightX, layout.rightY, layout.rightX, layout.rightY, layout.rightStickRadius, stroke);
            } else {
                paint.setStyle(Paint.Style.STROKE); paint.setColor(0x33ffffff);
                c.drawCircle(layout.rightX, layout.rightY, layout.rightStickRadius, paint);
                paint.setStyle(Paint.Style.FILL); paint.setColor(0x33ffffff);
                c.drawCircle(layout.rightX, layout.rightY, layout.rightStickRadius * 0.14f, paint);
            }
            for (int i = 0; i < layout.controls.length; i++) {
                TouchPadModel.Control control = layout.controls[i];
                boolean pressed = (buttons & (1 << control.bit)) != 0;
                boolean selectedHere = editing && selected == i;
                paint.setStyle(Paint.Style.FILL); paint.setColor(selectedHere ? PRESSED : pressed ? PRESSED : FILL);
                if (control.rect)
                    c.drawRect(control.x - control.halfWidth, control.y - control.halfHeight,
                            control.x + control.halfWidth, control.y + control.halfHeight, paint);
                else c.drawCircle(control.x, control.y, control.radius, paint);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(stroke);
                paint.setColor(selectedHere ? LIME : pressed ? LIME : INK);
                if (control.rect)
                    c.drawRect(control.x - control.halfWidth, control.y - control.halfHeight,
                            control.x + control.halfWidth, control.y + control.halfHeight, paint);
                else c.drawCircle(control.x, control.y, control.radius, paint);
                glyph(c, control);
            }
            if (editing) {
                drawBar(c);
            } else {
                // The launcher button: ≡ at the top centre, above the shoulders.
                float u = h / 100f;
                paint.setStyle(Paint.Style.FILL); paint.setColor(FILL);
                c.drawCircle(w / 2, 6 * u, 4.5f * u, paint);
                paint.setStyle(Paint.Style.STROKE); paint.setColor(INK);
                c.drawCircle(w / 2, 6 * u, 4.5f * u, paint);
                paint.setStyle(Paint.Style.FILL); paint.setColor(0xccffffff);
                for (int i = -1; i <= 1; i++)
                    c.drawRect(w / 2 - 2 * u, 6 * u + i * 1.6f * u - 0.25f * u, w / 2 + 2 * u, 6 * u + i * 1.6f * u + 0.25f * u, paint);
            }
        }

        private void drawBar(Canvas c) {
            float u = Math.max(1f, getHeight()) / 100f, cx = getWidth() / 2;
            String[] labels = {"Save", "Default", "Cancel", "−", "+"};
            float[] xs = {cx - 18 * u, cx, cx + 18 * u, cx - 7 * u, cx + 7 * u};
            float[] ys = {20 * u, 20 * u, 20 * u, 32 * u, 32 * u};
            float[] hw = {8 * u, 8 * u, 8 * u, 5 * u, 5 * u}, hh = {4.5f * u, 4.5f * u, 4.5f * u, 4.5f * u, 4.5f * u};
            paint.setStyle(Paint.Style.FILL); paint.setColor(0xd0101815);
            c.drawRoundRect(cx - 32 * u, 10 * u, cx + 32 * u, 40 * u, 3 * u, 3 * u, paint);
            for (int i = 0; i < labels.length; i++) {
                paint.setStyle(Paint.Style.FILL); paint.setColor(i == 0 ? 0x66d4ea74 : 0x33ffffff);
                c.drawRoundRect(xs[i] - hw[i], ys[i] - hh[i], xs[i] + hw[i], ys[i] + hh[i], 1.5f * u, 1.5f * u, paint);
                paint.setStyle(Paint.Style.STROKE); paint.setColor(i == 0 ? LIME : INK);
                c.drawRoundRect(xs[i] - hw[i], ys[i] - hh[i], xs[i] + hw[i], ys[i] + hh[i], 1.5f * u, 1.5f * u, paint);
                paint.setStyle(Paint.Style.FILL); paint.setColor(0xe6ffffff);
                paint.setTextSize(2.6f * u); paint.setTextAlign(Paint.Align.CENTER);
                Paint.FontMetrics fm = paint.getFontMetrics();
                c.drawText(labels[i], xs[i], ys[i] - (fm.ascent + fm.descent) / 2, paint);
                paint.setTextAlign(Paint.Align.LEFT);
            }
            if (selected >= 0) {
                TouchPadModel.Layout layout = padLayout();
                paint.setStyle(Paint.Style.FILL); paint.setColor(0xe6ffffff);
                paint.setTextSize(2.6f * u); paint.setTextAlign(Paint.Align.CENTER);
                c.drawText("Selected: " + editKey(selected, layout), cx, 47 * u, paint);
                paint.setTextAlign(Paint.Align.LEFT);
            }
        }

        private void drawStick(Canvas c, float ox, float oy, float kx, float ky, float radius, float stroke) {
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(stroke); paint.setColor(INK);
            c.drawCircle(ox, oy, radius, paint);
            float dx = kx - ox, dy = ky - oy, d = (float) Math.hypot(dx, dy);
            if (d > radius) { dx *= radius / d; dy *= radius / d; }
            paint.setStyle(Paint.Style.FILL); paint.setColor(FILL);
            c.drawCircle(ox + dx, oy + dy, radius * 0.42f, paint);
            paint.setStyle(Paint.Style.STROKE); paint.setColor(INK);
            c.drawCircle(ox + dx, oy + dy, radius * 0.42f, paint);
        }

        private void glyph(Canvas c, TouchPadModel.Control control) {
            float size = control.rect ? Math.min(control.halfWidth, control.halfHeight) : control.radius;
            String label = control.label;
            if (label.length() == 1 && "▲▼◀▶".contains(label)) {
                paint.setStyle(Paint.Style.FILL); paint.setColor(INK);
                float k = size * 0.46f;
                Path arrow = new Path();
                switch (label) {
                    case "▲": arrow.moveTo(control.x, control.y - k); arrow.lineTo(control.x - k, control.y + k * .6f);
                        arrow.lineTo(control.x + k, control.y + k * .6f); break;
                    case "▼": arrow.moveTo(control.x, control.y + k); arrow.lineTo(control.x - k, control.y - k * .6f);
                        arrow.lineTo(control.x + k, control.y - k * .6f); break;
                    case "◀": arrow.moveTo(control.x - k, control.y); arrow.lineTo(control.x + k * .6f, control.y - k);
                        arrow.lineTo(control.x + k * .6f, control.y + k); break;
                    default: arrow.moveTo(control.x + k, control.y); arrow.lineTo(control.x - k * .6f, control.y - k);
                        arrow.lineTo(control.x - k * .6f, control.y + k); break;
                }
                arrow.close(); c.drawPath(arrow, paint);
                return;
            }
            if (label.equals("−") || label.equals("+")) {
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(Math.max(1f, size * .18f)); paint.setColor(INK);
                float arm = size * .42f;
                c.drawLine(control.x - arm, control.y, control.x + arm, control.y, paint);
                if (label.equals("+")) c.drawLine(control.x, control.y - arm, control.x, control.y + arm, paint);
                return;
            }
            paint.setStyle(Paint.Style.FILL); paint.setColor(0xccffffff);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(size * (label.length() > 1 ? .78f : 1f));
            Paint.FontMetrics fm = paint.getFontMetrics();
            c.drawText(label, control.x, control.y - (fm.ascent + fm.descent) / 2, paint);
            paint.setTextAlign(Paint.Align.LEFT);
        }
    }
}

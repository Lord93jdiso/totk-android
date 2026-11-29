package com.aure.totk;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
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
import java.util.HashMap;
import java.util.Map;

/** TOTKDroid's classic on-screen controller as an Android panel window over the game. NativeActivity takes the
 * activity's surface and input queue, so a view inside that window is never drawn and never receives touch; a
 * TYPE_APPLICATION_PANEL child of the activity's window token is. No native renderer is touched: the pad sends its
 * state through TotkActivity's JNI entry points, where frontend_android.c merges it with the physical controller.
 * The three menu options are read from <files>/settings.env, which the menu rewrites on every change. */
final class TouchControls {
    /** Where the current state goes: the game activity's native pad methods. */
    interface Sink {
        void set(int buttons, int lx, int ly, int rx, int ry);
        void clear();
    }

    private static final String TAG = "TotkTouch";
    private final Activity activity;
    private final Sink sink;
    private final WindowManager windows;
    private final InputManager inputs;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final InputManager.InputDeviceListener deviceListener = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) { updateGamepad(); }
        @Override public void onInputDeviceRemoved(int id) { updateGamepad(); }
        @Override public void onInputDeviceChanged(int id) { updateGamepad(); }
    };
    private boolean enabled, focused, attached, gamepad;
    private int cameraMode = TouchPadModel.STICK, sensitivity = 50;
    private float sensitivityScale = 1f;
    private PadView view;

    TouchControls(Activity activity, Sink sink) {
        this.activity = activity;
        this.sink = sink;
        windows = activity.getWindowManager();
        inputs = (InputManager) activity.getSystemService(android.content.Context.INPUT_SERVICE);
        if (inputs != null) inputs.registerInputDeviceListener(deviceListener, handler);
        gamepad = gamepadConnected();
    }

    /** Re-read the menu's three options. Safe on every resume: the game process stays alive while its menu runs. */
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
        boolean modeChanged = mode != cameraMode;
        enabled = on; cameraMode = mode; sensitivity = sens;
        sensitivityScale = TouchPadModel.sensitivity(sens);
        if (view != null) {
            view.configure(mode, sensitivityScale);
            if (modeChanged) view.release();
            view.invalidate();
        }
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
        } catch (RuntimeException failed) {
            Log.w(TAG, "could not show the on-screen controls", failed);
            view.release();
        }
    }

    private void detach() {
        if (view != null) view.release();
        if (attached) {
            attached = false;
            try { windows.removeViewImmediate(view); }
            catch (RuntimeException failed) { Log.w(TAG, "could not remove the on-screen controls", failed); }
        }
        sink.clear();   // no button or stick may stay held across focus loss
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
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Map<Integer, Finger> fingers = new HashMap<>();
        private final Runnable hide = () -> {
            if (!fingers.isEmpty()) return;
            concealed = true;
            release();
            send();
            invalidate();
        };
        private final Choreographer.FrameCallback frame = new Choreographer.FrameCallback() {
            @Override public void doFrame(long nanos) {
                if (dragId < 0) { framePosted = false; return; }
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
        private int leftId = -1, rightId = -1, dragId = -1, buttons, lx, ly, rx, ry;
        private float dragX, dragY, dragVx, dragVy;
        private long lastFrameNanos;
        private boolean concealed, framePosted;

        PadView(Activity context) {
            super(context);
            setWillNotDraw(false);
        }

        void configure(int mode, float scale) { cameraMode = mode; sensitivityScale = scale; }

        void gamepad(boolean connected) {
            if (connected && fingers.isEmpty()) {
                concealed = true;
                release();
                send();
            } else if (!connected) concealed = false;
            invalidate();
        }

        void release() {
            fingers.clear();
            leftId = rightId = dragId = -1;
            buttons = lx = ly = rx = ry = 0;
            dragX = dragY = dragVx = dragVy = 0;
            lastFrameNanos = 0;
        }

        private void send() { sink.set(buttons, lx, ly, rx, ry); }

        private void hideLater() {
            removeCallbacks(hide);
            if (gamepad && fingers.isEmpty()) postDelayed(hide, 3000);
        }

        private void updateAxes() {
            TouchPadModel.Layout layout = TouchPadModel.layout(Math.max(1f, getWidth()), Math.max(1f, getHeight()));
            lx = ly = rx = ry = 0;
            Finger f = fingers.get(leftId);
            if (f != null) {
                int[] axes = TouchPadModel.stickAxes(f.x - f.ox, f.y - f.oy, layout.stickRadius, 1f);
                lx = axes[0]; ly = axes[1];
            }
            if (cameraMode == TouchPadModel.STICK) {
                f = fingers.get(rightId);
                if (f != null) {
                    int[] axes = TouchPadModel.stickAxes(f.x - f.ox, f.y - f.oy, layout.stickRadius, sensitivityScale);
                    rx = axes[0]; ry = axes[1];
                }
            }
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                int index = event.getActionIndex(), id = event.getPointerId(index);
                removeCallbacks(hide);
                concealed = false;
                TouchPadModel.Layout layout = TouchPadModel.layout(Math.max(1f, getWidth()), Math.max(1f, getHeight()));
                int hit = TouchPadModel.hit(layout, event.getX(index), event.getY(index));
                Finger f = new Finger();
                f.x = f.ox = event.getX(index); f.y = f.oy = event.getY(index);
                if (hit >= 0) {
                    f.mode = BUTTON; f.bit = hit; buttons |= 1 << hit;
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
            TouchPadModel.Layout layout = TouchPadModel.layout(w, h);
            float stroke = Math.max(1f, h * 0.0025f);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(stroke); paint.setColor(INK);
            Finger left = fingers.get(leftId), right = fingers.get(rightId);
            if (left != null) drawStick(c, left.ox, left.oy, left.x, left.y, layout.stickRadius, stroke);
            else drawStick(c, layout.leftX, layout.leftY, layout.leftX, layout.leftY, layout.stickRadius, stroke);
            if (cameraMode == TouchPadModel.STICK) {
                if (right != null) drawStick(c, right.ox, right.oy, right.x, right.y, layout.stickRadius, stroke);
                else drawStick(c, layout.rightX, layout.rightY, layout.rightX, layout.rightY, layout.stickRadius, stroke);
            } else {
                // Drag mode keeps the ring as a camera marker; the knob follows neither finger (speed drives the camera).
                paint.setStyle(Paint.Style.STROKE); paint.setColor(0x33ffffff);
                c.drawCircle(layout.rightX, layout.rightY, layout.stickRadius, paint);
                paint.setStyle(Paint.Style.FILL); paint.setColor(0x33ffffff);
                c.drawCircle(layout.rightX, layout.rightY, layout.stickRadius * 0.14f, paint);
            }
            for (TouchPadModel.Control control : layout.controls) {
                boolean pressed = (buttons & (1 << control.bit)) != 0;
                paint.setStyle(Paint.Style.FILL); paint.setColor(pressed ? PRESSED : FILL);
                if (control.rect)
                    c.drawRect(control.x - control.halfWidth, control.y - control.halfHeight,
                            control.x + control.halfWidth, control.y + control.halfHeight, paint);
                else c.drawCircle(control.x, control.y, control.radius, paint);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(stroke); paint.setColor(pressed ? LIME : INK);
                if (control.rect)
                    c.drawRect(control.x - control.halfWidth, control.y - control.halfHeight,
                            control.x + control.halfWidth, control.y + control.halfHeight, paint);
                else c.drawCircle(control.x, control.y, control.radius, paint);
                glyph(c, control);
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

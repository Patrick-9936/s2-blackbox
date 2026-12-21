package top.niunaijun.blackboxa.cheat;

import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * In-process touch overlay bridge for the ImGui cheat menu.
 *
 * Runs inside the virtual client process (Standoff 2) using the host's
 * SYSTEM_ALERT_WINDOW permission. All window operations are marshalled to the
 * main looper; nativeTouch calls are guarded against UnsatisfiedLinkError.
 */
public final class CheatTouchOverlay {

    private static final String TAG = "CheatOverlay";

    private static final int ACTION_HIDE_MENU = 98;
    private static final int ACTION_SHOW_MENU = 99;

    private static final int TOUCH_DOWN = 0;
    private static final int TOUCH_UP = 1;
    private static final int TOUCH_MOVE = 2;
    private static final int TOUCH_POINTER_DOWN = 5;
    private static final int TOUCH_POINTER_UP = 6;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static boolean sShown;
    private static boolean sMenuOpen;
    private static boolean sNativeMissing;

    private static Context sAppContext;
    private static WindowManager sWindowManager;
    private static TextView sButtonView;
    private static WindowManager.LayoutParams sButtonParams;
    private static View sCaptureView;
    private static TextView sCloseView;

    private CheatTouchOverlay() {
    }

    /**
     * Returns true when the overlay can be added. Tries the given context and
     * its base/application contexts because virtual contexts may report a
     * different op package name than the host package holding the permission.
     */
    public static boolean isSupported(Context context) {
        if (context == null) {
            return false;
        }
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                return true;
            }
            if (Settings.canDrawOverlays(context)) {
                return true;
            }
            Context base = unwrapBase(context);
            if (base != null && base != context && Settings.canDrawOverlays(base)) {
                return true;
            }
            Context app = safeApplicationContext(context);
            if (app != null && app != context && app != base && Settings.canDrawOverlays(app)) {
                return true;
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "isSupported failed: " + t);
            return false;
        }
    }

    /**
     * Shows the floating "S2" button. Idempotent; must be safe to call from any
     * thread (work is posted to the main looper).
     */
    public static void show(final Context appContext) {
        if (appContext == null) {
            return;
        }
        final Context ctx = safeApplicationContext(appContext);
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                showOnMain(ctx);
            }
        });
    }

    /**
     * Removes the overlay windows and hides the native menu if it was open.
     */
    public static void hide() {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                hideOnMain();
            }
        });
    }

    private static void showOnMain(Context context) {
        if (sShown) {
            return;
        }
        if (context == null) {
            return;
        }
        if (!isSupported(context)) {
            Log.w(TAG, "overlay permission not granted, not showing S2 button");
            return;
        }
        WindowManager wm = resolveWindowManager(context);
        if (wm == null) {
            Log.w(TAG, "WindowManager unavailable, not showing S2 button");
            return;
        }
        try {
            sAppContext = context;
            sWindowManager = wm;

            WindowManager.LayoutParams params = createButtonParams(context);
            TextView button = createButtonView(context);
            setupButtonTouch(button, params);

            wm.addView(button, params);

            sButtonView = button;
            sButtonParams = params;
            sMenuOpen = false;
            sShown = true;
            Log.i(TAG, "S2 floating button shown");
        } catch (Throwable t) {
            Log.e(TAG, "failed to add S2 button", t);
            sButtonView = null;
            sButtonParams = null;
            sCaptureView = null;
            sCloseView = null;
            sWindowManager = null;
            sAppContext = null;
            sShown = false;
            sMenuOpen = false;
        }
    }

    private static void hideOnMain() {
        boolean wasMenuOpen = sMenuOpen;
        removeViewSafe(sCloseView);
        removeViewSafe(sCaptureView);
        removeViewSafe(sButtonView);
        sCloseView = null;
        sCaptureView = null;
        sButtonView = null;
        sButtonParams = null;
        sMenuOpen = false;
        if (sShown) {
            sShown = false;
            if (wasMenuOpen) {
                safeNativeTouch(ACTION_HIDE_MENU, 0f, 0f, 0);
            }
            Log.i(TAG, "overlay hidden");
        }
        sWindowManager = null;
        sAppContext = null;
    }

    private static void openMenu() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    openMenu();
                }
            });
            return;
        }
        if (!sShown || sMenuOpen || sWindowManager == null || sAppContext == null) {
            return;
        }
        WindowManager wm = sWindowManager;
        Context context = sAppContext;
        try {
            // Remove the S2 button window so it does not sit on top of the capture layer.
            if (sButtonView != null) {
                removeViewSafe(sButtonView);
            }

            View capture = new CaptureView(context);
            WindowManager.LayoutParams captureParams = new WindowManager.LayoutParams();
            captureParams.type = overlayWindowType();
            captureParams.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
            captureParams.format = PixelFormat.TRANSLUCENT;
            captureParams.gravity = Gravity.TOP | Gravity.START;
            captureParams.width = WindowManager.LayoutParams.MATCH_PARENT;
            captureParams.height = WindowManager.LayoutParams.MATCH_PARENT;
            captureParams.x = 0;
            captureParams.y = 0;

            wm.addView(capture, captureParams);
            sCaptureView = capture;

            TextView close = createCloseView(context);
            WindowManager.LayoutParams closeParams = new WindowManager.LayoutParams();
            closeParams.type = overlayWindowType();
            closeParams.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
            closeParams.format = PixelFormat.TRANSLUCENT;
            closeParams.gravity = Gravity.TOP | Gravity.END;
            closeParams.width = WindowManager.LayoutParams.WRAP_CONTENT;
            closeParams.height = WindowManager.LayoutParams.WRAP_CONTENT;
            closeParams.x = dp(context, 10);
            closeParams.y = dp(context, 110);
            close.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    closeMenu();
                }
            });

            try {
                wm.addView(close, closeParams);
                sCloseView = close;
            } catch (Throwable t) {
                Log.e(TAG, "failed to add close button", t);
                removeViewSafe(capture);
                sCaptureView = null;
                restoreButtonOnMain();
                return;
            }

            sMenuOpen = true;
            safeNativeTouch(ACTION_SHOW_MENU, 0f, 0f, 0);
            Log.i(TAG, "menu opened, capture layer shown");
        } catch (Throwable t) {
            Log.e(TAG, "failed to open menu overlay", t);
            removeViewSafe(sCloseView);
            removeViewSafe(sCaptureView);
            sCloseView = null;
            sCaptureView = null;
            sMenuOpen = false;
            restoreButtonOnMain();
        }
    }

    private static void closeMenu() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    closeMenu();
                }
            });
            return;
        }
        if (!sShown || !sMenuOpen) {
            return;
        }
        removeViewSafe(sCloseView);
        removeViewSafe(sCaptureView);
        sCloseView = null;
        sCaptureView = null;
        sMenuOpen = false;
        safeNativeTouch(ACTION_HIDE_MENU, 0f, 0f, 0);
        restoreButtonOnMain();
        Log.i(TAG, "menu closed, capture layer removed");
    }

    private static void restoreButtonOnMain() {
        if (!sShown || sWindowManager == null || sButtonView == null || sButtonParams == null) {
            return;
        }
        try {
            sWindowManager.addView(sButtonView, sButtonParams);
        } catch (Throwable t) {
            Log.e(TAG, "failed to restore S2 button", t);
        }
    }

    private static WindowManager resolveWindowManager(Context context) {
        try {
            Object svc = context.getSystemService(Context.WINDOW_SERVICE);
            if (svc instanceof WindowManager) {
                return (WindowManager) svc;
            }
        } catch (Throwable t) {
            Log.w(TAG, "getSystemService(WINDOW_SERVICE) failed: " + t);
        }
        try {
            Context base = unwrapBase(context);
            if (base != null && base != context) {
                Object svc = base.getSystemService(Context.WINDOW_SERVICE);
                if (svc instanceof WindowManager) {
                    return (WindowManager) svc;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "base getSystemService(WINDOW_SERVICE) failed: " + t);
        }
        return null;
    }

    private static int overlayWindowType() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        }
        return WindowManager.LayoutParams.TYPE_PHONE;
    }

    private static WindowManager.LayoutParams createButtonParams(Context context) {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams();
        params.type = overlayWindowType();
        params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        params.format = PixelFormat.TRANSLUCENT;
        params.gravity = Gravity.TOP | Gravity.START;
        params.width = WindowManager.LayoutParams.WRAP_CONTENT;
        params.height = WindowManager.LayoutParams.WRAP_CONTENT;
        params.x = dp(context, 8);
        params.y = dp(context, 200);
        return params;
    }

    private static TextView createButtonView(Context context) {
        TextView view = new TextView(context);
        view.setText("S2");
        view.setTextColor(Color.WHITE);
        view.setTextSize(14f);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setGravity(Gravity.CENTER);
        view.setIncludeFontPadding(false);
        int padH = dp(context, 10);
        int padV = dp(context, 8);
        view.setPadding(padH, padV, padH, padV);
        view.setMinWidth(dp(context, 40));
        view.setMinHeight(dp(context, 34));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(context, 18));
        bg.setColor(0xCC1565C0);
        bg.setStroke(dp(context, 1), 0x99FFFFFF);
        view.setBackground(bg);
        return view;
    }

    private static TextView createCloseView(Context context) {
        TextView view = new TextView(context);
        view.setText("\u00D7");
        view.setTextColor(Color.WHITE);
        view.setTextSize(20f);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setGravity(Gravity.CENTER);
        view.setIncludeFontPadding(false);
        int pad = dp(context, 6);
        view.setPadding(pad, pad, pad, pad);
        view.setMinWidth(dp(context, 38));
        view.setMinHeight(dp(context, 38));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xCCB71C1C);
        bg.setStroke(dp(context, 1), 0x99FFFFFF);
        view.setBackground(bg);
        return view;
    }

    private static void setupButtonTouch(final TextView button, final WindowManager.LayoutParams params) {
        final Context context = button.getContext();
        final int touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        button.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX;
            private float downRawY;
            private int downParamX;
            private int downParamY;
            private boolean dragged;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        downParamX = params.x;
                        downParamY = params.y;
                        dragged = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;
                        if (!dragged && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                            dragged = true;
                        }
                        if (dragged) {
                            params.x = downParamX + Math.round(dx);
                            params.y = Math.max(0, downParamY + Math.round(dy));
                            if (sWindowManager != null) {
                                try {
                                    sWindowManager.updateViewLayout(button, params);
                                } catch (Throwable t) {
                                    Log.w(TAG, "button drag update failed: " + t);
                                }
                            }
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                        if (!dragged) {
                            openMenu();
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        return true;
                    default:
                        return true;
                }
            }
        });
    }

    private static void removeViewSafe(View view) {
        if (view == null || sWindowManager == null) {
            return;
        }
        try {
            sWindowManager.removeView(view);
        } catch (IllegalArgumentException e) {
            // Not attached anymore; ignore.
        } catch (Throwable t) {
            Log.w(TAG, "removeView failed: " + t);
        }
    }

    private static void dispatchPointer(int action, float x, float y, int pointerId) {
        safeNativeTouch(action, x, y, pointerId);
    }

    private static void safeNativeTouch(int action, float x, float y, int pointerId) {
        if (sNativeMissing) {
            return;
        }
        try {
            CheatTouchBridge.nativeTouch(action, x, y, pointerId);
        } catch (UnsatisfiedLinkError e) {
            sNativeMissing = true;
            Log.w(TAG, "nativeTouch unavailable, disabling bridge: " + e);
        } catch (Throwable t) {
            Log.w(TAG, "nativeTouch failed: " + t);
        }
    }

    private static Context safeApplicationContext(Context context) {
        try {
            Context app = context.getApplicationContext();
            if (app != null) {
                return app;
            }
        } catch (Throwable ignored) {
            // Fall through to the given context.
        }
        return context;
    }

    private static Context unwrapBase(Context context) {
        Context current = context;
        int guard = 0;
        while (current instanceof ContextWrapper && guard++ < 8) {
            Context base;
            try {
                base = ((ContextWrapper) current).getBaseContext();
            } catch (Throwable t) {
                break;
            }
            if (base == null || base == current) {
                break;
            }
            current = base;
        }
        return current;
    }

    private static int dp(Context context, int value) {
        try {
            return Math.round(value * context.getResources().getDisplayMetrics().density);
        } catch (Throwable t) {
            return value;
        }
    }

    /**
     * Full-screen transparent view that forwards raw touch coordinates and
     * pointer ids to nativeTouch and consumes every event.
     */
    private static final class CaptureView extends View {

        CaptureView(Context context) {
            super(context);
            setBackgroundColor(Color.TRANSPARENT);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    dispatchPointer(TOUCH_DOWN, event.getX(0), event.getY(0), event.getPointerId(0));
                    break;
                case MotionEvent.ACTION_POINTER_DOWN: {
                    int index = event.getActionIndex();
                    dispatchPointer(TOUCH_POINTER_DOWN, event.getX(index), event.getY(index),
                            event.getPointerId(index));
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    int count = event.getPointerCount();
                    for (int i = 0; i < count; i++) {
                        dispatchPointer(TOUCH_MOVE, event.getX(i), event.getY(i),
                                event.getPointerId(i));
                    }
                    break;
                }
                case MotionEvent.ACTION_UP:
                    dispatchPointer(TOUCH_UP, event.getX(0), event.getY(0), event.getPointerId(0));
                    break;
                case MotionEvent.ACTION_POINTER_UP: {
                    int index = event.getActionIndex();
                    dispatchPointer(TOUCH_POINTER_UP, event.getX(index), event.getY(index),
                            event.getPointerId(index));
                    break;
                }
                case MotionEvent.ACTION_CANCEL: {
                    int count = event.getPointerCount();
                    for (int i = 0; i < count; i++) {
                        dispatchPointer(TOUCH_UP, event.getX(i), event.getY(i),
                                event.getPointerId(i));
                    }
                    break;
                }
                default:
                    break;
            }
            return true;
        }
    }
}

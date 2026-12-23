package com.dsh.bandhr;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 屏幕悬浮窗：大号 BPM，可拖动，单击切换紧凑，长按关闭。 */
final class HrOverlay {
    private final Context ctx;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable listener = new Runnable() {
        @Override
        public void run() {
            main.post(render);
        }
    };
    private final Runnable render = new Runnable() {
        @Override
        public void run() {
            refresh();
        }
    };

    private LinearLayout root;
    private TextView bpmView;
    private TextView subView;
    private WindowManager.LayoutParams lp;
    private boolean compact = false;

    HrOverlay(Context ctx) {
        this.ctx = ctx;
        this.wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
    }

    boolean isShowing() {
        return root != null;
    }

    void show() {
        if (root != null) return;
        if (!Settings.canDrawOverlays(ctx)) return;

        int padH = dp(18);
        int padV = dp(8);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(padH, padV, padH, dp(10));
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xCC101418);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), 0x33FFFFFF);
        box.setBackground(bg);

        bpmView = new TextView(ctx);
        bpmView.setText("--");
        bpmView.setTextColor(0xFFFFFFFF);
        bpmView.setTextSize(34);
        bpmView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        bpmView.setIncludeFontPadding(false);
        bpmView.setGravity(Gravity.CENTER);
        box.addView(bpmView);

        subView = new TextView(ctx);
        subView.setText("未连接");
        subView.setTextColor(0xFF9AA4B2);
        subView.setTextSize(11);
        subView.setGravity(Gravity.CENTER);
        box.addView(subView);

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(24);
        lp.y = dp(180);

        final int slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        final float[] downRaw = new float[2];
        final int[] startPos = new int[2];
        final boolean[] moved = new boolean[1];
        final long[] downTime = new long[1];

        box.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRaw[0] = ev.getRawX();
                        downRaw[1] = ev.getRawY();
                        startPos[0] = lp.x;
                        startPos[1] = lp.y;
                        moved[0] = false;
                        downTime[0] = System.currentTimeMillis();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = ev.getRawX() - downRaw[0];
                        float dy = ev.getRawY() - downRaw[1];
                        if (!moved[0] && Math.hypot(dx, dy) > slop) moved[0] = true;
                        if (moved[0]) {
                            lp.x = startPos[0] + (int) dx;
                            lp.y = startPos[1] + (int) dy;
                            wm.updateViewLayout(root, lp);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (!moved[0]) {
                            long held = System.currentTimeMillis() - downTime[0];
                            if (held >= 600) {
                                hide();
                            } else {
                                compact = !compact;
                                subView.setVisibility(compact ? View.GONE : View.VISIBLE);
                            }
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        root = box;
        try {
            wm.addView(root, lp);
        } catch (RuntimeException e) {
            root = null;
            return;
        }
        HrState.addListener(listener);
        HrState.overlayOn = true;
        HrState.notifyListeners();
        refresh();
    }

    void hide() {
        if (root != null) {
            HrState.removeListener(listener);
            try {
                wm.removeView(root);
            } catch (RuntimeException ignored) {
            }
            root = null;
            bpmView = null;
            subView = null;
            compact = false;
        }
        if (HrState.overlayOn) {
            HrState.overlayOn = false;
            HrState.notifyListeners();
        }
    }

    private void refresh() {
        if (bpmView == null) return;
        long now = System.currentTimeMillis();
        boolean fresh = HrState.connected && HrState.bpm > 0 && now - HrState.ts <= 10000;
        bpmView.setText(fresh ? String.valueOf(HrState.bpm) : "--");
        bpmView.setTextColor(fresh ? 0xFFFFFFFF : 0xFF6B7280);
        subView.setText(fresh ? "bpm" : (HrState.connected ? "等待心率" : "未连接"));
    }

    private int dp(int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }
}

package com.dsh.bandhr;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int REQ_PERMS = 1;

    private TextView statusView;
    private TextView bpmView;
    private TextView deviceView;
    private TextView devicesView;
    private Button connectBtn;
    private Button overlayBtn;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean pendingOverlay = false;
    private boolean started = false;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        ensurePermissions();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(tick);
        if (pendingOverlay && Settings.canDrawOverlays(this)) {
            pendingOverlay = false;
            startService(new Intent(this, HrService.class)
                    .setAction(HrService.ACTION_SHOW_OVERLAY));
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
    }

    // ---------------------------------------------------------------- UI

    private View buildUi() {
        int pad = dp(20);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF0E1116);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad + dp(16), pad, pad);
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("手环心率");
        title.setTextColor(0xFF9AA4B2);
        title.setTextSize(14);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setText("未连接");
        statusView.setTextColor(0xFF6B7280);
        statusView.setTextSize(15);
        statusView.setPadding(0, dp(4), 0, 0);
        root.addView(statusView);

        bpmView = new TextView(this);
        bpmView.setText("--");
        bpmView.setTextColor(Color.WHITE);
        bpmView.setTextSize(96);
        bpmView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        bpmView.setGravity(Gravity.CENTER);
        bpmView.setIncludeFontPadding(false);
        bpmView.setPadding(0, dp(24), 0, 0);
        root.addView(bpmView);

        TextView unit = new TextView(this);
        unit.setText("BPM");
        unit.setTextColor(0xFF9AA4B2);
        unit.setTextSize(13);
        unit.setGravity(Gravity.CENTER);
        root.addView(unit);

        deviceView = new TextView(this);
        deviceView.setText("");
        deviceView.setTextColor(0xFF9AA4B2);
        deviceView.setTextSize(13);
        deviceView.setGravity(Gravity.CENTER);
        deviceView.setPadding(0, dp(10), 0, dp(18));
        root.addView(deviceView);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        connectBtn = button("连接手环");
        Button disconnectBtn = button("断开");
        overlayBtn = button("显示悬浮窗");
        row.addView(connectBtn);
        row.addView(disconnectBtn);
        row.addView(overlayBtn);
        root.addView(row);

        Button pickBtn = button("选择设备");
        pickBtn.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        pickLp.topMargin = dp(10);
        pickBtn.setLayoutParams(pickLp);
        root.addView(pickBtn);

        devicesView = new TextView(this);
        devicesView.setTextColor(0xFF6B7280);
        devicesView.setTextSize(12);
        devicesView.setPadding(0, dp(12), 0, 0);
        root.addView(devicesView);

        TextView hint = new TextView(this);
        hint.setText("1. 手环上开启「心率广播」并停留在该界面\n"
                + "2. 点「连接手环」\n"
                + "3. 需要悬浮窗时允许「显示在其他应用上层」\n"
                + "4. 本机接口：http://127.0.0.1:8765/hr");
        hint.setTextColor(0xFF6B7280);
        hint.setTextSize(12);
        hint.setLineSpacing(dp(4), 1f);
        hint.setPadding(0, dp(24), 0, 0);
        root.addView(hint);

        connectBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ensurePermissions();
                startService(new Intent(MainActivity.this, HrService.class)
                        .setAction(HrService.ACTION_START));
                HrState.status = "正在连接…";
                HrState.notifyListeners();
            }
        });
        disconnectBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startService(new Intent(MainActivity.this, HrService.class)
                        .setAction(HrService.ACTION_DISCONNECT));
            }
        });
        overlayBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleOverlay();
            }
        });
        pickBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDevicePicker();
            }
        });
        return scroll;
    }

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void refresh() {
        long now = System.currentTimeMillis();
        boolean fresh = HrState.connected && HrState.bpm > 0 && now - HrState.ts <= 10000;
        bpmView.setText(fresh ? String.valueOf(HrState.bpm) : "--");
        bpmView.setTextColor(fresh ? Color.WHITE : 0xFF374151);
        statusView.setText(HrState.status);
        deviceView.setText(HrState.connected
                ? (HrState.device.isEmpty() ? "已连接" : HrState.device)
                : "");
        overlayBtn.setText(HrState.overlayOn ? "关闭悬浮窗" : "显示悬浮窗");

        List<HrState.Dev> devs = HrState.scanned();
        if (devs.isEmpty()) {
            devicesView.setText(HrState.scanning ? "正在扫描附近蓝牙设备…" : "");
        } else {
            StringBuilder sb = new StringBuilder("附近设备：\n");
            for (HrState.Dev d : devs) {
                sb.append("· ").append(d.name.isEmpty() ? "(无名)" : d.name)
                        .append("  ").append(d.mac);
                if (d.hrs) sb.append("  [心率服务]");
                sb.append('\n');
            }
            devicesView.setText(sb.toString());
        }
    }

    private void showDevicePicker() {
        final List<HrState.Dev> devs = HrState.scanned();
        if (devs.isEmpty()) {
            statusView.setText("还没扫描到设备，请先点「连接手环」");
            return;
        }
        final String[] items = new String[devs.size()];
        for (int i = 0; i < devs.size(); i++) {
            HrState.Dev d = devs.get(i);
            items[i] = (d.name.isEmpty() ? "(无名)" : d.name) + "  " + d.mac
                    + (d.hrs ? "  [心率]" : "");
        }
        new AlertDialog.Builder(this)
                .setTitle("选择手环")
                .setItems(items, (dialog, which) -> {
                    Intent i = new Intent(this, HrService.class)
                            .setAction(HrService.ACTION_CONNECT)
                            .putExtra(HrService.EXTRA_MAC, devs.get(which).mac);
                    startService(i);
                    HrState.status = "连接中…";
                    HrState.notifyListeners();
                })
                .show();
    }

    private void toggleOverlay() {
        if (HrState.overlayOn) {
            startService(new Intent(this, HrService.class)
                    .setAction(HrService.ACTION_HIDE_OVERLAY));
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            pendingOverlay = true;
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (RuntimeException e) {
                statusView.setText("请在系统设置里允许「显示在其他应用上层」");
            }
            return;
        }
        startService(new Intent(this, HrService.class)
                .setAction(HrService.ACTION_SHOW_OVERLAY));
    }

    // ---------------------------------------------------------------- permissions

    private List<String> missingPermissions() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            need.add("android.permission.BLUETOOTH_SCAN");
            need.add("android.permission.BLUETOOTH_CONNECT");
        } else {
            need.add("android.permission.ACCESS_FINE_LOCATION");
        }
        if (Build.VERSION.SDK_INT >= 33) need.add("android.permission.POST_NOTIFICATIONS");
        List<String> missing = new ArrayList<>();
        for (String p : need) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        return missing;
    }

    private void ensurePermissions() {
        List<String> missing = missingPermissions();
        if (missing.isEmpty()) {
            if (!started) {
                started = true;
                startService(new Intent(this, HrService.class)
                        .setAction(HrService.ACTION_START));
            }
        } else {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMS) return;
        if (missingPermissions().isEmpty()) {
            if (!started) {
                started = true;
                startService(new Intent(this, HrService.class)
                        .setAction(HrService.ACTION_START));
            }
        } else {
            statusView.setText("需要蓝牙权限才能读取心率");
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}

package com.dsh.bandhr;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 前台服务：BLE 扫描/连接/订阅标准心率服务，跑本地 HTTP 服务，维护悬浮窗。
 */
public class HrService extends Service {
    static final String TAG = "BandHR";
    static final String CHANNEL_ID = "bandhr";
    static final int NOTIF_ID = 0x48;
    static final int PORT = 8765;

    static final String ACTION_START = "com.dsh.bandhr.START";
    static final String ACTION_CONNECT = "com.dsh.bandhr.CONNECT";
    static final String ACTION_DISCONNECT = "com.dsh.bandhr.DISCONNECT";
    static final String ACTION_SHOW_OVERLAY = "com.dsh.bandhr.SHOW_OVERLAY";
    static final String ACTION_HIDE_OVERLAY = "com.dsh.bandhr.HIDE_OVERLAY";
    static final String ACTION_STOP = "com.dsh.bandhr.STOP";
    static final String EXTRA_MAC = "mac";

    static final UUID HRS = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    static final UUID HRM = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private static final long SCAN_TIMEOUT_MS = 20000;
    private static final long CONNECT_TIMEOUT_MS = 15000;

    private Handler main;
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private HrOverlay overlay;
    private ServerSocket server;

    private boolean scanning = false;
    private boolean wantConnection = false;
    private boolean hrSubscribed = false;
    private String targetMac = null;
    private int retry = 0;
    private String lastNotifText = "";
    private boolean notifInit = false;

    private final Runnable retryRunnable = new Runnable() {
        @Override
        public void run() {
            if (!wantConnection) return;
            if (targetMac != null && retry <= 3) {
                connectTo(targetMac);
            } else {
                targetMac = null;
                beginScan();
            }
        }
    };

    private final Runnable scanTimeout = new Runnable() {
        @Override
        public void run() {
            stopScan();
            if (wantConnection && gatt == null) {
                setStatus("没找到手环，重试中…");
                scheduleRetry(3000);
            }
        }
    };

    private final Runnable connectTimeout = new Runnable() {
        @Override
        public void run() {
            if (gatt != null && !hrSubscribed) {
                Log.w(TAG, "connect timeout");
                closeGatt();
                if (wantConnection) {
                    setStatus("连接超时，重试中…");
                    scheduleRetry(2000);
                }
            }
        }
    };

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        main = new Handler(Looper.getMainLooper());
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "心率服务", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("手环心率连接状态");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);

        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm == null ? null : bm.getAdapter();

        startForegroundCompat(buildNotification("启动中…"));
        startHttp();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_START.equals(action)) {
            startAutoConnect();
        } else if (ACTION_CONNECT.equals(action)) {
            String mac = intent.getStringExtra(EXTRA_MAC);
            if (mac != null && !mac.isEmpty()) {
                retry = 0;
                wantConnection = true;
                connectTo(mac);
            }
        } else if (ACTION_DISCONNECT.equals(action)) {
            wantConnection = false;
            main.removeCallbacks(retryRunnable);
            stopScan();
            closeGatt();
            HrState.connected = false;
            setStatus("已断开");
            updateNotification("已断开");
        } else if (ACTION_SHOW_OVERLAY.equals(action)) {
            showOverlay();
        } else if (ACTION_HIDE_OVERLAY.equals(action)) {
            hideOverlay();
        } else if (ACTION_STOP.equals(action)) {
            wantConnection = false;
            stopSelf();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        wantConnection = false;
        main.removeCallbacksAndMessages(null);
        stopScan();
        closeGatt();
        hideOverlay();
        stopHttp();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------------------------------------------------------------- connect flow

    private void startAutoConnect() {
        if (wantConnection && (gatt != null || scanning)) return;
        wantConnection = true;
        retry = 0;
        if (targetMac == null) {
            SharedPreferences sp = getSharedPreferences("bandhr", MODE_PRIVATE);
            targetMac = sp.getString("mac", null);
        }
        if (targetMac != null) {
            connectTo(targetMac);
        } else {
            beginScan();
        }
    }

    private void scheduleRetry(long delayMs) {
        retry++;
        main.removeCallbacks(retryRunnable);
        if (wantConnection) main.postDelayed(retryRunnable, delayMs);
    }

    private void beginScan() {
        if (adapter == null) {
            setStatus("此设备不支持蓝牙");
            return;
        }
        if (!adapter.isEnabled()) {
            setStatus("蓝牙未开启");
            scheduleRetry(3000);
            return;
        }
        if (checkSelfPermission("android.permission.BLUETOOTH_SCAN")
                != PackageManager.PERMISSION_GRANTED) {
            setStatus("缺少蓝牙扫描权限");
            return;
        }
        try {
            scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) {
                setStatus("蓝牙未就绪");
                scheduleRetry(3000);
                return;
            }
            HrState.clearScanned();
            HrState.scanning = true;
            scanning = true;
            setStatus("扫描中…");
            ScanSettings st = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            scanner.startScan(null, st, scanCallback);
            main.removeCallbacks(scanTimeout);
            main.postDelayed(scanTimeout, SCAN_TIMEOUT_MS);
        } catch (SecurityException e) {
            setStatus("缺少蓝牙权限");
        } catch (RuntimeException e) {
            Log.w(TAG, "startScan failed", e);
            setStatus("扫描启动失败");
            scheduleRetry(3000);
        }
    }

    private void stopScan() {
        main.removeCallbacks(scanTimeout);
        if (scanning && scanner != null) {
            try {
                scanner.stopScan(scanCallback);
            } catch (RuntimeException ignored) {
            }
        }
        scanning = false;
        HrState.scanning = false;
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (result == null || result.getDevice() == null) return;
            BluetoothDevice d = result.getDevice();
            String mac = d.getAddress();
            String name = "";
            try {
                name = d.getName();
            } catch (SecurityException ignored) {
            }
            if (name == null) name = "";
            ScanRecord rec = result.getScanRecord();
            boolean hrs = false;
            if (rec != null && rec.getServiceUuids() != null) {
                for (android.os.ParcelUuid pu : rec.getServiceUuids()) {
                    if (HRS.equals(pu.getUuid())) {
                        hrs = true;
                        break;
                    }
                }
            }
            if (!name.isEmpty() || hrs) HrState.addScanned(new HrState.Dev(mac, name, hrs));

            if (!wantConnection || gatt != null) return;
            if (targetMac != null) {
                if (targetMac.equalsIgnoreCase(mac)) connectTo(mac);
                return;
            }
            boolean looksLikeBand = name.toUpperCase(Locale.US).startsWith("HUAWEI")
                    && (name.contains("Band") || name.contains("Watch") || name.contains("手环"));
            if (hrs || looksLikeBand) {
                connectTo(mac);
            }
        }

        @Override
        public void onScanFailed(int errorCode) {
            Log.w(TAG, "scan failed: " + errorCode);
            stopScan();
            setStatus("扫描失败(" + errorCode + ")");
            scheduleRetry(3000);
        }
    };

    private void connectTo(String mac) {
        if (adapter == null) return;
        if (!adapter.isEnabled()) {
            setStatus("蓝牙未开启");
            scheduleRetry(3000);
            return;
        }
        if (checkSelfPermission("android.permission.BLUETOOTH_CONNECT")
                != PackageManager.PERMISSION_GRANTED) {
            setStatus("缺少蓝牙连接权限");
            return;
        }
        stopScan();
        closeGatt();
        targetMac = mac;
        HrState.connected = false;
        HrState.device = "";
        setStatus("连接中…");
        try {
            BluetoothDevice d = adapter.getRemoteDevice(mac);
            gatt = d.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
            main.removeCallbacks(connectTimeout);
            main.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS);
        } catch (SecurityException e) {
            setStatus("缺少蓝牙权限");
        } catch (RuntimeException e) {
            Log.w(TAG, "connectGatt failed", e);
            setStatus("连接失败");
            scheduleRetry(3000);
        }
    }

    private void closeGatt() {
        main.removeCallbacks(connectTimeout);
        hrSubscribed = false;
        BluetoothGatt g = gatt;
        gatt = null;
        if (g != null) {
            try {
                g.disconnect();
            } catch (RuntimeException ignored) {
            }
            try {
                g.close();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            Log.i(TAG, "conn state " + newState + " status " + status);
            if (gatt != g) return;
            if (newState == BluetoothGatt.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                main.removeCallbacks(connectTimeout);
                HrState.connected = true;
                try {
                    String n = g.getDevice().getName();
                    if (n != null) HrState.device = n;
                } catch (SecurityException ignored) {
                }
                setStatus("发现服务…");
                g.discoverServices();
            } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                closeGatt();
                HrState.connected = false;
                HrState.clearData();
                if (wantConnection) {
                    setStatus("已断开，重连中…");
                    updateNotification("已断开");
                    scheduleRetry(2000);
                } else {
                    setStatus("已断开");
                }
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (gatt != g) return;
            if (status != BluetoothGatt.GATT_SUCCESS) {
                setStatus("服务发现失败");
                closeGatt();
                scheduleRetry(2000);
                return;
            }
            BluetoothGattService svc = g.getService(HRS);
            BluetoothGattCharacteristic chr =
                    svc == null ? null : svc.getCharacteristic(HRM);
            if (chr == null) {
                setStatus("此设备没有标准心率服务");
                wantConnection = false;
                closeGatt();
                updateNotification("此设备无标准心率服务");
                return;
            }
            boolean ok = g.setCharacteristicNotification(chr, true);
            BluetoothGattDescriptor cccd = chr.getDescriptor(CCCD);
            if (!ok) {
                setStatus("订阅通知失败");
                closeGatt();
                scheduleRetry(2000);
                return;
            }
            if (cccd == null) {
                markReady();
                return;
            }
            cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            g.writeDescriptor(cccd);
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (gatt != g) return;
            if (CCCD.equals(d.getUuid()) && status == BluetoothGatt.GATT_SUCCESS) markReady();
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g,
                                            BluetoothGattCharacteristic ch, byte[] value) {
            if (gatt == g) handleValue(value);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch) {
            if (gatt == g) handleValue(ch.getValue());
        }
    };

    private void markReady() {
        hrSubscribed = true;
        retry = 0;
        HrState.connected = true;
        SharedPreferences sp = getSharedPreferences("bandhr", MODE_PRIVATE);
        if (targetMac != null) sp.edit().putString("mac", targetMac).apply();
        setStatus("已连接，等待心率");
        updateNotification("等待心率");
    }

    private void handleValue(byte[] value) {
        HrParser.Result r = HrParser.parse(value);
        if (r == null) return;
        HrState.addSample(r.bpm, System.currentTimeMillis());
        if (!"已连接".equals(HrState.status)) setStatus("已连接");
        updateNotification(r.bpm + " bpm");
    }

    private void setStatus(String s) {
        HrState.status = s;
        HrState.notifyListeners();
    }

    // ---------------------------------------------------------------- overlay

    private void showOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            setStatus("未授予悬浮窗权限");
            return;
        }
        if (overlay == null) overlay = new HrOverlay(this);
        overlay.show();
        HrState.notifyListeners();
    }

    private void hideOverlay() {
        if (overlay != null) overlay.hide();
    }

    // ---------------------------------------------------------------- notification

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent hide = new Intent(this, HrService.class).setAction(ACTION_HIDE_OVERLAY);
        PendingIntent hidePi = PendingIntent.getService(this, 1, hide,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, HrService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 2, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID);
        b.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth);
        b.setContentTitle("手环心率");
        b.setContentText(text);
        b.setContentIntent(pi);
        b.setOngoing(true);
        b.setOnlyAlertOnce(true);
        b.setCategory(Notification.CATEGORY_SERVICE);
        b.addAction(new Notification.Action.Builder(null, "隐藏悬浮窗", hidePi).build());
        b.addAction(new Notification.Action.Builder(null, "停止", stopPi).build());
        return b.build();
    }

    private void startForegroundCompat(Notification n) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "startForeground failed", e);
            setStatus("前台服务启动失败");
        }
    }

    private void updateNotification(String text) {
        if (text.equals(lastNotifText) && notifInit) return;
        lastNotifText = text;
        notifInit = true;
        try {
            NotificationManager nm =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTIF_ID, buildNotification(text));
        } catch (RuntimeException ignored) {
        }
    }

    // ---------------------------------------------------------------- HTTP

    private void startHttp() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ServerSocket ss = new ServerSocket();
                    ss.setReuseAddress(true);
                    ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT));
                    server = ss;
                    while (!ss.isClosed()) {
                        final Socket s = ss.accept();
                        Thread h = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                handleHttp(s);
                            }
                        }, "bandhr-http");
                        h.setDaemon(true);
                        h.start();
                    }
                } catch (IOException e) {
                    Log.w(TAG, "http server: " + e);
                }
            }
        }, "bandhr-http-accept");
        t.setDaemon(true);
        t.start();
    }

    private void stopHttp() {
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        server = null;
    }

    private void handleHttp(Socket s) {
        try {
            s.setSoTimeout(5000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = in.readLine();
            if (line == null) {
                s.close();
                return;
            }
            String[] parts = line.split(" ");
            String path = parts.length >= 2 ? parts[1] : "/";
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            while (true) {
                String h = in.readLine();
                if (h == null || h.isEmpty()) break;
            }
            if ("/hr".equals(path)) {
                writeJson(s, 200, hrJson());
            } else if ("/hr/stream".equals(path)) {
                streamSse(s);
            } else if ("/hr/history".equals(path)) {
                writeJson(s, 200, historyJson());
            } else if ("/status".equals(path)) {
                writeJson(s, 200, statusJson());
            } else if ("/".equals(path)) {
                writeText(s, 200, "BandHR\nGET /hr  /hr/stream  /hr/history  /status\n");
            } else {
                writeJson(s, 404, "{\"ok\":false,\"error\":\"not found\"}");
            }
            s.close();
        } catch (IOException ignored) {
            try {
                s.close();
            } catch (IOException ignored2) {
            }
        }
    }

    private void writeJson(Socket s, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + (code == 200 ? " OK" : " ERR") + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream out = s.getOutputStream();
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(b);
        out.flush();
    }

    private void writeText(Socket s, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " OK\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream out = s.getOutputStream();
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(b);
        out.flush();
    }

    private String hrJson() {
        long now = System.currentTimeMillis();
        long age = HrState.ts == 0 ? -1 : now - HrState.ts;
        boolean fresh = HrState.connected && HrState.bpm > 0 && age >= 0 && age <= 15000;
        return "{"
                + "\"ok\":true,"
                + "\"connected\":" + HrState.connected + ","
                + "\"bpm\":" + (fresh ? HrState.bpm : "null") + ","
                + "\"ts\":" + (HrState.ts == 0 ? "null" : HrState.ts) + ","
                + "\"age_ms\":" + (age < 0 ? "null" : age) + ","
                + "\"device\":\"" + esc(HrState.device) + "\","
                + "\"status\":\"" + esc(HrState.status) + "\","
                + "\"overlay\":" + HrState.overlayOn
                + "}";
    }

    private String historyJson() {
        StringBuilder sb = new StringBuilder("[");
        List<HrState.Sample> list = HrState.history();
        for (int i = 0; i < list.size(); i++) {
            HrState.Sample sm = list.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"bpm\":").append(sm.bpm).append(",\"ts\":").append(sm.ts).append('}');
        }
        return sb.append(']').toString();
    }

    private String statusJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"status\":\"").append(esc(HrState.status)).append("\",");
        sb.append("\"connected\":").append(HrState.connected).append(',');
        sb.append("\"scanning\":").append(HrState.scanning).append(',');
        sb.append("\"device\":\"").append(esc(HrState.device)).append("\",");
        sb.append("\"overlay\":").append(HrState.overlayOn).append(',');
        sb.append("\"devices\":[");
        List<HrState.Dev> devs = HrState.scanned();
        for (int i = 0; i < devs.size(); i++) {
            HrState.Dev d = devs.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"mac\":\"").append(esc(d.mac)).append("\",\"name\":\"")
                    .append(esc(d.name)).append("\",\"hrs\":").append(d.hrs).append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private void streamSse(Socket s) throws IOException {
        OutputStream out = s.getOutputStream();
        String head = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/event-stream; charset=utf-8\r\n"
                + "Cache-Control: no-cache\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: keep-alive\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(("data: " + hrJson() + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
        s.setSoTimeout(0);

        final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>(64);
        Runnable l = new Runnable() {
            @Override
            public void run() {
                queue.offer(hrJson());
            }
        };
        HrState.addListener(l);
        try {
            while (true) {
                String ev = queue.poll(15, TimeUnit.SECONDS);
                if (ev == null) {
                    out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
                } else {
                    out.write(("data: " + ev + "\n\n").getBytes(StandardCharsets.UTF_8));
                }
                out.flush();
            }
        } catch (InterruptedException | IOException ignored) {
        } finally {
            HrState.removeListener(l);
        }
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c < 0x20) sb.append(' ');
            else sb.append(c);
        }
        return sb.toString();
    }
}

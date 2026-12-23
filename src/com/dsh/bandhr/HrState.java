package com.dsh.bandhr;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** 进程内共享状态：BLE 回调写，界面 / 悬浮窗 / HTTP 读。 */
final class HrState {
    static final int HISTORY_MAX = 300;

    static final class Sample {
        final int bpm;
        final long ts;

        Sample(int bpm, long ts) {
            this.bpm = bpm;
            this.ts = ts;
        }
    }

    static final class Dev {
        final String mac;
        final String name;
        final boolean hrs;

        Dev(String mac, String name, boolean hrs) {
            this.mac = mac;
            this.name = name;
            this.hrs = hrs;
        }
    }

    static volatile int bpm = -1;
    static volatile long ts = 0;
    static volatile boolean connected = false;
    static volatile String device = "";
    static volatile String status = "未连接";
    static volatile boolean scanning = false;
    static volatile boolean overlayOn = false;

    private static final ArrayDeque<Sample> history = new ArrayDeque<>();
    private static final CopyOnWriteArrayList<Dev> scanned = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();

    static void addListener(Runnable r) {
        if (r != null && !listeners.contains(r)) listeners.add(r);
    }

    static void removeListener(Runnable r) {
        listeners.remove(r);
    }

    static void notifyListeners() {
        for (Runnable r : listeners) {
            try {
                r.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    static void addSample(int value, long time) {
        bpm = value;
        ts = time;
        connected = true;
        synchronized (history) {
            history.addLast(new Sample(value, time));
            while (history.size() > HISTORY_MAX) history.removeFirst();
        }
        notifyListeners();
    }

    static List<Sample> history() {
        synchronized (history) {
            return new ArrayList<>(history);
        }
    }

    static void clearData() {
        bpm = -1;
        ts = 0;
        notifyListeners();
    }

    static void clearScanned() {
        scanned.clear();
        notifyListeners();
    }

    static void addScanned(Dev d) {
        for (int i = 0; i < scanned.size(); i++) {
            if (scanned.get(i).mac.equals(d.mac)) {
                if (scanned.get(i).name.equals(d.name) && scanned.get(i).hrs == d.hrs) return;
                scanned.remove(i);
                break;
            }
        }
        scanned.add(d);
        notifyListeners();
    }

    static List<Dev> scanned() {
        return new ArrayList<>(scanned);
    }
}

package com.dsh.bandhr;

/**
 * 解析 BLE Heart Rate Measurement (0x2A37) 通知。
 * 格式：byte0 flags，bit0=心率值宽度(0:uint8 / 1:uint16 LE)，
 * bits1-2 接触状态，bit3 能量消耗存在，bit4 RR 间期存在。
 */
final class HrParser {
    static final class Result {
        final int bpm;
        final int energy;
        final int[] rr;

        Result(int bpm, int energy, int[] rr) {
            this.bpm = bpm;
            this.energy = energy;
            this.rr = rr;
        }
    }

    static Result parse(byte[] data) {
        if (data == null || data.length < 2) return null;
        int flags = data[0] & 0xFF;
        int off = 1;
        int bpm;
        if ((flags & 0x01) == 0) {
            bpm = data[off] & 0xFF;
            off += 1;
        } else {
            if (data.length < off + 2) return null;
            bpm = (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8);
            off += 2;
        }
        int energy = -1;
        if ((flags & 0x08) != 0) {
            if (data.length < off + 2) return null;
            energy = (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8);
            off += 2;
        }
        int[] rr = null;
        if ((flags & 0x10) != 0) {
            int n = (data.length - off) / 2;
            if (n > 0) {
                rr = new int[n];
                for (int i = 0; i < n; i++) {
                    rr[i] = (data[off + 2 * i] & 0xFF)
                            | ((data[off + 2 * i + 1] & 0xFF) << 8);
                }
            }
        }
        if (bpm < 20 || bpm > 250) return null;
        return new Result(bpm, energy, rr);
    }
}

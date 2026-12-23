package com.dsh.bandhr;

/** 宿主端自测：javac 编译 src/HrParser.java + 本文件后运行。 */
public class HrParserTest {
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        expect("uint8 72", new byte[]{0x00, 72}, 72);
        expect("uint16 200", new byte[]{0x01, (byte) 0xC8, 0x00}, 200);
        expect("contact bits", new byte[]{0x06, 71}, 71);
        HrParser.Result r = HrParser.parse(new byte[]{0x08, 80, 0x34, 0x12});
        check("energy", r != null && r.bpm == 80 && r.energy == 0x1234);
        r = HrParser.parse(new byte[]{0x10, 77, 0x00, 0x04, 0x01, 0x04});
        check("rr", r != null && r.rr != null && r.rr.length == 2
                && r.rr[0] == 1024 && r.rr[1] == 1025);
        check("empty", HrParser.parse(new byte[0]) == null);
        check("one byte", HrParser.parse(new byte[]{0x00}) == null);
        check("truncated u16", HrParser.parse(new byte[]{0x01, 0x00}) == null);
        check("truncated energy", HrParser.parse(new byte[]{0x08, 70, 0x01}) == null);
        check("too low", HrParser.parse(new byte[]{0x00, 5}) == null);
        check("too high", HrParser.parse(new byte[]{0x00, (byte) 251}) == null);
        check("zero invalid", HrParser.parse(new byte[]{0x00, 0}) == null);
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }

    private static void expect(String name, byte[] data, int bpm) {
        HrParser.Result r = HrParser.parse(data);
        check(name, r != null && r.bpm == bpm);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }
}

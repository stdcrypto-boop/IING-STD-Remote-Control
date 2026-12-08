package id.iingstd.remote;

import java.io.*;

public final class WireTest {
    public static void main(String[] args) throws Exception {
        check(Wire.samePin("00123456", "00123456"), "leading-zero PIN");
        check(!Wire.samePin("00123457", "00123456"), "wrong PIN");
        check(!Wire.samePin("abc12356", "abc12356"), "PIN must be numeric");
        check(Wire.fingerprint("ab ".repeat(32)).equals("AB".repeat(32)), "fingerprint normalization");
        check(Wire.fingerprint("AB".repeat(31)).isEmpty(), "truncated identity");
        check(Wire.gesture("GESTURE 0 .25 1 .75 250") != null, "valid swipe");
        check(Wire.isControl("HOME") && Wire.isControl("BACK") && !Wire.isControl("TEXT hello"), "gesture-only control");
        for (String bad : new String[]{"GESTURE NaN 0 0 0 50", "GESTURE 0 0 2 0 50",
                "GESTURE 0 0 0 0 1001", "GESTURE 0 0 0 0 0", "UNKNOWN"}) {
            check(Wire.gesture(bad) == null, "invalid input: " + bad);
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        Wire.text(out, Wire.STATUS, "Suhu baterai");
        Wire.receive(new DataInputStream(new ByteArrayInputStream(buffer.toByteArray())), false,
                (type, bytes) -> check(type == Wire.STATUS && new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
                        .equals("Suhu baterai"), "status UTF-8 round trip"));
        reject(Wire.FRAME, Wire.MAX_FRAME + 1, false);
        reject(Wire.INPUT, -1, true);
        reject(Wire.INPUT, 0, false);
        reject(Wire.FRAME, 0, true);
        reject(Wire.KEEPALIVE, 1, true);
        System.out.println("PASS: PIN, fingerprint, packet round trip, malformed packets, coordinate bounds");
    }

    private static void reject(int type, int length, boolean host) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(type);
        out.writeInt(length);
        try {
            Wire.receive(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), host,
                    (t, b) -> { throw new AssertionError("unexpected packet accepted"); });
            throw new AssertionError("invalid packet accepted");
        } catch (IOException expected) { }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}

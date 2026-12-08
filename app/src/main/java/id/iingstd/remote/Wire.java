package id.iingstd.remote;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

final class Wire {
    static final int PORT = 38741;
    static final String TYPE = "_iingremote._tcp.";
    static final String VERSION = "IING/2";
    static final int FRAME = 1, STATUS = 2, INPUT = 3, KEEPALIVE = 4;
    static final int MAX_FRAME = 2 * 1024 * 1024;
    static final int MAX_TEXT = 4096;

    interface PacketReader { void read(int type, byte[] bytes) throws IOException; }

    static void receive(DataInputStream input, boolean host, PacketReader reader) throws IOException {
        int type = input.readUnsignedByte();
        int length = input.readInt();
        int limit;
        if (host && type == INPUT || !host && type == STATUS) limit = MAX_TEXT;
        else if (!host && type == FRAME) limit = MAX_FRAME;
        else if (type == KEEPALIVE) limit = 0;
        else throw new IOException("Paket tidak dikenal");
        if (length < 0 || length > limit || (type == KEEPALIVE && length != 0))
            throw new IOException("Ukuran paket tidak sah");
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        reader.read(type, bytes);
    }

    static void write(DataOutputStream out, int type, byte[] bytes) throws IOException {
        out.writeByte(type);
        out.writeInt(bytes.length);
        out.write(bytes);
        out.flush();
    }

    static void text(DataOutputStream out, int type, String value) throws IOException {
        byte[] data = value.getBytes(StandardCharsets.UTF_8);
        if (data.length > MAX_TEXT) throw new IOException("Teks terlalu panjang");
        write(out, type, data);
    }

    static String fingerprint(String entered) {
        String value = entered.replaceAll("[:\\s]", "").toUpperCase(Locale.ROOT);
        return value.matches("[0-9A-F]{64}") ? value : "";
    }

    static boolean samePin(String entered, String expected) {
        return entered.matches("[0-9]{8}") && MessageDigest.isEqual(
                entered.getBytes(StandardCharsets.US_ASCII), expected.getBytes(StandardCharsets.US_ASCII));
    }

    static final class Gesture {
        final float x1, y1, x2, y2;
        final int ms;
        Gesture(float x1, float y1, float x2, float y2, int ms) {
            this.x1 = x1; this.y1 = y1; this.x2 = x2; this.y2 = y2; this.ms = ms;
        }
    }

    static boolean isControl(String command) {
        return command.equals("HOME") || command.equals("BACK") || gesture(command) != null;
    }

    static Gesture gesture(String value) {
        String[] parts = value.split(" ", -1);
        if (parts.length != 6 || !parts[0].equals("GESTURE")) return null;
        try {
            float[] positions = new float[4];
            for (int i = 0; i < positions.length; i++) {
                float p = Float.parseFloat(parts[i + 1]);
                if (!Float.isFinite(p) || p < 0 || p > 1) return null;
                positions[i] = p;
            }
            int ms = Integer.parseInt(parts[5]);
            return ms >= 40 && ms <= 1000 ? new Gesture(positions[0], positions[1], positions[2], positions[3], ms) : null;
        } catch (NumberFormatException malformed) { return null; }
    }
}

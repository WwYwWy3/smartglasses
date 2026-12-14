package dev.framebridge;

import java.io.*;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Locale;
import javax.crypto.*;
import javax.crypto.spec.*;

/** One request at a time. Each new TCP connection has fresh random nonces on both sides. */
public final class Wire {
    public static final int PORT = 8989, MAX_FRAME = 2 * 1024 * 1024, MAX_JSON = 65536;
    private static final int MAGIC = 0x52564631; // RVF1
    private static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private final DataInputStream in;
    private final DataOutputStream out;
    private final SecretKeySpec tx, rx;
    private long sent, received;

    public static String newCode() {
        SecureRandom rng = new SecureRandom();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 20; i++) b.append(ALPHABET.charAt(rng.nextInt(ALPHABET.length())));
        return b.toString();
    }
    public static String normalize(String text) {
        if (text == null) return "";
        String s = text.replace("-", "").replace(" ", "").toUpperCase(Locale.ROOT);
        if (s.length() != 20) return "";
        for (int i = 0; i < s.length(); i++) if (ALPHABET.indexOf(s.charAt(i)) < 0) return "";
        return s;
    }
    public static String format(String s) {
        return s.substring(0, 5) + "-" + s.substring(5,10) + "-" + s.substring(10,15) + "-" + s.substring(15);
    }
    private static SecretKeySpec derive(byte[] secret, byte[] salt, String direction) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(salt, "HmacSHA256"));
        byte[] prk = m.doFinal(secret);
        m.init(new SecretKeySpec(prk, "HmacSHA256"));
        m.update(("RVF1/" + direction).getBytes(StandardCharsets.US_ASCII));
        return new SecretKeySpec(m.doFinal(new byte[] {1}), 0, 16, "AES");
    }
    public Wire(Socket socket, String code, boolean glasses) throws Exception {
        this(socket, normalize(code).getBytes(StandardCharsets.US_ASCII), glasses);
    }
    Wire(Socket socket, byte[] secret, boolean glasses) throws Exception {
        if (secret.length < 20) throw new IOException("请重新配对");
        socket.setTcpNoDelay(true);
        socket.setSoTimeout(7000);
        out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 32768));
        in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 32768));
        byte[] local = new byte[32], remote = new byte[32];
        new SecureRandom().nextBytes(local);
        out.writeInt(MAGIC);
        out.write(local);
        out.flush();
        if (in.readInt() != MAGIC) throw new IOException("协议版本不匹配");
        in.readFully(remote);
        byte[] salt = ByteBuffer.allocate(64).put(glasses ? local : remote).put(glasses ? remote : local).array();
        tx = derive(secret, salt, glasses ? "jpeg" : "json");
        rx = derive(secret, salt, glasses ? "json" : "jpeg");
        // Exchange authenticated empty records before opening the camera or accepting any image.
        send(new byte[0]);
        if (receive(0).length != 0) throw new IOException("配对失败");
    }
    private static Cipher cipher(int mode, SecretKeySpec key, long counter) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, key, new GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(MAGIC).putLong(counter).array()));
        return c;
    }
    public void send(byte[] plain) throws Exception {
        if (plain.length > MAX_FRAME) throw new IOException("消息过大");
        byte[] record = cipher(Cipher.ENCRYPT_MODE, tx, sent++).doFinal(plain);
        out.writeInt(record.length);
        out.write(record);
        out.flush();
    }
    public byte[] receive(int max) throws Exception {
        int count = in.readInt();
        if (count < 16 || count > max + 16) throw new IOException("消息长度有误");
        byte[] record = new byte[count];
        in.readFully(record);
        try {
            return cipher(Cipher.DECRYPT_MODE, rx, received++).doFinal(record);
        } catch (AEADBadTagException e) { throw new IOException("请在手机上点重新配对", e); }
    }
    public static byte[] frame(long id, int rotation, byte[] jpeg) throws IOException {
        if (id < 1 || rotation < 0 || rotation > 270 || rotation % 90 != 0 ||
                jpeg.length < 2 || jpeg.length > MAX_FRAME - 12) throw new IOException("帧参数有误");
        return ByteBuffer.allocate(12 + jpeg.length).putLong(id).putInt(rotation).put(jpeg).array();
    }
    public static final class Rate {
        private long start;
        private int n;
        private double fps;
        public double tick(long nowMs) {
            if (start == 0) { start = nowMs; return 0; }
            n++;
            if (nowMs - start >= 2000) {
                fps = 1000.0 * n / (nowMs - start);
                start = nowMs;
                n = 0;
            }
            return fps;
        }
    }
}

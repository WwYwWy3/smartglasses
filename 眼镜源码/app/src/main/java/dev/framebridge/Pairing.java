package dev.framebridge;

import java.io.*;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.util.Locale;
import javax.crypto.KeyAgreement;

/** The 6 digits authenticate a single ephemeral exchange. They are never the saved key. */
public final class Pairing {
    private static final int HELLO = 0x52565033; // Frame replies include an optional full JPEG.
    public static final int PIN_SECONDS = 90, TAP_SECONDS = 30;
    public static final String PREF = "paired_device_v2";
    private Pairing() {}
    public static final class Entry {
        private int left = 3;
        private final String expected;
        public Entry(String expected) { this.expected = expected; }
        public int left() { return left; }
        public boolean accept(String text) {
            if (left == 0 || text == null || !text.matches("[0-9]{6}")) return false;
            if (expected.equals(text)) { left = 0; return true; }
            left--; return false;
        }
    }

    public interface Phone {
        boolean enterNumber(String expected) throws Exception;
        void waitingForTap();
    }
    public interface Glasses {
        void display(String number);
        boolean confirm() throws Exception;
    }
    // The peer must wait for our decision before sending anything else.
    public static boolean awaitDecision(Socket s, BlockingQueue<Boolean> choices, int seconds) throws IOException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        int original = s.getSoTimeout();
        try {
            s.setSoTimeout(180);
            while (System.nanoTime() < end) {
                Boolean result = choices.poll();
                if (result != null) return result;
                try {
                    if (s.getInputStream().read() < 0) throw new EOFException();
                    throw new IOException("请重新配对");
                } catch (SocketTimeoutException checkAgain) { /* poll UI and peer cancellation */ }
            }
            return false;
        } finally { if (!s.isClosed()) s.setSoTimeout(original); }
    }
    public static boolean needsPairing(Socket s, boolean request) throws IOException {
        s.setTcpNoDelay(true); s.setSoTimeout(7000);
        DataOutputStream out = new DataOutputStream(s.getOutputStream());
        DataInputStream in = new DataInputStream(s.getInputStream());
        out.writeInt(HELLO); out.writeBoolean(request); out.flush();
        if (in.readInt() != HELLO) throw new IOException("请将手机和眼镜都更新至 3.2");
        boolean remote = in.readBoolean();
        return request || remote;
    }
    private static byte[] digest(int label, byte[]... fields) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update((byte)label);
        for (byte[] a : fields) {
            md.update(ByteBuffer.allocate(4).putInt(a.length).array()); md.update(a);
        }
        return md.digest();
    }
    static String digits(byte[] bytes) {
        long n = ByteBuffer.wrap(bytes).getLong() & Long.MAX_VALUE;
        return String.format(Locale.ROOT, "%06d", n % 1000000);
    }
    private static final class Channel {
        final String number;
        final Wire wire;
        Channel(Socket s, boolean glasses) throws Exception {
            // Both ends commit to a fresh P-256 key and nonce before either reveals it.
            KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
            gen.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair kp = gen.generateKeyPair();
            byte[] pub = kp.getPublic().getEncoded();
            byte[] nonce = new byte[32], peerNonce = new byte[32], peerCommit = new byte[32];
            new SecureRandom().nextBytes(nonce);
            byte[] commit = digest(glasses ? 1 : 2, pub, nonce);
            DataInputStream in = new DataInputStream(s.getInputStream());
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            out.write(commit); out.flush();
            in.readFully(peerCommit);
            out.writeShort(pub.length); out.write(pub); out.write(nonce); out.flush();
            int len = in.readUnsignedShort();
            if (len < 65 || len > 256) throw new IOException("配对参数错误");
            byte[] peer = new byte[len]; in.readFully(peer); in.readFully(peerNonce);
            if (!MessageDigest.isEqual(peerCommit, digest(glasses ? 2 : 1, peer, peerNonce)))
                throw new IOException("配对数据不一致");
            PublicKey remote = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(peer));
            KeyAgreement dh = KeyAgreement.getInstance("ECDH");
            dh.init(kp.getPrivate()); dh.doPhase(remote,true);
            byte[] shared = digest(3, dh.generateSecret(), glasses ? commit : peerCommit, glasses ? peerCommit : commit);
            number = digits(digest(4, shared));
            wire = new Wire(s, digest(5, shared), glasses);
        }
        void expect(int marker) throws Exception {
            byte[] data = wire.receive(1);
            if (data.length != 1 || data[0] != marker) throw new IOException("配对步骤不一致");
        }
    }
    public static String onPhone(Socket s, Phone phone) throws Exception {
        Channel ch = new Channel(s, false);
        if (!phone.enterNumber(ch.number)) throw new IOException("已取消或输入超时，请重试");
        ch.wire.send(new byte[]{1});
        phone.waitingForTap();
        s.setSoTimeout((TAP_SECONDS + 5) * 1000);
        String secret = Wire.normalize(new String(ch.wire.receive(20), StandardCharsets.US_ASCII));
        if (secret.isEmpty()) throw new IOException("配对未完成");
        ch.wire.send(new byte[]{2});
        return secret;
    }
    public static String onGlasses(Socket s, Glasses glasses) throws Exception {
        Channel ch = new Channel(s, true);
        glasses.display(ch.number);
        s.setSoTimeout((PIN_SECONDS + 5) * 1000);
        ch.expect(1);
        if (!glasses.confirm()) throw new IOException("未确认，请单击重试");
        String secret = Wire.newCode();
        ch.wire.send(secret.getBytes(StandardCharsets.US_ASCII));
        s.setSoTimeout(5000);
        ch.expect(2);
        return secret;
    }
}

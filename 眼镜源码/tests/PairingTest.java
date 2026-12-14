package dev.framebridge;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

public class PairingTest {
    static void check(boolean good) { if (!good) throw new AssertionError(); }
    enum Mode { SUCCESS, WRONG, CANCEL, NO_TAP, RESET }
    public static void run(Mode mode) throws Exception {
        BlockingQueue<String> display = new ArrayBlockingQueue<>(1);
        BlockingQueue<Boolean> entry = new ArrayBlockingQueue<>(1);
        BlockingQueue<Boolean> approve = new ArrayBlockingQueue<>(1);
        CountDownLatch requested = new CountDownLatch(1);
        ExecutorService thread = Executors.newSingleThreadExecutor();
        boolean pass = mode == Mode.SUCCESS || mode == Mode.RESET;
        try (ServerSocket listener = new ServerSocket(0,1,InetAddress.getLoopbackAddress())) {
            listener.setSoTimeout(5000);
            Future<String> mobile = thread.submit(() -> {
                try (Socket s = listener.accept()) {
                    check(Pairing.needsPairing(s, mode == Mode.RESET));
                    return Pairing.onPhone(s, new Pairing.Phone() {
                        public boolean enterNumber(String expected) throws Exception {
                            String pin = display.poll(3,TimeUnit.SECONDS);
                            check(expected.equals(pin) && pin.matches("[0-9]{6}"));
                            Pairing.Entry attempt = new Pairing.Entry(expected);
                            String wrong = pin.equals("000000") ? "123456" : "000000";
                            check(!attempt.accept(wrong) && attempt.left()==2);
                            if (mode == Mode.CANCEL) entry.add(false);
                            else if (mode == Mode.WRONG) {
                                check(!attempt.accept(wrong) && !attempt.accept(wrong));
                                check(attempt.left()==0 && !attempt.accept(pin));
                                entry.add(false);
                            } else entry.add(attempt.accept(pin));
                            return Pairing.awaitDecision(s,entry,3);
                        }
                        public void waitingForTap() { requested.countDown(); }
                    });
                } catch (IOException e) { if (pass) throw e; return null; }
            });
            String saved = null;
            try (Socket s = new Socket(listener.getInetAddress(),listener.getLocalPort())) {
                check(Pairing.needsPairing(s,mode != Mode.RESET));
                saved = Pairing.onGlasses(s,new Pairing.Glasses() {
                    public void display(String number) { display.add(number); }
                    public boolean confirm() throws Exception {
                        check(requested.await(2,TimeUnit.SECONDS));
                        check(mode!=Mode.CANCEL && mode!=Mode.WRONG);
                        if (mode != Mode.NO_TAP) approve.add(true);
                        return Pairing.awaitDecision(s,approve,1);
                    }
                });
            } catch (IOException e) { if (pass) throw e; }
            String other = mobile.get(6,TimeUnit.SECONDS);
            if (!pass) { check(saved==null && other==null); return; }
            check(saved != null && saved.length()==20 && saved.equals(other));
            Future<Boolean> reconnect = thread.submit(() -> {
                try (Socket s = listener.accept()) {
                    check(!Pairing.needsPairing(s,false));
                    Wire w = new Wire(s,other,false);
                    check(w.receive(16)[0] == 7);
                    w.send("{\"frameId\":7}".getBytes(StandardCharsets.UTF_8));
                    return true;
                }
            });
            try (Socket s = new Socket(listener.getInetAddress(),listener.getLocalPort())) {
                check(!Pairing.needsPairing(s,false));
                Wire w = new Wire(s,saved,true); w.send(new byte[]{7});
                check(new String(w.receive(100), StandardCharsets.UTF_8).equals("{\"frameId\":7}"));
            }
            check(reconnect.get(6,TimeUnit.SECONDS));
        } finally { thread.shutdownNow(); }
    }
    public static void main(String[] args) throws Exception {
        check(Pairing.digits(new byte[8]).equals("000000"));
        Pairing.Entry e = new Pairing.Entry("001230");
        check(!e.accept("1230") && !e.accept("abcdef") && e.left()==3 && e.accept("001230"));
        for (Mode mode : Mode.values()) { run(mode); System.out.println(mode+" passed"); }
        try (ServerSocket ss = new ServerSocket(0,1,InetAddress.getLoopbackAddress());
             Socket a = new Socket(ss.getInetAddress(),ss.getLocalPort()); Socket b = ss.accept()) {
            a.close();
            try { Pairing.awaitDecision(b,new ArrayBlockingQueue<>(1),2); throw new AssertionError(); }
            catch (EOFException expected) { System.out.println("Remote cancellation detected"); }
        }
    }
}

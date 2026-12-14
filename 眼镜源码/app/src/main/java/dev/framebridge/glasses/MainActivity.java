package dev.framebridge.glasses;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.net.*;
import android.os.*;
import android.system.Os;
import android.util.Log;
import android.view.*;
import android.widget.*;
import dev.framebridge.Wire;
import dev.framebridge.FrameReply;
import dev.framebridge.Pairing;
import dev.framebridge.BoxView;
import com.rokid.cxr.CXRServiceBridge;
import org.json.JSONObject;
import java.io.*;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Locale;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView title, info, action, number;
    private BoxView overlay;
    private static CXRServiceBridge bridge;
    private boolean autoPair, foreground;
    private Sender awaitingTap;
    private String proposed, host;
    private int fps, quality, width;
    private volatile Sender active;
    private boolean permissionRequested;
    private long lastToggle;
    private TextView label(LinearLayout root, int size, int color) {
        TextView t = new TextView(this);
        t.setGravity(Gravity.CENTER); t.setTextColor(color);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size); t.setMaxLines(5);
        t.setPadding(2, 13, 2, 13); root.addView(t, new LinearLayout.LayoutParams(-1,-2)); return t;
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_SECURE);
        // Keep the official CustomApp bridge alive for the whole glasses process.
        try {
            if (bridge == null) {
                bridge = new CXRServiceBridge();
                bridge.setStatusListener(new CXRServiceBridge.StatusListener() {
                    public void onConnected(String name, String id, int type) {}
                    public void onDisconnected() {}
                    public void onConnecting(String name, String id, int type) {}
                    public void onARTCStatus(float health, boolean ready) {}
                    public void onRokidAccountChanged(String account) {}
                    public void onAudioNoise(float noise) {}
                });
            }
        } catch (LinkageError | RuntimeException ex) {
            Log.w("FrameBridge", "CXR-S unavailable. Using local network only.");
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL); root.setGravity(Gravity.CENTER);
        root.setPadding(40, 38, 40, 38); root.setBackgroundColor(Color.BLACK);
        title = label(root, 32, 0xff00ff00); title.setTypeface(Typeface.DEFAULT_BOLD);
        number = label(root, 61, 0xff00ff00);
        number.setTypeface(Typeface.MONOSPACE, Typeface.BOLD); number.setVisibility(View.GONE);
        info = label(root, 25, 0xff00e600);
        action = label(root, 23, 0xff00bf00);
        root.setOnClickListener(v -> toggle());
        FrameLayout screen=new FrameLayout(this);
        overlay=new BoxView(this,true);
        screen.addView(root);screen.addView(overlay);
        overlay.setOnClickListener(v->toggle());
        setContentView(screen);
        config(getIntent());
    }
    @Override protected void onNewIntent(Intent in) {
        super.onNewIntent(in);
        stop("传图已停止"); setIntent(in); config(in);
    }
    private static int clamp(int x, int lo, int hi) { return Math.max(lo, Math.min(hi, x)); }
    private void config(Intent i) {
        SharedPreferences settings = getPreferences(MODE_PRIVATE);
        proposed = Wire.normalize(settings.getString(Pairing.PREF, ""));
        autoPair = proposed.isEmpty();
        fps = clamp(i.getIntExtra("fps", 8), 1, 12);
        quality = clamp(i.getIntExtra("quality", 65), 35, 90);
        width = clamp(i.getIntExtra("width", 640), 320, 1280);
        host = i.getStringExtra("host");
        if (host != null && !host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) host = null;
        showReady("眼镜传图");
        if (foreground && autoPair) start();
    }
    private void showReady(String note) {
        title.setText(note); number.setVisibility(View.GONE);
        if (proposed.isEmpty()) {
            info.setText("连接小米热点\n在手机打开「眼镜取景台」");
            action.setText("单击开始配对"); return;
        }
        info.setText("已记住手机\n目标 " + fps + " 帧/秒   ·   JPEG " + quality
                + "\n" + (host == null ? "自动查找热点网关" : host));
        action.setText("单击开始传图");
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int key = e.getKeyCode();
        if (key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_SPACE) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) toggle();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }
    private void toggle() {
        if (permissionRequested || SystemClock.elapsedRealtime() - lastToggle < 450) return;
        lastToggle = SystemClock.elapsedRealtime();
        if (active != null && awaitingTap == active) {
            awaitingTap = null; action.setText("正在保存配对");
            active.decision.offer(true); return;
        }
        if (active != null) { stop("已停止"); return; }
        if (proposed.isEmpty()) { start(); return; }
        startWithPermission();
    }
    private void startWithPermission() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permissionRequested = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 42);
        } else start();
    }
    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        super.onRequestPermissionsResult(request, names, results);
        if (request != 42) return;
        permissionRequested = false;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            if (foreground) start(); else autoPair = true;
        }
        else showReady("需要相机授权");
    }
    private void start() {
        if (active != null || isFinishing() || isDestroyed()) return;
        autoPair = false;
        number.setVisibility(View.GONE);
        title.setText("正在连接"); info.setText("确认手机取景台在前台"); action.setText("单击停止");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Sender s = new Sender(); active = s; worker.execute(s);
    }
    private void stop(String note) {
        overlay.clear();
        Sender s = active;
        active = null; awaitingTap = null;
        if (s != null) s.cancel();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        showReady(note);
    }
    @Override protected void onResume() {
        super.onResume(); foreground = true;
        if (autoPair && !permissionRequested) start();
    }
    @Override protected void onPause() {
        foreground = false;
        if (active != null) { stop("已暂停"); autoPair = proposed.isEmpty(); }
        super.onPause();
    }
    @Override protected void onDestroy() { stop("已停止"); worker.shutdownNow(); super.onDestroy(); }

    private static Bitmap decodePreview(FrameReply reply) throws IOException {
        if (reply.image == null) return null;
        int offset=FrameReply.HEADER, length=reply.image.length-offset;
        BitmapFactory.Options bounds=new BitmapFactory.Options();
        bounds.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(reply.image,offset,length,bounds);
        boolean swap=reply.rotation==90 || reply.rotation==270;
        if (!"image/jpeg".equals(bounds.outMimeType) ||
                bounds.outWidth!=(swap?reply.height:reply.width) ||
                bounds.outHeight!=(swap?reply.width:reply.height))
            throw new IOException("回传画面与识别尺寸不匹配");
        Bitmap raw=BitmapFactory.decodeByteArray(reply.image,offset,length);
        if(raw==null) throw new IOException("无法解码手机回传画面");
        if(reply.rotation==0) return raw;
        Matrix rotation=new Matrix();
        rotation.setRotate(reply.rotation);
        Bitmap upright=Bitmap.createBitmap(raw,0,0,raw.getWidth(),raw.getHeight(),rotation,false);
        if(upright!=raw) raw.recycle();
        return upright;
    }

    private final class Sender implements Runnable, Pairing.Glasses {
        private final ArrayBlockingQueue<Boolean> decision = new ArrayBlockingQueue<>(1);
        private final String code = proposed, manual = host;
        private final int speed = fps, q = quality, w = width;
        private final int screenAngle = getWindowManager().getDefaultDisplay().getRotation() * 90;
        private volatile Socket socket;
        private volatile CameraFeed feed;
        void cancel() {
            decision.offer(false);
            CameraFeed f = feed;
            if (f != null) f.close();
            closeSocket(socket);
        }
        private void closeSocket(Socket s) {
            if (s != null) try { s.close(); } catch (Exception ignored) {}
        }
        private void status(String heading, String details) {
            ui.post(() -> { if (active == this) { overlay.clear(); title.setText(heading); info.setText(details); } });
        }
        @Override public void display(String pin) {
            ui.post(() -> {
                if (active != this) return;
                title.setText("在手机输入配对码");
                number.setText(pin.substring(0,3) + " " + pin.substring(3));
                number.setVisibility(View.VISIBLE);
                info.setText("90 秒内有效\n等待手机输入");
                action.setText("单击取消");
            });
        }
        @Override public boolean confirm() throws Exception {
            ui.post(() -> {
                if (active != this) return;
                awaitingTap = this;
                number.setVisibility(View.GONE); title.setText("确认配对");
                info.setText("仅当手机显示「数字已匹配」\n才确认并开始传图");
                action.setText("30 秒内单击右侧触控板确认");
            });
            return Pairing.awaitDecision(socket, decision, Pairing.TAP_SECONDS) && active == this;
        }
        private void bindPhone(Socket s) {
            try {
                String saved = Pairing.onGlasses(s, this);
                if (active != this) return;
                if (!getPreferences(MODE_PRIVATE).edit().putString(Pairing.PREF, saved).remove("pair").commit())
                    throw new IOException("保存配对失败");
                ui.post(() -> {
                    if (active != this) return;
                    proposed = saved;
                    stop("已配对");
                    if (foreground) startWithPermission();
                });
            } catch (Exception ex) {
                ui.post(() -> { if (active == this) {
                    stop("配对未完成"); info.setText("保持手机取景台在前台"); action.setText("单击重新连接");
                }});
            }
        }
        private void connectToPhone(Socket s) throws Exception {
            ConnectivityManager mgr = getSystemService(ConnectivityManager.class);
            for (Network n : mgr.getAllNetworks()) {
                NetworkCapabilities caps = mgr.getNetworkCapabilities(n);
                if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                LinkProperties props = mgr.getLinkProperties(n);
                if (props == null) continue;
                InetAddress dest = null;
                if (manual != null) dest = InetAddress.getByName(manual);
                else for (RouteInfo route : props.getRoutes()) {
                    if (route.isDefaultRoute() && route.getGateway() instanceof Inet4Address) {
                        dest = route.getGateway(); break;
                    }
                }
                if (!(dest instanceof Inet4Address) || !dest.isSiteLocalAddress()) continue;
                n.bindSocket(s);
                status("连接手机", dest.getHostAddress() + "  ·  " + Wire.PORT);
                s.connect(new InetSocketAddress(dest, Wire.PORT), 3000);
                return;
            }
            throw new IOException("请连接手机热点并检查网关");
        }
        @Override public void run() {
            while (active == this) {
                try (Socket s = new Socket()) {
                    socket = s;
                    if (active != this) return;
                    connectToPhone(s);
                    if (Pairing.needsPairing(s, code.isEmpty())) { bindPhone(s); return; }
                    Wire wire = new Wire(s, code, true);
                    if (active != this) return;
                    status("已配对", "相机启动中");
                    CameraFeed camera = new CameraFeed(getApplicationContext(), speed, q, w, screenAngle);
                    feed = camera;
                    try { loop(wire, camera, s); return; }
                    finally { camera.close(); feed = null; }
                } catch (Exception ex) {
                    if (active != this) return;
                    String msg = ex.getMessage();
                    if (msg == null || msg.length() > 56) msg = ex.getClass().getSimpleName();
                    status("连接中断，正在重试", msg + "\n请确认手机端已打开");
                    for (int i = 0; i < 20 && active == this; i++) SystemClock.sleep(100);
                }
            }
        }
        private void loop(Wire wire, CameraFeed camera, Socket s) throws Exception {
            Wire.Rate meter = new Wire.Rate();
            long last = SystemClock.elapsedRealtime();
            while (active == this) {
                if (camera.error != null || SystemClock.elapsedRealtime() - last > 5000) {
                    String problem = camera.error == null ? "相机超过 5 秒未出帧" : camera.error;
                    Log.w("FrameBridge", problem);
                    ui.post(() -> { if (active == this) { stop("相机异常"); info.setText(problem); } });
                    return;
                }
                CameraFeed.Packet packet = camera.queue.poll(150, TimeUnit.MILLISECONDS);
                if (packet == null || active != this) continue;
                Runnable timeout = () -> closeSocket(s);
                ui.postDelayed(timeout, 6000);
                FrameReply reply;
                try {
                    wire.send(packet.bytes);
                    reply = FrameReply.receive(wire, packet.id);
                } finally { ui.removeCallbacks(timeout); }
                if (active != this) return;
                // Only the phone's returned image is used as the lens background.
                final Bitmap matched=decodePreview(reply);
                final JSONObject data=reply.result;
                File temp = new File(getFilesDir(), "latest.tmp");
                try (FileOutputStream stream = new FileOutputStream(temp)) { stream.write(reply.json); }
                Os.rename(temp.getPath(), new File(getFilesDir(), "latest.json").getPath());
                long delay = (SystemClock.elapsedRealtimeNanos() - packet.start) / 1000000L;
                last = SystemClock.elapsedRealtime();
                double rate = meter.tick(last);
                camera.busy.set(false);
                String summary = String.format(Locale.ROOT, "%s   %.1f fps   %d ms",data.optString("text","已连接"),rate,delay);
                if (packet.id % Math.max(1, speed * 2) == 0) Log.i("FrameBridge", summary.replace('\n',' '));
                ui.post(()->{
                    if(active!=this)return;
                    title.setText("传图中");info.setText("正在等待新画面");
                    overlay.show(matched,reply.width,reply.height,data.optJSONArray("boxes"),summary);
                });
            }
        }
    }
}

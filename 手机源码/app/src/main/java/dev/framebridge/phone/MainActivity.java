package dev.framebridge.phone;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.text.InputFilter;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import java.util.concurrent.ArrayBlockingQueue;
import dev.framebridge.Pairing;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import dev.framebridge.Wire;
import dev.framebridge.FrameReply;
import dev.framebridge.BoxView;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int INK = 0xfff2f6f4, MINT = 0xff72e3bf, DIM = 0xffaac2c0;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile Receiver active;
    private volatile String code;
    private volatile boolean rePair;
    private Button pair, launch, install;
    private boolean launching;
    private boolean pairing;
    private AlertDialog dialog;
    private LinearLayout center;
    private RokidLauncher launcher;
    private String launchNote = "";
    private TextView status, key, fps, cost, size, last, helper;
    private ImageView preview;
    private Button rotate;
    private volatile int correction;
    private final FrameProcessor processor = new FrameProcessor();
    private final ExecutorService files=Executors.newSingleThreadExecutor();
    private Button session, review, library, display;
    private FrameLayout container;
    private LinearLayout mainScreen;
    private BoxView matches;
    private FacePage page;
    private boolean connected, ready, initFailed, pendingReview;
    private int lastCount=-1;

    private Button taskButton(String label,Runnable action) {
        Button b=new Button(this);b.setText(label);b.setAllCaps(false);
        b.setTextColor(MINT);b.setTextSize(14);b.setPadding(0,0,0,0);
        b.setBackground(surface(0xff193632));b.setOnClickListener(v->action.run());return b;
    }
    private void indicate(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void buttons(){
        boolean live=processor.live(),ending=processor.ending();
        FaceVault db=processor.vault();
        session.setEnabled(!ending && ready && connected);
        session.setText(initFailed?"模型未就绪":!ready?"加载模型中":ending?"正在结束":live?"结束并审核":"开始识别");
        session.setBackground(surface(live?0xff674735:0xff72e3bf));
        session.setTextColor(live?INK:0xff0a201c);
        session.setAlpha(session.isEnabled()?1:.48f);
        review.setText("待确认"+(db==null?"":"  "+db.count(true)));
        library.setText("人脸库"+(db==null?"":"  "+db.count(false)));
        review.setEnabled(db!=null&&!live&&!pairing);
        library.setEnabled(db!=null&&!live&&!pairing);
        review.setAlpha(review.isEnabled()?1:.5f);library.setAlpha(library.isEnabled()?1:.5f);
        display.setVisibility(connected?View.VISIBLE:View.GONE);
    }
    private void toggleSession(){
        if(processor.live()){finishSession(true);return;}
        if(!connected||!ready||page!=null)return;
        new AlertDialog.Builder(this).setTitle("开始本地识别？")
            .setMessage("请确认已获得画面中人员的同意。未匹配的人脸片段和特征将加密暂存到待确认页，直到你登记或拒绝。识别时无法入库。")
            .setNegativeButton("取消",null).setPositiveButton("开始识别",(d,i)->{
                if(!connected||!ready||processor.live()||page!=null||active==null)return;
                try{processor.start();buttons();}catch(Exception ex){indicate("请等待上轮结束后重试");}
            }).show();
    }
    private void finishSession(boolean reviewAfter){
        if(reviewAfter)pendingReview=true;
        processor.end();
        buttons();
        if(processor.live()){session.postDelayed(()->{if(!isDestroyed())finishSession(false);},60);return;}
        if(pendingReview&&active!=null&&!isFinishing()){
            pendingReview=false;
            if(page==null)openPage(true);
        }
    }
    private void openPage(boolean pending){
        if(page!=null||processor.live()||processor.vault()==null||pairing)return;
        page=new FacePage(this,processor.vault(),pending,files,this::backToLive);
        container.addView(page,new FrameLayout.LayoutParams(-1,-1));
        mainScreen.setVisibility(View.GONE);
    }
    private void backToLive(){
        if(page==null||!page.canLeave())return;
        container.removeView(page);page=null; mainScreen.setVisibility(View.VISIBLE); buttons();
    }
    @Override public void onBackPressed(){ if(page!=null)backToLive();else super.onBackPressed(); }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private GradientDrawable surface(int color) {
        GradientDrawable s = new GradientDrawable();
        s.setCornerRadius(dp(16)); s.setColor(color); return s;
    }
    private TextView text(LinearLayout root, String s, int sp, int color, int margin) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(margin); root.addView(t, lp); return t;
    }
    private TextView metric(LinearLayout parent, String label) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL); card.setGravity(Gravity.CENTER);
        parent.addView(card, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView val = text(card, "—", 21, INK, 0);
        val.setGravity(Gravity.CENTER); val.setTypeface(Typeface.DEFAULT_BOLD);
        text(card, label, 12, DIM, 1).setGravity(Gravity.CENTER);
        return val;
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_SECURE);
        code = Wire.normalize(getPreferences(MODE_PRIVATE).getString(Pairing.PREF, ""));
        launcher = new RokidLauncher(this, (note, busy) -> {
            launchNote = note; launching = busy;
            launch.setEnabled(!busy && !pairing); install.setEnabled(!busy && !pairing);
            if (!pairing && center.getVisibility() == View.VISIBLE) last.setText(note);
        });
        correction = getPreferences(Context.MODE_PRIVATE).getInt("rotation", 0);
        container=new FrameLayout(this);
        container.setBackgroundColor(0xff0c1519);
        LinearLayout root = mainScreen = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff0c1519);
        container.setOnApplyWindowInsetsListener((v,i) -> {
            v.setPadding(dp(20) + i.getSystemWindowInsetLeft(), dp(12) + i.getSystemWindowInsetTop(),
                    dp(20) + i.getSystemWindowInsetRight(), dp(10) + i.getSystemWindowInsetBottom());
            return i;
        });
        text(root, "RV101    /    本地人脸识别", 13, MINT, 0).setLetterSpacing(0.09f);
        status = text(root, "", 19, INK, 6);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        FrameLayout well = new FrameLayout(this);
        well.setBackground(surface(0xff16252a)); well.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 0, 1f);
        lp.topMargin = dp(14); root.addView(well, lp);
        preview = new ImageView(this); preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        well.addView(preview, new FrameLayout.LayoutParams(-1,-1));
        matches=new BoxView(this,false);well.addView(matches,new FrameLayout.LayoutParams(-1,-1));
        center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL); center.setGravity(Gravity.CENTER);
        center.setPadding(dp(10),dp(6),dp(10),dp(6));
        well.addView(center, new FrameLayout.LayoutParams(-1,-1));
        key = text(center, "", 18, MINT, 0); key.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        key.setGravity(Gravity.CENTER); key.setSingleLine();
        key.setAutoSizeTextTypeUniformWithConfiguration(10, 20, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        helper = text(center, "", 14, DIM, 15); helper.setGravity(Gravity.CENTER);
        launch = new Button(this);
        launch.setText("打开眼镜应用"); launch.setTextColor(0xff092b26);
        launch.setBackground(surface(MINT)); launch.setTextSize(16);
        launch.setOnClickListener(v -> launcher.request(false));
        lp = new LinearLayout.LayoutParams(-1,dp(48)); lp.setMargins(dp(16),dp(24),dp(16),0);
        center.addView(launch,lp);
        install = new Button(this); install.setText("安装或更新眼镜端"); install.setTextColor(MINT);
        install.setBackgroundColor(Color.TRANSPARENT); install.setTextSize(14);
        install.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("安装眼镜传图 3.2")
                .setMessage("通过 Rokid AI 将内置的眼镜应用安装到当前连接的眼镜。请先确认蓝牙连接的设备正确。")
                .setNegativeButton("取消", null)
                .setPositiveButton("安装", (d,i) -> launcher.request(true)).show());
        center.addView(install, new LinearLayout.LayoutParams(-1,dp(48)));
        LinearLayout stats = new LinearLayout(this);
        stats.setPadding(0, dp(16), 0, dp(14)); root.addView(stats, new LinearLayout.LayoutParams(-1,-2));
        fps = metric(stats, "完成帧率  fps"); cost = metric(stats, "手机处理  ms"); size = metric(stats, "图像大小  KB");
        last = text(root, "", 14, INK, 0);
        last.setMinLines(2); last.setMaxLines(3); last.setBackground(surface(0xff16252a));
        last.setPadding(dp(14),dp(12),dp(14),dp(12));
        rotate = new Button(this);
        rotate.setTextColor(MINT); rotate.setTextSize(14);
        rotate.setBackground(surface(0xff123632)); rotate.setAllCaps(false);
        rotate.setOnClickListener(v -> {
            correction = (correction + 90) % 360;
            getPreferences(Context.MODE_PRIVATE).edit().putInt("rotation", correction).apply();
            labelRotation();
        });
        LinearLayout controls=new LinearLayout(this);
        lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(10);
        root.addView(controls,lp);
        controls.addView(rotate,new LinearLayout.LayoutParams(0,dp(44),1)); labelRotation();
        display=taskButton("镜片 · 完整画面",()->display.setText(processor.toggleView()?"镜片 · 完整画面":"镜片 · 仅显示框"));
        LinearLayout.LayoutParams half=new LinearLayout.LayoutParams(0,dp(44),1);half.leftMargin=dp(6);
        controls.addView(display,half);
        pair = new Button(this);
        pair.setTextColor(MINT); pair.setTextSize(15); pair.setBackground(surface(0xff123632));
        pair.setOnClickListener(v -> {
            rePair = !rePair;
            listen();
        });
        root.addView(pair, new LinearLayout.LayoutParams(-1,dp(48)));
        LinearLayout actions=new LinearLayout(this);
        lp=new LinearLayout.LayoutParams(-1,dp(50));lp.topMargin=dp(10);root.addView(actions,lp);
        session=taskButton("开始识别",this::toggleSession);
        review=taskButton("待确认",()->openPage(true));library=taskButton("人脸库",()->openPage(false));
        for(Button button:new Button[]{session,review,library}){
            LinearLayout.LayoutParams spec=new LinearLayout.LayoutParams(0,-1,1);
            if(button!=session)spec.leftMargin=dp(6);actions.addView(button,spec);
        }
        container.addView(root,new FrameLayout.LayoutParams(-1,-1));
        setContentView(container);buttons();
        worker.execute(()->{
            try{processor.init(getApplicationContext());
                runOnUiThread(()->{if(!isDestroyed()){ready=true;buttons();}});
            }catch(Exception|LinkageError e){runOnUiThread(()->{
                if(isDestroyed())return;
                initFailed=true;buttons();indicate("本地模型或加密库初始化失败，请检查安装包和空间");
            });}
        });
    }
    private void labelRotation() { rotate.setText("旋转 90° · 当前 " + correction + "°"); }
    private void waiting(String message) {
        pairing = false; connected=false;matches.clear();buttons();
        boolean fresh = rePair || code.isEmpty();
        center.setVisibility(View.VISIBLE); rotate.setVisibility(View.GONE);
        pair.setVisibility(code.isEmpty() ? View.GONE : View.VISIBLE);
        pair.setText(rePair ? "取消重新配对" : "重新配对");
        status.setText(message); key.setText(fresh ? "等待眼镜连接" : "已记住眼镜");
        helper.setText(fresh ? "让眼镜连上本机热点，打开「眼镜传图」\n连接后，在此输入镜片显示的六位数"
                + (rePair ? "\n如眼镜正在待机，请单击右侧触控板" : "")
                : "保持眼镜连入本机热点\n打开「眼镜传图」，单击右侧触控板开始");
        launch.setEnabled(!launching); install.setEnabled(!launching);
        preview.setImageDrawable(null); fps.setText("—"); size.setText("—"); cost.setText("—");
        last.setText(launchNote.isEmpty() ? "眼镜上可以直接打开应用时，可跳过手机端启动步骤。" : launchNote);
    }
    @Override protected void onResume() {
        super.onResume();
        listen();
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request,result,data);
        if (request == RokidLauncher.REQUEST) launcher.authorized(result,data);
    }
    private void listen() {
        stopListener();
        waiting("眼镜取景台   ·   本机热点");
        Receiver r = new Receiver();
        active = r; worker.execute(r);
    }
    private void stopListener() {
        Receiver old = active; active = null;
        if (old != null) old.stop();
        hideDialog();
        preview.setImageDrawable(null);
    }
    @Override protected void onPause() {
        connected=false;processor.end();matches.clear();
        stopListener();
        super.onPause();
    }
    @Override protected void onDestroy() { launcher.close();worker.execute(processor::close);worker.shutdown(); files.shutdown();super.onDestroy(); }
    private void hideDialog() {
        if (dialog != null) { dialog.dismiss(); dialog = null; }
    }
    private void pairingStatus(String heading, String help) {
        pairing = true;buttons();
        status.setText("眼镜取景台   ·   正在配对");
        key.setText(heading); helper.setText(help);
        launch.setEnabled(false); install.setEnabled(false); pair.setVisibility(View.GONE);
        last.setText("确认配对前不会开启相机");
    }
    private static void close(Closeable c) { if (c != null) try { c.close(); } catch (Exception ignored) {} }
    private static String problem(Exception e) {
        if (e instanceof EOFException || e instanceof SocketException) return "连接已断开，等待重连";
        if (e instanceof SocketTimeoutException) return "接收超时，等待重连";
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
    private final class Receiver implements Runnable, Pairing.Phone {
        volatile ServerSocket server;
        volatile Socket client;
        private final ArrayBlockingQueue<Boolean> answer = new ArrayBlockingQueue<>(1);
        void stop() { answer.offer(false); close(client); close(server); }
        @Override public boolean enterNumber(String expected) throws Exception {
            answer.clear();
            post(() -> {
                pairingStatus("已发现眼镜","在手机输入镜片上的 6 位数");
                EditText digits = new EditText(MainActivity.this);
                digits.setInputType(InputType.TYPE_CLASS_NUMBER);
                digits.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
                digits.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
                digits.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
                digits.setSingleLine(true); digits.setGravity(Gravity.CENTER);
                digits.setTypeface(Typeface.MONOSPACE); digits.setTextSize(30); digits.setLetterSpacing(0.18f);
                digits.setHint("------");
                AlertDialog prompt = new AlertDialog.Builder(MainActivity.this)
                        .setTitle("输入眼镜上的 6 位数")
                        .setMessage("请在 90 秒内输入，随后在镜腿上确认。")
                        .setView(digits).setPositiveButton("配对",null)
                        .setNegativeButton("取消",(d,i) -> answer.offer(false))
                        .setOnCancelListener(d -> answer.offer(false)).create();
                dialog = prompt;
                prompt.setCanceledOnTouchOutside(false);
                prompt.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                prompt.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
                prompt.show();
                Pairing.Entry entry = new Pairing.Entry(expected);
                Button submit = prompt.getButton(AlertDialog.BUTTON_POSITIVE);
                submit.setOnClickListener(v -> {
                    String value = digits.getText().toString();
                    if (value.length() != 6) { digits.setError("请输入完整的 6 位数字"); return; }
                    if (entry.accept(value)) { submit.setEnabled(false); answer.offer(true); prompt.dismiss(); }
                    else if (entry.left() == 0) { answer.offer(false); prompt.dismiss(); }
                    else { digits.setText(""); digits.setError("数字不匹配，还可输入 " + entry.left() + " 次"); }
                });
                digits.setOnEditorActionListener((v,action,event) -> {
                    if (action != EditorInfo.IME_ACTION_DONE) return false;
                    submit.performClick(); return true;
                });
                digits.requestFocus();
            });
            try { return Pairing.awaitDecision(client,answer,Pairing.PIN_SECONDS) && active == this; }
            finally { post(MainActivity.this::hideDialog); }
        }
        @Override public void waitingForTap() {
            post(() -> pairingStatus("数字已匹配","请在 30 秒内单击眼镜右侧触控板\n确认配对并开始传图"));
        }
        void post(Runnable action) { runOnUiThread(() -> { if (active == this) action.run(); }); }
        @Override public void run() {
            try (ServerSocket listen = new ServerSocket()) {
                server = listen;
                if (active != this) return;
                listen.setReuseAddress(true);
                listen.bind(new InetSocketAddress(Wire.PORT), 1);
                while (active == this) {
                    try (Socket s = listen.accept()) {
                        client = s;
                        if (active != this) return;
                        if (!(s.getInetAddress() instanceof Inet4Address) || !s.getInetAddress().isSiteLocalAddress()) continue;
                        if (Pairing.needsPairing(s, rePair || code.isEmpty())) {
                            String saved = Pairing.onPhone(s, this);
                            if (active != this) return;
                            if (!getPreferences(MODE_PRIVATE).edit().putString(Pairing.PREF,saved).remove("pair").commit())
                                throw new IOException("配对保存失败");
                            code = saved; rePair = false;
                            post(() -> { launchNote = "请按镜片提示授予相机权限"; waiting("已配对，等待画面");
                                helper.setText("正在连接相机，请保持本页在前台\n如眼镜提示待机，请单击右侧触控板"); });
                            continue;
                        }
                        try { receive(s); }
                        finally {
                            if(processor.live()){
                                processor.end();
                                post(()->{connected=false;finishSession(true);});
                            }
                        }
                    } catch (Exception e) {
                        if (listen.isClosed()) break;
                        post(() -> waiting(problem(e)));
                    }
                }
            } catch (Exception e) { post(() -> waiting("监听失败  " + problem(e))); }
        }
        void receive(Socket s) throws Exception {
            Wire wire = new Wire(s, code, false);
            post(() -> {center.setVisibility(View.GONE); pair.setVisibility(View.GONE);
                rotate.setVisibility(View.VISIBLE); connected=true;buttons();
                status.setText("眼镜已连接"); launchNote = "";});
            Wire.Rate meter = new Wire.Rate();
            while (active == this) {
                byte[] packet = wire.receive(Wire.MAX_FRAME);
                long start = SystemClock.elapsedRealtimeNanos();
                if (packet.length < 14) throw new IOException("缺少帧数据");
                ByteBuffer head = ByteBuffer.wrap(packet);
                long id = head.getLong();
                int angle = head.getInt();
                if (id < 1 || angle < 0 || angle > 270 || angle % 90 != 0) throw new IOException("帧头无效");
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                final int length = packet.length - 12;
                BitmapFactory.decodeByteArray(packet, 12, length, opts);
                if (opts.outWidth < 1 || opts.outHeight < 1 || (long) opts.outWidth * opts.outHeight > 3000000 ||
                        !"image/jpeg".equals(opts.outMimeType)) throw new IOException("图像格式或大小不支持");
                Bitmap b = BitmapFactory.decodeByteArray(packet, 12, length);
                if (b == null) throw new IOException("无法解码 JPEG");
                int degrees = (angle + correction) % 360;
                if (degrees != 0) {
                    Matrix m = new Matrix(); m.setRotate(degrees);
                    Bitmap rotated = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, false);
                    if (rotated != b) b.recycle();
                    b = rotated;
                }
                final Bitmap upright = b;
                JSONObject data;
                try { data = processor.process(upright); }
                catch (Exception|LinkageError e) {
                    processor.end();
                    post(()->{buttons();indicate("识别已停止，请检查本机存储和模型");});
                    data = new JSONObject().put("error",true).put("preview",processor.lensPreview()).put("boxes",new org.json.JSONArray()).put("text","识别已停止");
                }
                final long ms = (SystemClock.elapsedRealtimeNanos() - start) / 1000000L;
                JSONObject result = new JSONObject().put("frameId", id).put("width", b.getWidth())
                        .put("height", b.getHeight()).put("rotation", degrees).put("processingMs", ms).put("result", data);
                int replyBytes = FrameReply.send(wire,result,packet);
                double rate = meter.tick(SystemClock.elapsedRealtime());
                String desc = data.optString("text", "已完成");
                org.json.JSONArray boxes=data.optJSONArray("boxes");
                int pending=processor.vault()==null?0:processor.vault().count(true);
                post(() -> {
                    if(lastCount!=pending){lastCount=pending;buttons();}
                    if(page!=null)return;
                    helper.setText(""); key.setText("");
                    matches.show(upright,upright.getWidth(),upright.getHeight(),boxes,"");
                    status.setText(desc+"   ·   " + upright.getWidth() + " × " + upright.getHeight());
                    fps.setText(rate == 0 ? "…" : String.format(Locale.ROOT,"%.1f",rate));
                    cost.setText(String.valueOf(ms));
                    size.setText(String.format(Locale.ROOT,"%.1f", length / 1024.0));
                    String tip=initFailed?"模型加载失败":processor.live()?
                            (pending>=FaceVault.LIMIT?"队列已满，请结束识别并清理":"识别中，结束后才能登记"):"点「开始识别」才会提取特征";
                    last.setText(String.format(Locale.ROOT,"已回传  #%d   ·   %.1f KB\n%s",id,replyBytes/1024.0,tip));
                });
            }
        }
    }
}

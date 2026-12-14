package dev.framebridge.phone;

import android.app.Activity;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Pair;
import com.rokid.cxr.link.CXRLink;
import com.rokid.cxr.link.callbacks.*;
import com.rokid.cxr.link.utils.CxrDefs;
import com.rokid.cxr.link.utils.GlassInfo;
import com.rokid.sprite.aiapp.externalapp.auth.*;
import java.io.*;

/** Optional, user-initiated CXR-L CustomApp installation and launch. Wi-Fi streaming is independent. */
final class RokidLauncher {
    private static final String PACKAGE = "dev.framebridge.glasses";
    static final int REQUEST = 921;
    interface Status { void show(String note, boolean busy); }
    private final Activity owner;
    private final Status status;
    private final Handler main = new Handler(Looper.getMainLooper());
    private CXRLink link;
    private boolean service, bluetooth, pending, installing, inFlight, closed;
    private int generation;
    private final Runnable expired = () -> finish("操作超时，请检查 Rokid AI 蓝牙连接与眼镜状态");
    RokidLauncher(Activity owner, Status status) { this.owner = owner; this.status = status; }
    private void note(String text) { if (!closed) status.show(text, true); }
    private void finish(String text) {
        if (closed || !pending) return;
        pending = inFlight = false; main.removeCallbacks(expired);
        status.show(text, false);
    }
    private void guard(Runnable action) {
        if (closed || !pending) return;
        try { action.run(); }
        catch (RuntimeException | LinkageError e) { finish("Rokid 服务不可用，请检查官方应用和设备版本"); }
    }
    void request(boolean install) {
        if (pending || closed) return;
        pending = true; installing = install; generation++;
        main.postDelayed(expired, 60000);
        guard(() -> {
            if (link != null && service && bluetooth) { ready(); return; }
            releaseLink();
            AuthorizationHelper helper = AuthorizationHelper.INSTANCE;
            if (!helper.isRequiredRokidAppInstalled(owner) && !helper.isRequiredHiRokidInstalled(owner)) {
                finish("请先安装或更新 Rokid AI 并连接眼镜，也可在眼镜上直接打开应用");
                return;
            }
            note("请在 Rokid 官方应用完成授权");
            Pair<Integer, Intent> result = helper.requestAuthorization(owner,
                    new GlassPermission[]{GlassPermission.CAMERA}, REQUEST);
            if (result != null) authorized(result.first, result.second);
        });
    }
    void authorized(int resultCode, Intent data) {
        guard(() -> {
            AuthResult auth = AuthorizationHelper.INSTANCE.parseAuthorizationResult(resultCode, data);
            if (!(auth instanceof AuthResult.AuthSuccess)) { finish("未授权，仍可直接在眼镜打开应用"); return; }
            String token = ((AuthResult.AuthSuccess) auth).getToken();
            if (token == null || token.isEmpty()) { finish("授权未完成，请重试"); return; }
            note("等待 Rokid AI 和眼镜蓝牙连接");
            final CXRLink fresh = new CXRLink(owner.getApplicationContext());
            link = fresh;
            if (!fresh.configCXRSession(new CxrDefs.CXRSession(CxrDefs.CXRSessionType.CUSTOMAPP, PACKAGE))) {
                finish("无法创建眼镜应用会话"); return;
            }
            fresh.setCXRLinkCbk(new ICXRLinkCbk() {
                public void onCXRLConnected(boolean ok) {
                    main.post(() -> { if (link == fresh) { service = ok; ready(); } });
                }
                public void onGlassBtConnected(boolean ok) {
                    main.post(() -> { if (link == fresh) { bluetooth = ok; ready(); } });
                }
                public void onGlassDeviceInfo(GlassInfo info) {}
                public void onGlassWearingStatus(boolean on) {}
                public void onGlassAiAssistStart() {}
                public void onGlassAiAssistStop() {}
                public void onGlassAiInterrupt(boolean interrupt) {}
            });
            if (!fresh.connect(token)) finish("无法连接 Rokid AI，请确认账号与授权");
        });
    }
    private void ready() {
        if (closed || !pending || !service || !bluetooth || inFlight) return;
        inFlight = true;
        final int op = generation;
        final IGlassAppCbk callback = new IGlassAppCbk() {
            private void result(Runnable work) {
                main.post(() -> { if (op == generation) guard(work); });
            }
            public void onInstallAppResult(boolean ok) {
                result(() -> {
                    if (!ok) { finish("安装失败，请确认眼镜允许安装或更新该应用"); return; }
                    note("已安装，正在打开眼镜传图");
                    link.appStart(PACKAGE + ".MainActivity", this);
                });
            }
            public void onOpenAppResult(boolean ok) {
                result(() -> finish(ok ? "眼镜应用已打开，请查看镜片提示" : "未能打开，请先安装或更新眼镜端"));
            }
            public void onQueryAppResult(boolean ok) {}
            public void onUnInstallAppResult(boolean ok) {}
            public void onStopAppResult(boolean ok) {}
            public void onGlassAppResume(boolean resumed) {}
        };
        main.removeCallbacks(expired);
        main.postDelayed(expired, installing ? 180000 : 30000);
        if (!installing) {
            note("正在打开眼镜传图");
            guard(() -> link.appStart(PACKAGE + ".MainActivity", callback));
            return;
        }
        note("正在传送眼镜端 3.2，请保持蓝牙连接");
        new Thread(() -> {
            File file = new File(owner.getFilesDir(), "glasses.apk");
            try (InputStream src = owner.getAssets().open("glasses.apk");
                 OutputStream dst = new FileOutputStream(file)) {
                byte[] buf = new byte[32768];
                for (int len; (len = src.read(buf)) != -1;) dst.write(buf,0,len);
            } catch (IOException e) {
                main.post(() -> { if (op == generation) finish("读取内置眼镜安装包失败"); });
                return;
            }
            main.post(() -> { if (op == generation) guard(() -> link.appUploadAndInstall(file.getAbsolutePath(),callback)); });
        }, "prepare-glasses").start();
    }
    private void releaseLink() {
        CXRLink old = link; link = null; service = bluetooth = false;
        if (old != null) try { old.disconnect(); } catch (RuntimeException | LinkageError ignored) {}
    }
    void close() { closed = true; main.removeCallbacksAndMessages(null); releaseLink(); }
}

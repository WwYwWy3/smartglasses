package dev.framebridge.glasses;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.*;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.*;
import android.util.Size;
import android.view.Surface;
import dev.framebridge.Wire;
import java.io.ByteArrayOutputStream;
import java.util.Collections;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/** All camera state, including shutdown, runs on one handler thread. */
final class CameraFeed {
    static class Packet {
        final long id, start;
        final byte[] bytes;
        Packet(long id, long start, byte[] bytes) { this.id = id; this.start = start; this.bytes = bytes; }
    }
    final ArrayBlockingQueue<Packet> queue = new ArrayBlockingQueue<>(1);
    final AtomicBoolean busy = new AtomicBoolean();
    volatile String error;
    volatile boolean stopped;
    private final HandlerThread thread = new HandlerThread("rv-camera");
    private final Handler handler;
    private final Context context;
    private final long period;
    private final int quality, requestedWidth, displayAngle;
    private CameraDevice device;
    private ImageReader reader;
    private CameraCaptureSession session;
    private int rotation;
    private long next, id;
    private byte[] nv21, scratch;
    private final ByteArrayOutputStream jpeg = new ByteArrayOutputStream(65536);

    CameraFeed(Context context, int fps, int quality, int requestedWidth, int displayAngle) {
        this.context = context;
        this.period = 1000000000L / fps;
        this.quality = quality;
        this.requestedWidth = requestedWidth;
        this.displayAngle = displayAngle;
        thread.start(); handler = new Handler(thread.getLooper()); handler.post(this::open);
    }
    private void fail(String s) {
        if (!stopped && error == null) error = s;
    }
    private static String reason(Exception ex) {
        return ex.getClass().getSimpleName() + " " + (ex.getMessage() == null ? "" : ex.getMessage());
    }
    @SuppressLint("MissingPermission")
    private void open() {
        if (stopped) return;
        try {
            CameraManager cm = context.getSystemService(CameraManager.class);
            String target = null; Size best = null; long score = Long.MAX_VALUE;
            for (String name : cm.getCameraIdList()) {
                CameraCharacteristics c = cm.getCameraCharacteristics(name);
                StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map == null) continue;
                Size[] sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
                if (sizes == null) continue;
                boolean back = Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK).equals(c.get(CameraCharacteristics.LENS_FACING));
                for (Size s : sizes) {
                    int w = s.getWidth(), h = s.getHeight();
                    if ((w & 1) != 0 || (h & 1) != 0 || w * (long) h > 2500000) continue;
                    long diff = Math.abs(w - requestedWidth) + Math.abs(h - requestedWidth * 3 / 4)
                            + (back ? 0 : 10000);
                    if (diff < score) {
                        score = diff;
                        best = s; target = name;
                        Integer sensor = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
                        rotation = ((sensor == null ? 0 : sensor) - displayAngle + 360) % 360;
                    }
                }
            }
            if (target == null) { fail("没有可用的 YUV 相机"); return; }
            reader = ImageReader.newInstance(best.getWidth(), best.getHeight(), ImageFormat.YUV_420_888, 3);
            reader.setOnImageAvailableListener(this::onFrame, handler);
            cm.openCamera(target, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice c) {
                    if (stopped) { c.close(); return; }
                    device = c;
                    try {
                        Surface out = reader.getSurface();
                        CaptureRequest.Builder request = c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        request.addTarget(out);
                        c.createCaptureSession(Collections.singletonList(out), new CameraCaptureSession.StateCallback() {
                            @Override public void onConfigured(CameraCaptureSession s) {
                                if (stopped) { s.close(); return; }
                                session = s;
                                try { s.setRepeatingRequest(request.build(), null, handler); }
                                catch (Exception ex) { fail(reason(ex)); }
                            }
                            @Override public void onConfigureFailed(CameraCaptureSession s) {
                                s.close(); fail("相机配置失败");
                            }
                        }, handler);
                    } catch (Exception ex) { fail(reason(ex)); }
                }
                @Override public void onDisconnected(CameraDevice c) { c.close(); fail("相机已断开"); }
                @Override public void onError(CameraDevice c, int code) { c.close(); fail("相机打开失败 " + code); }
            }, handler);
        } catch (Exception ex) { fail(reason(ex)); }
    }
    private void onFrame(ImageReader source) {
        if (stopped || error != null) return;
        try (Image img = source.acquireLatestImage()) {
            if (img == null) return;
            long t = SystemClock.elapsedRealtimeNanos();
            if (t < next || !busy.compareAndSet(false, true)) return;
            next = t - next > period ? t + period : next + period;
            int w = img.getWidth(), h = img.getHeight(), n = w * h;
            if (nv21 == null || nv21.length != n * 3 / 2) nv21 = new byte[n * 3 / 2];
            Image.Plane[] planes = img.getPlanes();
            for (int p = 0; p < 3; ++p) {
                Image.Plane plane = planes[p];
                if (scratch == null || scratch.length < plane.getRowStride()) scratch = new byte[plane.getRowStride()];
                Yuv.copy(plane.getBuffer(), plane.getRowStride(), plane.getPixelStride(),
                        p == 0 ? w : w / 2, p == 0 ? h : h / 2, nv21,
                        p == 0 ? 0 : n + (p == 1 ? 1 : 0), p == 0 ? 1 : 2, scratch);
            }
            jpeg.reset();
            if (!new YuvImage(nv21, ImageFormat.NV21, w, h, null)
                    .compressToJpeg(new Rect(0,0,w,h), quality, jpeg)) {
                fail("JPEG 编码失败"); return;
            }
            byte[] packet = Wire.frame(++id, rotation, jpeg.toByteArray());
            if (!queue.offer(new Packet(id, t, packet))) busy.set(false);
        } catch (Exception e) { fail(reason(e)); }
    }
    synchronized void close() {
        if (stopped) return;
        stopped = true;
        handler.post(() -> {
            if (session != null) session.close();
            if (device != null) device.close();
            if (reader != null) reader.close();
            thread.quitSafely();
        });
    }
}

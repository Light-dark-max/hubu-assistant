package com.hubu.energy;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.LuminanceSource;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** The camera frames and selected photo are decoded entirely on this phone. */
@SuppressWarnings("deprecation")
public final class QzxyScanActivity extends Activity implements SurfaceHolder.Callback {
    static final String RESULT_MAC = "deviceMac";
    private static final int CAMERA = 602, PHOTO = 603;
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final AtomicBoolean decoding = new AtomicBoolean();
    private SurfaceView preview;
    private TextView hint;
    private Camera camera;
    private boolean resumed, finished;
    private long nextFrame;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setFitsSystemWindows(true);
        getWindow().getDecorView().setSystemUiVisibility(0);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        preview = new SurfaceView(this);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        preview.getHolder().addCallback(this);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(12), dp(8), dp(12), dp(8));
        top.setBackgroundColor(0xd9000000);
        Button back = new Button(this);
        back.setText("返回");
        back.setOnClickListener(v -> finish());
        top.addView(back);
        TextView title = new TextView(this);
        title.setText("扫一扫");
        title.setPadding(dp(12), 0, 0, 0);
        title.setTextColor(Color.WHITE);
        title.setTextSize(21);
        top.addView(title);
        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setGravity(Gravity.CENTER_HORIZONTAL);
        footer.setPadding(dp(18), dp(14), dp(18), dp(18));
        footer.setBackgroundColor(0xe5000000);
        hint = new TextView(this);
        hint.setText("将趣智校园设备二维码对准画面中央");
        hint.setTextColor(Color.WHITE);
        hint.setTextSize(15);
        hint.setGravity(Gravity.CENTER);
        footer.addView(hint);
        Button photo = new Button(this);
        photo.setText("从相册选二维码");
        photo.setOnClickListener(v -> pickPhoto());
        footer.addView(photo);
        root.addView(footer, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        setContentView(root);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED && state == null)
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA);
    }

    @Override protected void onResume() { super.onResume(); resumed = true; startCamera(); }
    @Override protected void onPause() { resumed = false; releaseCamera(); super.onPause(); }
    @Override protected void onDestroy() { decoder.shutdownNow(); super.onDestroy(); }
    @Override public void surfaceCreated(SurfaceHolder holder) { startCamera(); }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }
    @Override public void surfaceDestroyed(SurfaceHolder holder) { releaseCamera(); }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] grants) {
        super.onRequestPermissionsResult(request, names, grants);
        if (request != CAMERA) return;
        if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) startCamera();
        else hint.setText("未授权相机，可以从相册选二维码。");
    }

    private void startCamera() {
        if (!resumed || camera != null || finished || !preview.getHolder().getSurface().isValid()
                || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            Camera.CameraInfo info = new Camera.CameraInfo();
            int index = -1;
            for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) { index = i; break; }
            }
            if (index == -1) throw new IllegalStateException();
            camera = Camera.open(index);
            int rotation = getWindowManager().getDefaultDisplay().getRotation();
            int angle = rotation == Surface.ROTATION_90 ? 90 : rotation == Surface.ROTATION_180 ? 180
                    : rotation == Surface.ROTATION_270 ? 270 : 0;
            camera.setDisplayOrientation((info.orientation - angle + 360) % 360);
            android.hardware.Camera.Parameters config = camera.getParameters();
            config.setPreviewFormat(ImageFormat.NV21);
            List<String> focus = config.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                config.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            List<Camera.Size> sizes = config.getSupportedPreviewSizes();
            Camera.Size best = config.getPreviewSize();
            if (sizes != null) for (Camera.Size option : sizes) {
                if (Math.abs(option.width - 1280) + Math.abs(option.height - 720)
                        < Math.abs(best.width - 1280) + Math.abs(best.height - 720)) best = option;
            }
            config.setPreviewSize(best.width, best.height);
            camera.setParameters(config);
            Camera.Size size = camera.getParameters().getPreviewSize();
            camera.setPreviewDisplay(preview.getHolder());
            camera.setPreviewCallback((data, source) -> frame(data, size.width, size.height));
            camera.startPreview();
        } catch (Exception e) {
            releaseCamera();
            hint.setText("相机无法使用，可以从相册选二维码。");
        }
    }

    private void releaseCamera() {
        if (camera != null) {
            try { camera.setPreviewCallback(null); camera.stopPreview(); }
            catch (RuntimeException ignored) { }
            camera.release();
            camera = null;
        }
    }

    private void frame(byte[] data, int width, int height) {
        long time = SystemClock.elapsedRealtime();
        if (finished || data == null || data.length < width * height || time < nextFrame || !decoding.compareAndSet(false, true)) return;
        nextFrame = time + 220;
        byte[] luma = java.util.Arrays.copyOf(data, width * height);
        decoder.execute(() -> {
            try {
                decode(new PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false));
            } finally { decoding.set(false); }
        });
    }

    private void pickPhoto() {
        try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), PHOTO); }
        catch (android.content.ActivityNotFoundException e) { hint.setText("手机没有可用的图片选择器。"); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PHOTO || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        decoder.execute(() -> {
            boolean found = false;
            Bitmap bitmap = null;
            try {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                try (InputStream in = getContentResolver().openInputStream(uri)) { BitmapFactory.decodeStream(in, null, options); }
                options.inJustDecodeBounds = false;
                options.inSampleSize = 1;
                while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 2048) options.inSampleSize *= 2;
                try (InputStream in = getContentResolver().openInputStream(uri)) { bitmap = BitmapFactory.decodeStream(in, null, options); }
                if (bitmap != null) {
                    int w = bitmap.getWidth(), h = bitmap.getHeight();
                    int[] pixels = new int[w * h];
                    bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
                    found = decode(new RGBLuminanceSource(w, h, pixels));
                }
            } catch (Exception ignored) { }
            finally { if (bitmap != null) bitmap.recycle(); }
            if (!found) runOnUiThread(() -> hint.setText("未识别到兼容的趣智校园设备码。可换张图重试，或用趣智校园 App 扫码。"));
        });
    }

    private boolean decode(LuminanceSource image) {
        try {
            String raw = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(image))).getText();
            String mac = QzxyApi.deviceMac(raw);
            if (mac.isEmpty()) {
                runOnUiThread(() -> {
                    if (!finished) hint.setText("此二维码格式暂不支持。可对准另一张设备码，或用趣智校园 App 扫码。");
                });
                return false;
            }
            runOnUiThread(() -> {
                if (finished || isFinishing()) return;
                finished = true;
                setResult(RESULT_OK, new Intent().putExtra(RESULT_MAC, mac));
                finish();
            });
            return true;
        } catch (Exception ignored) { return false; }
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}

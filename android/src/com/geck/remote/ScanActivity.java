package com.geck.remote;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Paint;
import android.graphics.RectF;
import android.hardware.Camera;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;

import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;

/**
 * QR scanner using the built-in camera and an embedded ZXing decoder.
 * Recognises geck://host:port/code payloads shown in the Windows app.
 */
public class ScanActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    private static final int REQ_CAMERA = 11;

    private SurfaceView surfaceView;
    private Overlay overlay;
    private TextView hint;
    private TextView torchBtn;
    private Camera camera;
    private boolean torchOn = false;
    private int previewW = 640, previewH = 480;

    private final MultiFormatReader reader = new MultiFormatReader();
    private byte[] workBuf;
    private boolean busy = false;
    private boolean gotResult = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.applyWindow(this, true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        Map<DecodeHintType, Object> hints = new EnumMap<DecodeHintType, Object>(DecodeHintType.class);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        reader.setHints(hints);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(this);
        surfaceView.getHolder().addCallback(this);
        root.addView(surfaceView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlay = new Overlay(this);
        root.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        TextView title = Ui.text(this, "Наведите камеру на QR-код в окне ПК", 14f, 0xFFFFFFFF, true);
        title.setShadowLayer(4f, 0f, 1f, 0xCC000000);
        top.addView(title, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        torchBtn = Ui.text(this, "Фонарик", 14f, Ui.ACCENT, true);
        torchBtn.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        torchBtn.setBackground(Ui.pill(0xAA1A222B, 0xFF2C3A48, this));
        torchBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleTorch(); }
        });
        top.addView(torchBtn);
        TextView cancel = Ui.text(this, "Отмена", 14f, 0xFFFFFFFF, true);
        cancel.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        cancel.setBackground(Ui.pill(0xAA1A222B, 0xFF2C3A48, this));
        LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.leftMargin = Ui.dp(this, 8);
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { finish(); }
        });
        top.addView(cancel, cp);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.TOP;
        root.addView(top, tlp);

        hint = Ui.text(this, "Ищу камеру…", 13f, 0xFFFFFFFF, false);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        hint.setBackground(Ui.pill(0xAA1A222B, 0xFF2C3A48, this));
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = Ui.dp(this, 36);
        root.addView(hint, hlp);

        setContentView(root);

        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == REQ_CAMERA) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) {
                hint.setText("Ищу камеру…");
                if (surfaceView.getHolder().getSurface() != null && surfaceView.getHolder().getSurface().isValid()) {
                    openCamera();
                }
            } else {
                hint.setText("Нет доступа к камере. Разрешите его в настройках приложения или введите адрес вручную.");
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        gotResult = false;
    }

    @Override
    protected void onPause() {
        super.onPause();
        closeCamera();
    }

    // SurfaceHolder.Callback ------------------------------------------------------

    public void surfaceCreated(SurfaceHolder holder) {
        openCamera();
    }

    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        // preview size fixed at open; nothing to do
    }

    public void surfaceDestroyed(SurfaceHolder holder) {
        closeCamera();
    }

    private void openCamera() {
        if (camera != null) return;
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            hint.setText("Ожидание разрешения на камеру…");
            return;
        }
        try {
            int camId = -1;
            int n = Camera.getNumberOfCameras();
            for (int i = 0; i < n; i++) {
                Camera.CameraInfo info = new Camera.CameraInfo();
                Camera.getCameraInfo(i, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) { camId = i; break; }
                if (camId < 0) camId = i;
            }
            if (camId < 0) { hint.setText("Камера не найдена. Введите адрес вручную."); return; }
            camera = Camera.open(camId);
            Camera.Parameters p = camera.getParameters();
            Camera.Size best = null;
            for (Camera.Size s : p.getSupportedPreviewSizes()) {
                int px = s.width * s.height;
                if (px <= 1280 * 720 && (best == null || px > best.width * best.height)) best = s;
            }
            if (best != null) { previewW = best.width; previewH = best.height; p.setPreviewSize(previewW, previewH); }
            p.setPreviewFormat(ImageFormat.NV21);
            try {
                if (p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                    p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                } else if (p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                    p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
                }
            } catch (Exception ignored) { }
            camera.setParameters(p);
            Camera.CameraInfo info = new Camera.CameraInfo();
            Camera.getCameraInfo(camId, info);
            int deg = info.orientation;
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) deg = (360 - deg) % 360;
            camera.setDisplayOrientation(deg);
            camera.setPreviewDisplay(surfaceView.getHolder());
            int bufSize = previewW * previewH * ImageFormat.getBitsPerPixel(ImageFormat.NV21) / 8;
            camera.addCallbackBuffer(new byte[bufSize]);
            workBuf = new byte[bufSize];
            camera.setPreviewCallbackWithBuffer(this);
            camera.startPreview();
            hint.setText("Наведите камеру на QR-код в окне ПК");
            applyTorch();
        } catch (IOException e) {
            hint.setText("Не удалось открыть камеру: " + e.getMessage());
            closeCamera();
        } catch (RuntimeException e) {
            hint.setText("Камера недоступна: " + e.getMessage());
            closeCamera();
        }
    }

    private void closeCamera() {
        Camera c = camera;
        camera = null;
        if (c != null) {
            try { c.setPreviewCallbackWithBuffer(null); } catch (Exception ignored) { }
            try { c.stopPreview(); } catch (Exception ignored) { }
            try { c.release(); } catch (Exception ignored) { }
        }
    }

    private void toggleTorch() {
        torchOn = !torchOn;
        applyTorch();
    }

    private void applyTorch() {
        Camera c = camera;
        if (c == null) return;
        try {
            Camera.Parameters p = c.getParameters();
            if (p.getSupportedFlashModes() != null && p.getSupportedFlashModes().contains(Camera.Parameters.FLASH_MODE_TORCH)) {
                p.setFlashMode(torchOn ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF);
                c.setParameters(p);
            }
        } catch (Exception ignored) { }
    }

    // Camera.PreviewCallback -------------------------------------------------------

    public void onPreviewFrame(byte[] data, Camera cam) {
        if (data == null) return;
        if (gotResult || busy) {
            if (cam != null) cam.addCallbackBuffer(data);
            return;
        }
        busy = true;
        try {
            int w = previewW, h = previewH;
            int expected = w * h * 3 / 2;
            if (data.length >= expected) {
                // copy out of the camera buffer, return it immediately
                if (workBuf == null || workBuf.length < expected) workBuf = new byte[expected];
                System.arraycopy(data, 0, workBuf, 0, expected);
                if (cam != null) cam.addCallbackBuffer(data);
                data = null;

                PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(workBuf, w, h, 0, 0, w, h, false);
                BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(source));
                try {
                    Result r = reader.decodeWithState(bitmap);
                    final String text = r.getText();
                    handleDecoded(text);
                } catch (Exception notFound) {
                    // try the lower-resolution barcode reader's general case with a center crop
                    try {
                        PlanarYUVLuminanceSource crop = new PlanarYUVLuminanceSource(workBuf, w, h, w / 8, h / 8, w * 3 / 4, h * 3 / 4, false);
                        Result r2 = reader.decodeWithState(new BinaryBitmap(new HybridBinarizer(crop)));
                        handleDecoded(r2.getText());
                    } catch (Exception ignored) { }
                } finally {
                    reader.reset();
                }
            } else if (cam != null) {
                cam.addCallbackBuffer(data);
            }
        } finally {
            busy = false;
        }
    }

    private void handleDecoded(final String text) {
        if (text == null || gotResult) return;
        String[] host = new String[1];
        int[] port = new int[1];
        final String[] code = new String[1];
        final boolean ok = DeviceConfig.parseQr(text, host, port, code);
        if (!ok) {
            runOnUiThread(new Runnable() {
                public void run() {
                    hint.setText("Это не QR-код Geck Remote. Ищите код, показанный в окне ПК.");
                }
            });
            return;
        }
        gotResult = true;
        runOnUiThread(new Runnable() {
            public void run() {
                boolean auto = code[0] != null && code[0].length() > 0;
                Intent out = new Intent();
                out.putExtra("qr", text);
                out.putExtra("autoconnect", auto);
                setResult(RESULT_OK, out);
                finish();
                // MainActivity is brought back to the top and receives onNewIntent with the QR payload
                Intent main = new Intent(ScanActivity.this, MainActivity.class);
                main.putExtra("qr", text);
                main.putExtra("autoconnect", auto);
                main.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                startActivity(main);
            }
        });
    }

    /** Dark overlay with a cut-out scan window. */
    private static final class Overlay extends View {
        private final Paint dim = new Paint();
        private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        Overlay(android.content.Context c) {
            super(c);
            dim.setColor(0x99000000);
            frame.setStyle(Paint.Style.STROKE);
            frame.setColor(0xFF3DDC97);
            frame.setStrokeWidth(3f * c.getResources().getDisplayMetrics().density);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float side = Math.min(w, h) * 0.68f;
            float left = (w - side) / 2f, top = (h - side) / 2f;
            rect.set(left, top, left + side, top + side);
            c.drawRect(0, 0, w, top, dim);
            c.drawRect(0, top + side, w, h, dim);
            c.drawRect(0, top, left, top + side, dim);
            c.drawRect(left + side, top, w, top + side, dim);
            float r = side * 0.06f;
            c.drawRoundRect(rect, r, r, frame);
        }
    }
}

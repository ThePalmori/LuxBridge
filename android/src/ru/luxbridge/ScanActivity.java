package ru.luxbridge;

import android.app.Activity;
import android.content.Intent;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SuppressWarnings("deprecation")
public final class ScanActivity extends Activity implements SurfaceHolder.Callback {
    private Camera camera;
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout frame = new FrameLayout(this);
        SurfaceView preview = new SurfaceView(this);
        frame.addView(preview);
        TextView tip = new TextView(this);
        tip.setText("Наведите камеру на QR-код LuxBridge");
        tip.setGravity(Gravity.CENTER);
        tip.setTextSize(17);
        tip.setPadding(24, 22, 24, 22);
        tip.setBackgroundColor(0xD9192D26);
        FrameLayout.LayoutParams overlay = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        overlay.bottomMargin = (int) (48 * getResources().getDisplayMetrics().density);
        frame.addView(tip, overlay);
        setContentView(frame);
        preview.getHolder().addCallback(this);
    }

    @Override public void surfaceCreated(SurfaceHolder surface) {}

    @Override public void surfaceChanged(SurfaceHolder surface, int format, int width, int height) {
        release();
        try {
            int cameraId = 0;
            Camera.CameraInfo info = new Camera.CameraInfo();
            for (; cameraId < Camera.getNumberOfCameras(); cameraId++) {
                Camera.getCameraInfo(cameraId, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) break;
            }
            camera = Camera.open(cameraId);
            int rotation = getWindowManager().getDefaultDisplay().getRotation();
            int degrees = rotation == Surface.ROTATION_90 ? 90
                    : rotation == Surface.ROTATION_180 ? 180 : rotation == Surface.ROTATION_270 ? 270 : 0;
            camera.setDisplayOrientation((info.orientation - degrees + 360) % 360);
            Camera.Parameters params = camera.getParameters();
            List<String> focus = params.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(params);
            camera.setPreviewDisplay(surface);
            camera.startPreview();
            camera.setOneShotPreviewCallback(this::decode);
        } catch (Exception error) {
            release();
            Toast.makeText(this, "Камера недоступна. Вставьте код сопряжения вручную.", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void decode(byte[] data, Camera source) {
        Camera.Size size = source.getParameters().getPreviewSize();
        decoder.execute(() -> {
            String code = null;
            try {
                PlanarYUVLuminanceSource luminance = new PlanarYUVLuminanceSource(data, size.width, size.height,
                        0, 0, size.width, size.height, false);
                Result result = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(luminance)));
                if (result.getText().startsWith("LB1|")) code = result.getText();
            } catch (com.google.zxing.ReaderException ignored) {}
            String found = code;
            runOnUiThread(() -> {
                if (source != camera || isFinishing()) return;
                if (found == null) {
                    getWindow().getDecorView().postDelayed(() -> {
                        if (source == camera) source.setOneShotPreviewCallback(this::decode);
                    }, 120);
                } else {
                    setResult(RESULT_OK, new Intent().putExtra("code", found));
                    finish();
                }
            });
        });
    }

    @Override public void surfaceDestroyed(SurfaceHolder surface) { release(); }

    private void release() {
        if (camera != null) {
            camera.release();
            camera = null;
        }
    }

    @Override public void onDestroy() {
        release();
        decoder.shutdownNow();
        super.onDestroy();
    }
}

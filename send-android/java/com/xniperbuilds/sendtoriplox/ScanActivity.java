package com.xniperbuilds.sendtoriplox;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the pairing QR code off the PC's screen.
 *
 * The phone's own camera app can read that code too, but it opens the
 * pairing page in a browser first, and on some phones that page never hands
 * back to this app. Scanning here goes straight from the PC's screen to a
 * paired phone.
 *
 * The camera is open only while this screen is in front, and the frames never
 * leave the phone: each one is read for a QR code and dropped.
 *
 * Uses the old Camera API on purpose. It is deprecated, but it is still on
 * every Android this app supports, and Camera2 would be several times the
 * code for a screen that shows one preview and reads one code.
 */
public class ScanActivity extends Activity
        implements SurfaceHolder.Callback, Camera.PreviewCallback {

    static final String EXTRA_CODE = "code";
    private static final int ASK_CAMERA = 41;

    private SurfaceView preview;
    private TextView hint;
    private Camera camera;
    private boolean surfaceReady;
    private int frameW, frameH;

    private HandlerThread worker;
    private Handler work;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final QRCodeReader reader = new QRCodeReader();
    private final Map<DecodeHintType, Object> hints =
            new EnumMap<DecodeHintType, Object>(DecodeHintType.class);
    private volatile boolean finished;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.scan);
        preview = (SurfaceView) findViewById(R.id.preview);
        hint = (TextView) findViewById(R.id.scanHint);
        preview.getHolder().addCallback(this);

        hints.put(DecodeHintType.POSSIBLE_FORMATS,
                Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);

        findViewById(R.id.scanCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                finish();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        worker = new HandlerThread("riplox-scan");
        worker.start();
        work = new Handler(worker.getLooper());
        if (checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            // Once per visit. The permission dialog pauses this screen, and
            // closing it resumes it - so asking on every resume turned Deny
            // into the same dialog straight back, over and over.
            if (!asked) {
                asked = true;
                requestPermissions(new String[] {Manifest.permission.CAMERA}, ASK_CAMERA);
            }
            return;
        }
        open();
    }

    private boolean asked;

    @Override
    protected void onPause() {
        close();
        if (worker != null) {
            worker.quitSafely();
            worker = null;
            work = null;
        }
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code != ASK_CAMERA) {
            return;
        }
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            open();
        } else {
            // Not a dead end: pasting the code still works, and that screen
            // is one tap back.
            hint.setText(R.string.camera_denied);
        }
    }

    // -- camera ---------------------------------------------------------------

    private void open() {
        if (camera != null || !surfaceReady || finished) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        try {
            int id = backCamera();
            camera = Camera.open(id);

            Camera.Parameters p = camera.getParameters();
            Camera.Size size = pickSize(p.getSupportedPreviewSizes());
            p.setPreviewSize(size.width, size.height);
            List<String> modes = p.getSupportedFocusModes();
            if (modes != null && modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            } else if (modes != null && modes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            }
            camera.setParameters(p);
            frameW = size.width;
            frameH = size.height;

            Camera.CameraInfo info = new Camera.CameraInfo();
            Camera.getCameraInfo(id, info);
            // The screen is locked to portrait, so the sensor's own mounting
            // angle is the whole correction.
            camera.setDisplayOrientation(info.orientation % 360);
            fitPreview(info.orientation % 180 != 0);

            camera.setPreviewDisplay(preview.getHolder());
            camera.startPreview();
            camera.setOneShotPreviewCallback(this);
        } catch (Exception exc) {
            close();
            hint.setText(R.string.camera_failed);
        }
    }

    private void close() {
        if (camera == null) {
            return;
        }
        try {
            camera.setPreviewCallback(null);
            camera.stopPreview();
        } catch (Exception ignored) {
            // already gone
        }
        camera.release();
        camera = null;
    }

    private static int backCamera() {
        Camera.CameraInfo info = new Camera.CameraInfo();
        for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
            Camera.getCameraInfo(i, info);
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) {
                return i;
            }
        }
        return 0;
    }

    /**
     * The size nearest 1280x720. Bigger frames are slower to read and gain
     * nothing on a code held a hand's width away; much smaller ones lose the
     * fine modules of a pairing code, which is a dense one.
     */
    private static Camera.Size pickSize(List<Camera.Size> sizes) {
        Camera.Size best = sizes.get(0);
        long target = 1280L * 720L;
        long bestGap = Long.MAX_VALUE;
        for (Camera.Size s : sizes) {
            long gap = Math.abs((long) s.width * s.height - target);
            if (gap < bestGap) {
                best = s;
                bestGap = gap;
            }
        }
        return best;
    }

    /** The preview at the camera's own shape, so the code is not stretched. */
    private void fitPreview(boolean rotated) {
        int w = rotated ? frameH : frameW;
        int h = rotated ? frameW : frameH;
        View parent = (View) preview.getParent();
        int width = parent.getWidth();
        if (width <= 0) {
            return;
        }
        ViewGroup.LayoutParams lp = preview.getLayoutParams();
        lp.width = width;
        lp.height = (int) ((long) width * h / w);
        preview.setLayoutParams(lp);
    }

    // -- reading --------------------------------------------------------------

    @Override
    public void onPreviewFrame(final byte[] data, final Camera cam) {
        final Handler h = work;
        if (h == null || finished) {
            return;
        }
        final int w = frameW;
        final int ht = frameH;
        h.post(new Runnable() {
            @Override
            public void run() {
                String text = read(data, w, ht);
                found(text);
            }
        });
    }

    private String read(byte[] data, int w, int h) {
        try {
            PlanarYUVLuminanceSource source =
                    new PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false);
            Result result = reader.decode(new BinaryBitmap(new HybridBinarizer(source)), hints);
            return result.getText();
        } catch (Exception nothingThere) {
            // NotFound / Checksum / Format all mean "not this frame".
            return null;
        } finally {
            reader.reset();
        }
    }

    private void found(final String text) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (finished) {
                    return;
                }
                if (text != null) {
                    String code = PairCode.from(text);
                    if (code != null) {
                        finished = true;
                        setResult(RESULT_OK, new Intent().putExtra(EXTRA_CODE, code));
                        finish();
                        return;
                    }
                    // A QR code, just not this one - the app's own download
                    // code sits on the same screen of Riplox.
                    hint.setText(R.string.scan_not_pairing);
                }
                if (camera != null) {
                    camera.setOneShotPreviewCallback(ScanActivity.this);
                }
            }
        });
    }

    // -- surface --------------------------------------------------------------

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        open();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
        // open() already sized the preview to the camera's shape.
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        close();
    }
}

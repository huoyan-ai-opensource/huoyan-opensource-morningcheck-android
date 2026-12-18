package cc.huoyan.opensource.morningcheck;

import android.Manifest;
import android.content.pm.PackageManager;
import android.view.TextureView;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.function.Consumer;

import cc.huoyan.opensource.morningcheck.camera.CameraSource;

/**
 * 身份采集页面共享相机预览和权限；离开页面立即释放相机。
 */
public abstract class CameraMorningActivity extends BaseMorningActivity {
    protected CameraSource camera;
    protected DetectionOverlay overlay;
    protected volatile CameraSource.Frame latestFrame;
    protected volatile int session, cameraGeneration;
    private int latestFrameSession;
    protected String cameraError = "";

    protected String cameraForStage() {
        return setting("face_camera", "");
    }

    protected String cameraRole() {
        return "face";
    }

    protected void onCameraFrame(CameraSource.Frame frame) {
    }

    /** 在相机线程判断是否需要转帧，暂停期间保留硬件预览。 */
    protected abstract boolean needsCameraFrames();

    /**
     * 回执处理完再取忙碌期间的新帧。若相机已先交付更新的帧，由正常取帧入口处理，避免重复送检。
     */
    protected final void requestNewerFrame(CameraSource.Frame completed, Consumer<CameraSource.Frame> send) {
        CameraSource.Frame next = latestFrame;
        if (next == null || next.receivedAtNanos <= completed.receivedAtNanos || latestFrameSession != session)
            return;
        main.post(() -> {
            if (next == latestFrame && latestFrameSession == session && foreground && !destroyed && needsCameraFrames()
                    && camera != null && camera.isCurrentFrame(next)) send.accept(next);
        });
    }

    protected void onCameraError() {
    }

    @Override
    protected void beforeRender() {
        session++;
        stopCamera();
    }

    @Override
    protected void onStop() {
        session++;
        stopCamera();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        stopCamera();
        super.onDestroy();
    }

    protected FrameLayout previewFrame() {
        return previewFrame(R.layout.view_camera_preview);
    }

    protected FrameLayout previewFrame(int layout) {
        final int previewGeneration = ++cameraGeneration;
        FrameLayout preview = (FrameLayout) getLayoutInflater().inflate(layout, content, false);
        TextureView texture = preview.findViewById(R.id.camera_texture);
        overlay = preview.findViewById(R.id.camera_overlay);
        camera = new CameraSource(this, texture, new CameraSource.Listener() {
            private CameraSource.Frame pending;
            private int pendingSession;

            @Override
            public synchronized void onFrame(CameraSource.Frame frame) {
                if (previewGeneration != cameraGeneration) return;
                boolean post = pending == null;
                pending = frame;
                pendingSession = session;
                if (post && !main.post(this::deliverLatest)) pending = null;
            }

            private void deliverLatest() {
                CameraSource.Frame frame;
                int frameSession;
                synchronized (this) {
                    frame = pending;
                    pending = null;
                    frameSession = pendingSession;
                }
                if (previewGeneration != cameraGeneration || frameSession != session || !needsCameraFrames()
                        || camera == null || !camera.isCurrentFrame(frame)) return;
                latestFrameSession = frameSession;
                latestFrame = frame;
                onCameraFrame(frame);
            }

            @Override
            public void onError(String message) {
                if (previewGeneration != cameraGeneration) return;
                latestFrame = null;
                cameraError = message;
                onCameraError();
            }
        });
        camera.enableContinuousFrames(this::needsCameraFrames);
        camera.preferJpeg(sdk::usesWebSocket);
        return preview;
    }

    protected void ensureCamera(String id) {
        if (!foreground || camera == null) return;
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CAMERA}, 20);
            return;
        }
        camera.start(id, cc.huoyan.opensource.morningcheck.camera.CameraImageOptions.read(prefs, cameraRole()));
    }

    protected void stopCamera() {
        cameraGeneration++;
        latestFrame = null;
        if (camera != null) {
            camera.close();
            camera = null;
        }
        overlay = null;
    }

    public void onRequestPermissionsResult(int code, @NonNull String[] permissions, @NonNull int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code == 20) {
            if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED)
                ensureCamera(cameraForStage());
            else {
                cameraError = getString(R.string.i18n_a_camera_permission_is_denied_allow_it_in_system_app_settings);
                onCameraError();
                notice(cameraError);
            }
        }
    }
}

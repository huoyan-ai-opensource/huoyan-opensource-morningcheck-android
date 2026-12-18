package cc.huoyan.opensource.morningcheck;

import static cc.huoyan.opensource.morningcheck.data.Jsons.obj;
import static cc.huoyan.opensource.morningcheck.data.Jsons.put;

import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import cc.huoyan.morningcheck.sdk.client.HuoyanClient;
import cc.huoyan.opensource.morningcheck.camera.CameraImageOptions;
import cc.huoyan.opensource.morningcheck.camera.CameraSource;
import cc.huoyan.opensource.morningcheck.camera.CheckPhotoAnnotator;
import cc.huoyan.opensource.morningcheck.camera.HandEvidenceCapture;
import cc.huoyan.opensource.morningcheck.camera.PreviewFaceDetector;
import cc.huoyan.opensource.morningcheck.data.RecordPolicy;
import cc.huoyan.opensource.morningcheck.domain.CaptureSession;
import cc.huoyan.opensource.morningcheck.domain.CheckGuidance;
import cc.huoyan.opensource.morningcheck.domain.CheckPipeline;
import cc.huoyan.opensource.morningcheck.domain.CheckVoiceText;
import cc.huoyan.opensource.morningcheck.domain.FaceDetectionResult;
import cc.huoyan.opensource.morningcheck.domain.FacePresencePolicy;
import cc.huoyan.opensource.morningcheck.hardware.LightConfig;
import cc.huoyan.opensource.morningcheck.hardware.LightController;
import cc.huoyan.opensource.morningcheck.hardware.TemperatureSource;

/**
 * 现场晨检仅负责连续采集流水线；完成后通过记录 ID 打开独立结果页面。
 */
public final class CheckActivity extends CameraMorningActivity {
    static final String FACE_FLOW_TAG = "McFaceFlow";
    private static final String IDENTITY_VOICE_KEY = "stage:IDENTITY";
    private static final String STATE_IDENTITY_VOICE_ANNOUNCED = "check.identity_voice_announced";
    private static final String STATE_CONNECTION_LOST = "check.connection_lost";
    private TemperatureSource thermometer;
    private LightController.Scope lighting;
    private boolean lightingResumed;
    private String lightState = "";
    private LightConfig requestedLightConfig;
    private Boolean requestedLightOn;
    private MorningVoice speech;
    private boolean identityVoiceAnnounced;
    private boolean connectionLost;
    private volatile boolean paused, saving, resumed;
    private boolean frameBusy, waitingDeparture, resultOpened;
    private long stageStartedNanos;
    private long lastPerson;
    private long staffCount;
    private int staffLoadRequest;
    private int frameRequest;
    private String activeFrameRequest;
    private long nextFrameAt;
    private final CaptureSession captureSession = new CaptureSession();
    private String sensorState = "";
    private double liveTemperature = Double.NaN;
    private long temperatureReceivedAt, identityReceivedAt, temperatureReceivedNanos, candidateFrameNanos;
    private long lastFaceLossNanos;
    // 本地定位不占员工档案的存储线程。一次只接收一帧，忙时由相机丢弃中间帧。
    private final ExecutorService facePreviewWorker = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "晨检-预览定位"));
    private volatile boolean facePreviewBusy;
    private int facePreviewGeneration;
    private static final long BOX_LOSS_GRACE_NANOS = 350_000_000L;
    private final Runnable overlayExpiry = this::expireOverlay;
    private long overlayDeadlineNanos;
    private volatile long identifyingFrameNanos;
    private long emptyFaceFrameNanos, emptyFaceDeadlineMs;
    private final Runnable emptyFaceExpiry = this::clearLostFaceIfDue;
    private Runnable pendingOverlay;
    private CameraSource.Frame facePreviewFrame;
    private JSONArray facePreviewBoxes;
    private static final long SAMPLE_MAX_AGE_MS = 5_000;
    private TextView checkHint, checkPromptLabel, checkPerson, checkPersonDetail, checkProgress, checkTemperature, pauseButton;
    private Boolean checkPromptWarning;
    private CheckPipeline pipeline;
    private AlertDialog exitDialog;
    private boolean exitRequested, exitApproved, pausedBeforeExit;
    private volatile boolean dialogCapturePaused;
    private boolean rebuildingPreview, previewPausedForDialog;
    private CheckPipeline.Rules checkRules;
    private final FacePresencePolicy facePresence = new FacePresencePolicy();
    private CheckPipeline.Stage facePresenceStage;
    private final Runnable facePresenceExpiry = this::updateVoice;
    private boolean temperatureRequested;
    private final Runnable temperaturePresenceExpiry = () -> {
        traceFace("测温在场时限到达", null);
        expireTemperaturePresence();
        syncTemperatureWithFace();
        updateCheck();
    };
    private String inferenceIssue = "", identityIssue = "";
    private boolean storageError, identityReadError;
    /**
     * 每轮晨检至多弹出一次授权引导，避免相机帧反复弹窗。
     */
    private boolean permissionGuideShown;
    private String shownPromptError = "";
    private JSONObject activeStaff;
    private CameraSource.Frame identityPhoto, facePhoto, backPhoto, palmPhoto;
    private final HandEvidenceCapture handCapture = new HandEvidenceCapture();
    private HandEvidenceCapture.Evidence backEvidence, palmEvidence;

    @Override
    protected String pageKey() {
        return "check";
    }

    @Override
    protected int activityLayout() {
        if (pipeline == null && connectionLost) return R.layout.activity_check_disconnected;
        return pipeline == null ? R.layout.activity_check_design_ready : R.layout.activity_check_design_active;
    }

    @Override
    protected void setup(Bundle state) {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                // 现场页面只允许通过右下角的密码出口离开。
            }
        });
        connectionLost = state != null && state.getBoolean(STATE_CONNECTION_LOST);
        lastPerson = getIntent().getLongExtra("last_person", 0);
        waitingDeparture = lastPerson > 0;
        identityVoiceAnnounced = state != null && state.getBoolean(STATE_IDENTITY_VOICE_ANNOUNCED);
        thermometer = new TemperatureSource(new TemperatureSource.Listener() {
            @Override
            public void onTemperature(double value) {
                acceptTemperature(value);
            }

            @Override
            public void onState(String message) {
                sensorState = message;
                updateCheck();
            }

            @Override
            public void onError(String message) {
                notice(message);
                updateCheck();
            }
        });
        speech = new MorningVoice(this, main, () -> rule("voice", true));
        if (identityVoiceAnnounced) speech.restoreAnnounced(IDENTITY_VOICE_KEY);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle state) {
        state.putBoolean(STATE_CONNECTION_LOST, connectionLost);
        state.putBoolean(STATE_IDENTITY_VOICE_ANNOUNCED,
                identityVoiceAnnounced || speech != null && speech.hasAnnounced(IDENTITY_VOICE_KEY));
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onDataLoaded() {
        if (dialogCapturePaused) return;
        if (currentRecord != null) {
            openResult();
            return;
        }
        if (!exitRequested && pipeline == null && hasEmployeeForCheck() && sdkReady())
            startCheck(false);
        else if (pipeline == null) render();
    }

    @Override
    protected void reload(boolean recover, Runnable done) {
        showWorkLoading(getString(R.string.i18n_a_loading_staff));
        int request = ++staffLoadRequest;
        runIo(() -> {
            try {
                long count = store.staffCount();
                main.post(() -> {
                    if (destroyed || !foreground || request != staffLoadRequest) return;
                    workLoading.dismiss();
                    staffCount = count;
                    loaded = true;
                    if (done != null) done.run();
                    else onDataLoaded();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (request == staffLoadRequest) {
                        if (workLoading != null) workLoading.dismiss();
                        notice(getString(R.string.i18n_a_staff_read_failed, failure(error)));
                        clearFacePresence();
                        speech.clearStatus();
                    }
                });
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (currentRecord != null) openResult();
        else if (pipeline != null) render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        stageStartedNanos = System.nanoTime();
        resumed = true;
        if (!dialogCapturePaused) speech.resume();
        lightingResumed = true;
        requestedLightConfig = null;
        requestedLightOn = null;
        lighting = LightController.getInstance().acquire((on, success, message) -> {
            if (!lightingResumed || destroyed) return;
            lightState = message;
            updateCheck();
        });
        updateLighting();
        updateCheck();
        if (previewPausedForDialog && pipeline != null && currentRecord == null && !saving)
            ensureCamera(cameraForStage());
        if (pipeline != null && pipeline.getStage() == CheckPipeline.Stage.IDENTITY && captureIsCurrent())
            startThermometer();
        if (currentRecord != null) openResult();
    }

    @Override
    protected void onPause() {
        resumed = false;
        // onPause 到 onStop 之间也不能继续两段推理；恢复时从当前步骤重新连续采样。
        session++;
        cancelFrame();
        interruptSamples();
        thermometer.stop();
        speech.pause();
        lightingResumed = false;
        closeLighting();
        super.onPause();
    }

    private void closeLighting() {
        if (lighting != null) lighting.close();
        lighting = null;
        requestedLightConfig = null;
        requestedLightOn = null;
    }

    private void updateLighting() {
        if (!lightingResumed || lighting == null) return;
        boolean on = pipeline != null && pipeline.getStage() != CheckPipeline.Stage.RESULT
                && !capturePaused() && !saving && currentRecord == null && sdkReady() && cameraError.isEmpty();
        LightConfig config;
        try {
            config = LightConfig.read(prefs);
        } catch (IllegalArgumentException invalid) {
            lightState = getString(R.string.i18n_a_light_invalid, UiMessages.text(this, invalid.getMessage()));
            if (requestedLightConfig != null) lighting.turnOff(requestedLightConfig);
            requestedLightConfig = null;
            requestedLightOn = null;
            return;
        }
        if (config.equals(requestedLightConfig) && Boolean.valueOf(on).equals(requestedLightOn))
            return;
        // 失败后只在业务状态改变或返回页面时重试，避免每帧重复打开故障串口。
        requestedLightConfig = config;
        requestedLightOn = on;
        lighting.set(config, on);
    }

    @Override
    protected void onSdkStateChanged() {
        if (dialogCapturePaused) return;
        if (pipeline != null && !saving && currentRecord == null && !captureIsCurrent()) {
            connectionLost = !sdk.isConnected();
            discardPartialCheck();
            if (foreground) render();
        }
        if (connectionLost && sdk.isConnected()) {
            connectionLost = false;
            if (foreground && pipeline == null) render();
        }
        if (foreground && !exitRequested && loaded && pipeline == null && hasEmployeeForCheck() && sdkReady())
            startCheck(false);
        else updateCheck();
    }

    @Override
    protected void onStop() {
        dismissExitDialog();
        clearFacePresence();
        closeLighting();
        staffLoadRequest++;
        loaded = false;
        // 返回现场时重新确认人员，不能把离开前的体温、头手证据接到另一个人身上。
        if (!saving && currentRecord == null) discardPartialCheck();
        else cancelFrame();
        thermometer.stop();
        if (speech != null) speech.pause();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        facePreviewWorker.shutdownNow();
        dismissExitDialog();
        clearFacePresence();
        closeLighting();
        thermometer.close();
        if (speech != null) speech.close();
        super.onDestroy();
    }

    @Override
    protected void beforeNavigate(String target, Runnable action) {
        // 普通导航、页头及返回键均不能绕过右下角的密码验证。
    }

    @Override
    public void onBackPressed() {
        // 弹窗自行处理返回取消，晨检页不执行通用返回首页导航。
    }

    private void requestExit() {
        if (!foreground || destroyed || isFinishing() || exitRequested) return;
        if (saving) {
            showWorkLoading(getString(R.string.i18n_a_saving_check_record));
            return;
        }
        exitRequested = true;
        pausedBeforeExit = paused;
        paused = true;
        suspendDialogCapture();
        exitDialog = SecurityPasswordDialog.showVerify(this, () -> {
            exitApproved = true;
            startActivity(new Intent(this, HomeActivity.class)
                    .putExtra(HomeActivity.EXTRA_SKIP_AUTO_CHECK, true)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            finish();
        }, () -> {
            exitDialog = null;
            exitRequested = false;
            paused = pausedBeforeExit;
            restoreDialogCapture();
        });
    }

    private void dismissExitDialog() {
        if (exitDialog != null) exitDialog.dismiss();
    }

    private void openResult() {
        if (!foreground || !resumed || destroyed || dialogCapturePaused || currentRecord == null || resultOpened)
            return;
        resultOpened = true;
        startActivity(new Intent(this, ResultActivity.class).putExtra("record_id", currentRecord.optString("id")));
        finish();
    }

    private void startCheck(boolean userInitiated) {
        if (dialogCapturePaused) return;
        if (!loaded) {
            showWorkLoading(getString(R.string.i18n_a_loading_staff));
            return;
        }
        if (!hasEmployeeForCheck()) {
            notice(getString(R.string.i18n_a_add_staff_and_enroll_their_faces_before_starting_a_check));
            navigate("staff");
            return;
        }
        if (!sdkReady()) {
            notice(getString(R.string.i18n_a_the_morning_check_sdk_is_not_ready_connect_activate_and_initialize_it_in_de));

            navigate("settings");
            return;
        }
        session++;
        permissionGuideShown = false;
        captureSession.begin(sdkGeneration(), sdk.getStatus().optString("device_id"));
        saving = false;
        paused = false;
        sensorState = "";
        currentRecord = null;
        activeStaff = null;
        if (userInitiated) {
            identityVoiceAnnounced = false;
            speech.reset();
        }
        resetVoiceState();
        if (userInitiated) {
            waitingDeparture = false;
            lastPerson = 0;
        }
        identityPhoto = facePhoto = backPhoto = palmPhoto = null;
        latestFrame = null;
        cameraError = "";
        handCapture.reset();
        backEvidence = palmEvidence = null;
        double limit;
        try {
            limit = Double.parseDouble(setting("temperature_limit", "37.3"));
        } catch (NumberFormatException e) {
            limit = 37.3;
        }
        checkRules = new CheckPipeline.Rules(CheckSampleRule.FACE.read(prefs),
                CheckSampleRule.HEAD.read(prefs), CheckSampleRule.HAND.read(prefs),
                rule("head", true), rule("hat", true), rule("mask", true), limit);
        pipeline = new CheckPipeline(checkRules);
        if (!rule("temperature", true)) pipeline.skipTemperature();
        // 身份流程一启动就排入首句；不等相机帧、脸框或上一位离场的识别回包。
        speech.enterStage(IDENTITY_VOICE_KEY,
                CheckVoiceText.stage(CheckPipeline.Stage.IDENTITY, checkRules.requireMask, checkRules.requireHat));
        render();
    }

    private boolean hasEmployeeForCheck() {
        return staffCount > 0;
    }

    @Override
    protected void render() {
        rebuildingPreview = true;
        try {
            super.render();
        } finally {
            rebuildingPreview = false;
        }
        if (foreground && resumed && !dialogCapturePaused && !exitApproved && !isFinishing()) {
            speech.resume();
            updateCheck();
        }
    }

    @Override
    protected void beforeRender() {
        // 重排只替换页面内容，独立密码窗口继续持有暂停状态，由自身监听调整尺寸。
        cancelFrame();
        checkHint = checkPromptLabel = checkPerson = checkPersonDetail = checkProgress = checkTemperature = pauseButton = null;
        checkPromptWarning = null;
        super.beforeRender();
    }

    private boolean captureIsCurrent() {
        return captureSession.accepts(sdkReady(), sdkGeneration(), sdk.getStatus().optString("device_id"));
    }

    // 用采集时刻关联预览定位、识别回执和画框，不记录人员、图片、坐标或体温值。
    private void traceFace(String event, CameraSource.Frame frame) {
        long now = System.nanoTime();
        Log.i(FACE_FLOW_TAG, event + " 会话=" + session + " 请求=" + frameRequest
                + (frame == null ? "" : " 帧=" + frame.receivedAtNanos / 1_000_000L
                + " 帧龄ms=" + (now - frame.receivedAtNanos) / 1_000_000L)
                + (pipeline == null ? "" : " 阶段=" + pipeline.getStage()
                + " 计数=" + pipeline.getProgress() + "/" + pipeline.getRequiredSamples())
                + " 在途=" + frameBusy + " 在场=" + facePresence.isPresent(now)
                + " 测温=" + temperatureRequested + " 有读数=" + (temperatureReceivedAt != 0)
                + " 框剩余ms=" + (overlayDeadlineNanos == 0 ? "无" : (overlayDeadlineNanos - now) / 1_000_000L));
    }

    private void cancelFrame() {
        cancelFrame(false);
    }

    private void cancelFrame(boolean enteringHead) {
        if (pipeline != null) traceFace("取消采集 转头检=" + enteringHead, null);
        frameRequest++;
        identifyingFrameNanos = 0;
        facePreviewGeneration++;
        clearFacePresence();
        // 身份转头检仍用同一镜头。保留单脸框原有时限，切换步骤不等同于收到空框。
        if (enteringHead && emptyFaceDeadlineMs == 0 && overlay != null && overlay.hasSingleFace()) {
            pendingOverlay = null;
        } else clearOverlay("取消采集");
        frameBusy = false;
        String request = activeFrameRequest;
        activeFrameRequest = null;
        if (request != null) sdk.cancel(request);
    }

    private void discardPartialCheck() {
        session++;
        cancelFrame();
        captureSession.clear();
        handCapture.reset();
        backEvidence = palmEvidence = null;
        pipeline = null;
        updateLighting();
        activeStaff = null;
        identityPhoto = facePhoto = backPhoto = palmPhoto = null;
        latestFrame = null;
        resetVoiceState();
        clearTemperatureSample();
        nextFrameAt = 0;
        stopCamera();
        if (thermometer != null) thermometer.stop();
    }

    @Override
    protected void bindHeader(View root) {
        updateHeaderShop();
    }

    @Override
    protected void updateHeaderShop() {
        TextView shop = findViewById(R.id.header_shop);
        if (shop == null) return;
        String name = currentShopName();
        shop.setText(name.isEmpty() ? getString(R.string.i18n_a_no_workplace_set) : name);
    }

    @Override
    protected void bindPage() {
        content.findViewById(R.id.check_exit).setOnClickListener(v -> requestExit());
        if (currentRecord != null) {
            openResult();
            return;
        }
        if (pipeline == null) {
            if (connectionLost) {
                updateVoice();
                return;
            }
            ((TextView) content.findViewById(R.id.check_person)).setText(getString(R.string.i18n_a_not_ready));
            TextView readyHint = content.findViewById(R.id.check_ready_hint);
            if (!loaded) {
                readyHint.setText(R.string.i18n_a_not_ready);
            } else if (!hasEmployeeForCheck()) {
                readyHint.setText(R.string.check_ready_no_staff_hint);
            } else if (!sdkReady()) {
                readyHint.setText(R.string.i18n_a_connect_the_device_to_start_a_check);
            }
            content.findViewById(R.id.check_hint).setVisibility(View.GONE);
            content.findViewById(R.id.check_temperature).setVisibility(View.GONE);
            content.findViewById(R.id.check_prompt_label).setVisibility(View.GONE);
            // 自动检查尚未启动，不能把设计中的“已连接”示例当作真实硬件状态。
            content.findViewById(R.id.check_ready_devices).setVisibility(View.VISIBLE);
            updateVoice();
            return;
        }
        View view = content;
        view.findViewById(R.id.check_progress).setOnLongClickListener(v -> {
            view.findViewById(R.id.check_pause).setVisibility(View.VISIBLE);
            return true;
        });
        FrameLayout preview = previewFrame(R.layout.view_check_camera_preview);
        TextureView texture = preview.findViewById(R.id.camera_texture);
        texture.setOpaque(false);
        overlay.roundPreviewCorners(texture);
        ((FrameLayout) view.findViewById(R.id.check_camera_slot)).addView(preview);
        checkHint = view.findViewById(R.id.check_hint);
        checkPromptLabel = view.findViewById(R.id.check_prompt_label);
        checkPerson = view.findViewById(R.id.check_person);
        checkPersonDetail = view.findViewById(R.id.check_person_detail);
        checkProgress = view.findViewById(R.id.check_progress);
        checkTemperature = view.findViewById(R.id.check_temperature);
        pauseButton = view.findViewById(R.id.check_pause);
        pauseButton.setText(paused ? getString(R.string.i18n_a_resume) : getString(R.string.i18n_a_pause));
        pauseButton.setOnClickListener(v -> {
            stageStartedNanos = System.nanoTime();
            paused = !paused;
            session++;
            cancelFrame();
            interruptSamples();
            if (paused) thermometer.stop();
            else if (pipeline.getStage() == CheckPipeline.Stage.IDENTITY) startThermometer();
            updateCheck();
            pauseButton.setText(paused ? getString(R.string.i18n_a_resume) : getString(R.string.i18n_a_pause));
        });
        updateCheck();
        ensureCamera(cameraForStage());
        if (pipeline.getStage() == CheckPipeline.Stage.IDENTITY) startThermometer();
    }

    private boolean capturePaused() {
        return paused || dialogCapturePaused;
    }

    private void suspendDialogCapture() {
        dialogCapturePaused = true;
        previewPausedForDialog = true;
        // 弹窗前的推理、档案读取和连续采样均失效；只保留已完成的步骤。
        session++;
        cancelFrame();
        interruptSamples();
        thermometer.stop();
        speech.pause();
        if (camera != null) camera.stop();
        latestFrame = null;
        showCameraPreview(false);
        updateCheck();
    }

    private void restoreDialogCapture() {
        if (exitRequested) return;
        dialogCapturePaused = false;
        // 重排和离页关闭窗口时，不能先重开即将释放的旧预览。
        if (!foreground || !resumed || destroyed || isFinishing() || exitApproved || rebuildingPreview)
            return;
        speech.resume();
        onSdkStateChanged();
        if (currentRecord != null) openResult();
        else if (pipeline != null && !saving) {
            if (previewPausedForDialog) ensureCamera(cameraForStage());
            if (!paused && pipeline.getStage() == CheckPipeline.Stage.IDENTITY) startThermometer();
        }
        updateCheck();
    }

    private void showCameraPreview(boolean visible) {
        if (overlay != null && visible != (overlay.getVisibility() == View.VISIBLE))
            traceFace("预览可见=" + visible, null);
        View texture = content == null ? null : content.findViewById(R.id.camera_texture);
        if (texture != null) texture.setAlpha(visible ? 1f : 0f);
        if (overlay != null) overlay.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
    }

    @Override
    protected void ensureCamera(String id) {
        if (dialogCapturePaused || exitApproved || isFinishing()) {
            previewPausedForDialog = true;
            if (camera != null) camera.stop();
            showCameraPreview(false);
            return;
        }
        previewPausedForDialog = false;
        showCameraPreview(true);
        super.ensureCamera(id);
    }

    @Override
    protected String cameraForStage() {
        boolean hand = pipeline != null && (pipeline.getStage() == CheckPipeline.Stage.HAND_BACK || pipeline.getStage() == CheckPipeline.Stage.HAND_PALM);
        return setting(hand ? "hand_camera" : "face_camera", "");
    }

    private boolean sameSession(int value) {
        return !destroyed && foreground && resumed && session == value && pipeline != null
                && captureIsCurrent() && pageKey().equals("check") && !capturePaused();
    }

    @Override
    protected boolean needsCameraFrames() {
        // 两路都还在处理时无需把 USB 回调再复制成整帧 RGB，硬件预览照常刷新。
        return resumed && !saving && !capturePaused() && (identifyingFrameNanos == 0 || !facePreviewBusy);
    }

    @Override
    protected void onCameraFrame(CameraSource.Frame frame) {
        if (!needsCameraFrames() || !freshStageFrame(frame) || !foreground
                || !pageKey().equals("check") || pipeline == null || currentRecord != null || !captureIsCurrent())
            return;
        if (!cameraError.isEmpty()) {
            cameraError = "";
            if (pipeline.getStage() == CheckPipeline.Stage.IDENTITY) startThermometer();
        }
        CheckPipeline.Stage stage = pipeline.getStage();
        if (stage == CheckPipeline.Stage.RESULT) return;
        int expectedSession = session;
        // 在身份/业务队列节流之前更新在场证据；档案读取和 SDK 忙不能延长旧的缺脸事实。
        if (stage == CheckPipeline.Stage.IDENTITY)
            updateFacePreview(frame, expectedSession, stage);
        if (frameBusy || SystemClock.elapsedRealtime() < nextFrameAt) return;
        updatePreviewStatus();
        submitFrame(frame, stage, expectedSession, false);
    }

    private boolean freshStageFrame(CameraSource.Frame frame) {
        long age = System.nanoTime() - frame.receivedAtNanos;
        return frame.receivedAtNanos >= stageStartedNanos && age >= 0 && age < FacePresencePolicy.MAX_AGE_NANOS;
    }

    private boolean currentFrameRequest(int request, int expectedSession, CheckPipeline.Stage stage,
                                        CameraSource.Frame frame) {
        if (request != frameRequest || !sameSession(expectedSession) || stage != pipeline.getStage()) return false;
        if (camera == null || camera.isCurrentFrame(frame)) return true;
        // 纹理单独销毁重建时 Activity 可能没有暂停。只终止仍占用本轮的旧镜头请求。
        traceFace("采集轮次已切换", frame);
        cancelFrame();
        interruptSamples();
        updateCheck();
        return false;
    }

    // 仅在本轮结束后唤醒一次。跨步骤、切镜头、暂停或已有新请求时，等下一张实时画面。
    private void finishFrame(CameraSource.Frame frame) {
        frameBusy = false;
        activeFrameRequest = null;
        int completed = frameRequest, expectedSession = session;
        CheckPipeline.Stage stage = pipeline.getStage();
        requestNewerFrame(frame, next -> {
            if (completed != frameRequest || frameBusy || !sameSession(expectedSession)
                    || pipeline.getStage() != stage || saving || currentRecord != null
                    || !freshStageFrame(next) || SystemClock.elapsedRealtime() < nextFrameAt) return;
            submitFrame(next, stage, expectedSession, false);
        });
    }

    private void submitFrame(CameraSource.Frame frame, CheckPipeline.Stage stage, int expectedSession,
                             boolean headFaceConfirmed) {
        frameBusy = true;
        try {
            if (stage == CheckPipeline.Stage.IDENTITY) identify(frame, expectedSession);
            else if (stage == CheckPipeline.Stage.HEAD && !headFaceConfirmed) detectHeadFace(frame, expectedSession);
            else detect(frame, stage, expectedSession);
        } catch (RuntimeException failure) {
            frameBusy = false;
            identifyingFrameNanos = 0;
            activeFrameRequest = null;
            if (stage == CheckPipeline.Stage.HEAD) clearFacePresence();
            inferenceFailure(HuoyanClient.ERROR_INVALID_REQUEST, failure.getMessage());
        }
    }

    private void identify(CameraSource.Frame frame, int expectedSession) {
        CheckPipeline.Stage stage = CheckPipeline.Stage.IDENTITY;
        int request = ++frameRequest;
        boolean ws = sdk.usesWebSocket();
        traceFace("发起识别", frame);
        identifyingFrameNanos = frame.receivedAtNanos;
        long started = SystemClock.elapsedRealtime();
        activeFrameRequest = sdk.identify(frame.sdkPixels(ws), frame.width, frame.height, frame.sdkFormat(ws), (code, message, data) -> {
            if (!currentFrameRequest(request, expectedSession, stage, frame)) {
                traceFace("忽略旧识别回执 原请求=" + request, frame);
                return;
            }
            identifyingFrameNanos = 0;
            traceFace("识别回执 耗时ms=" + (SystemClock.elapsedRealtime() - started)
                    + " 码=" + code + " 命中=" + (code == 0 && data != null && data.optBoolean("matched")), frame);
            if (code != 0) {
                frameBusy = false;
                activeFrameRequest = null;
                clearLostFaceIfDue();
                inferenceFailure(code, message);
                return;
            }
            long personId = data.optLong("person_id");
            boolean matched = data.optBoolean("matched");
            boolean matchAvailable = data.opt("matched") instanceof Boolean;
            inferenceIssue = "";
            // 匹配到另一位员工仍代表有人脸；此证据只取消入镜提醒，不改变身份准入。
            if (matched) {
                // 更新的定位不可用时，仍以最近一次有效空框与识别帧比较，不能借此恢复测温。
                if (emptyFaceDeadlineMs != 0 && frame.receivedAtNanos >= emptyFaceFrameNanos && freshStageFrame(frame))
                    cancelEmptyFaceExpiry();
                acceptFacePresence(frame, stage, true);
            }
            clearLostFaceIfDue();
            if (!matched) {
                acceptIdentity(request, expectedSession, 0, false, matchAvailable, null, frame);
                return;
            }
            // SDK 人员标识与本地主键独立；反查期间仍占用本帧，流水线和记录只使用本地主键。
            try {
                runIo(() -> {
                    try {
                        JSONObject known = store.staffByPersonId(personId);
                        long staffId = known == null ? 0 : known.optLong("id");
                        main.post(() -> acceptIdentity(request, expectedSession, staffId, true, matchAvailable, known, frame));
                    } catch (Exception error) {
                        main.post(() -> identityReadFailed(request, expectedSession));
                    }
                });
            } catch (RejectedExecutionException rejected) {
                identityReadFailed(request, expectedSession);
            }
        });
    }

    private void identityReadFailed(int request, int expectedSession) {
        if (request != frameRequest || !sameSession(expectedSession)) return;
        traceFace("档案读取失败", null);
        frameBusy = false;
        activeFrameRequest = null;
        interruptSamples();
        nextFrameAt = SystemClock.elapsedRealtime() + 2000;
        identityIssue = getString(R.string.i18n_a_could_not_load_staff_details_try_again_later);
        identityReadError = true;
        updateVoice();
    }

    private void detectHeadFace(CameraSource.Frame frame, int expectedSession) {
        int request = ++frameRequest;
        boolean ws = sdk.usesWebSocket();
        activeFrameRequest = sdk.detectFace(frame.sdkPixels(ws), frame.width, frame.height, frame.sdkFormat(ws),
                FaceDetectionResult.MAX_FACES, (code, message, data) -> {
                    if (!currentFrameRequest(request, expectedSession, CheckPipeline.Stage.HEAD, frame)) return;
                    if (code != 0) {
                        frameBusy = false;
                        clearFacePresence();
                        inferenceFailure(code, message);
                        return;
                    }
                    final FaceDetectionResult faces;
                    try {
                        faces = FaceDetectionResult.parse(data);
                    } catch (IllegalArgumentException invalid) {
                        frameBusy = false;
                        clearFacePresence();
                        inferenceFailure(HuoyanClient.ERROR_INVALID_REQUEST);
                        return;
                    }
                    long now = System.nanoTime();
                    if (!facePresence.observeDetection(frame.receivedAtNanos, faces.count, now)) {
                        finishFrame(frame);
                        rejectExpiredHeadFrame();
                        return;
                    }
                    inferenceIssue = "";
                    acceptFacePreview(frame, faces.boxes, true, expectedSession, CheckPipeline.Stage.HEAD,
                            ++facePreviewGeneration, false);
                    if (!faces.isSingle()) {
                        finishFrame(frame);
                        // 多人或无人只清除本组头检样本，已锁定的员工和体温仍属于本轮。
                        pipeline.onHeadDetections(Collections.emptyList(), false);
                        updateCheck();
                        return;
                    }
                    updateVoice();
                    // 头检只判断单人入镜；口罩会影响身份比对，因此不再重复 identify。
                    // 两段请求始终持有同一 RGB 帧，整轮结束前不接收下一帧业务采样。
                    submitFrame(frame, CheckPipeline.Stage.HEAD, expectedSession, true);
                });
    }

    private void rejectExpiredHeadFrame() {
        clearFacePresence();
        clearOverlay("头检帧过期");
        pipeline.onHeadDetections(Collections.emptyList(), false);
        inferenceIssue = getString(R.string.i18n_a_head_sample_expired_stay_in_view);
        updateCheck();
    }

    private void clearOverlay(String reason) {
        if (overlayDeadlineNanos != 0) traceFace("清框 原因=" + reason, null);
        cancelEmptyFaceExpiry();
        main.removeCallbacks(overlayExpiry);
        pendingOverlay = null;
        overlayDeadlineNanos = 0;
        if (overlay != null) overlay.show(null, 640, 480, false);
    }

    private void acceptIdentity(int request, int expectedSession, long id, boolean matched, boolean matchAvailable,
                                JSONObject known, CameraSource.Frame frame) {
        if (!currentFrameRequest(request, expectedSession, CheckPipeline.Stage.IDENTITY, frame)) return;
        finishFrame(frame);
        // IO 队列可能等待导入或照片保存；过期身份帧不能推进下一步或充当当前人员证据。
        long frameAge = System.nanoTime() - frame.receivedAtNanos;
        if (frameAge < 0 || frameAge >= FacePresencePolicy.MAX_MATCH_FRAME_AGE_NANOS) {
            traceFace("身份样本过期", frame);
            interruptSamples();
            identityIssue = getString(R.string.i18n_a_identity_sample_expired_keep_facing_the_camera);
            identityReadError = true;
            updateVoice();
            return;
        }
        // lastPerson 来自本机记录，必须在 person_id 反查后比较，不能混用两种编号。
        if (waitingDeparture && matched && known != null && id == lastPerson) {
            traceFace("仍等上一人离场", frame);
            updateVoice();
            return;
        }
        if (waitingDeparture) {
            waitingDeparture = false;
            startThermometer();
        }
        long previousCandidate = pipeline.getCandidateId();
        boolean validIdentity = matched && known != null && known.optBoolean("enabled", true);
        identityReadError = false;
        identityIssue = matched && known == null ? getString(R.string.i18n_a_no_staff_profile_found_add_the_staff_details_first)
                : matched && !known.optBoolean("enabled", true) ? getString(R.string.i18n_a_staff_profile_disabled_contact_an_administrator) : "";
        expireTemperaturePresence();
        if (matchAvailable)
            facePresence.match(frame.receivedAtNanos, validIdentity, System.nanoTime());
        else facePresence.matchingUnknown(frame.receivedAtNanos);
        syncTemperatureWithFace();
        pipeline.onIdentity(id, validIdentity);
        traceFace("身份采样 有效=" + validIdentity + " 已确认=" + pipeline.isIdentityConfirmed()
                + " 跳过测温=" + pipeline.isTemperatureSkipped(), frame);
        if (previousCandidate > 0 && previousCandidate != pipeline.getCandidateId()) {
            // 候选员工改变后换一轮串口采集，丢弃已排队的上一人读数。
            startThermometer();
        }
        if (previousCandidate != pipeline.getCandidateId() || candidateFrameNanos == 0)
            candidateFrameNanos = pipeline.getCandidateId() > 0 ? frame.receivedAtNanos : 0;
        // 查档期间可能已经离场又换人。旧帧仍按识别规则计数，但不能解锁下一轮体温。
        identityReceivedAt = validIdentity && frame.receivedAtNanos >= lastFaceLossNanos
                ? SystemClock.elapsedRealtime() : 0;
        if (pipeline.getCandidateId() > 0) activeStaff = known;
        else {
            activeStaff = null;
            identityPhoto = facePhoto = null;
        }
        if (matched && known == null) {
            updateCheck();
            return;
        }
        if (pipeline.getPersonId() > 0) {
            activeStaff = known;
            identityPhoto = frame;
            facePhoto = frame;
        }
        applyTemperatureSample();
        afterSample(CheckPipeline.Stage.IDENTITY, frame);
    }

    private void detect(CameraSource.Frame frame, CheckPipeline.Stage stage, int expectedSession) {
        int request = ++frameRequest;
        HuoyanClient.Callback callback = (code, message, data) -> {
            if (!currentFrameRequest(request, expectedSession, stage, frame)) return;
            finishFrame(frame);
            if (code != 0) {
                if (stage == CheckPipeline.Stage.HEAD) clearFacePresence();
                inferenceFailure(code, message);
                return;
            }
            if (stage == CheckPipeline.Stage.HEAD) {
                long age = System.nanoTime() - frame.receivedAtNanos;
                if (age < 0 || age >= FacePresencePolicy.MAX_MATCH_FRAME_AGE_NANOS) {
                    rejectExpiredHeadFrame();
                    return;
                }
            }
            inferenceIssue = "";
            JSONArray boxes = data.optJSONArray("boxes");
            if (boxes == null) {
                inferenceFailure(HuoyanClient.ERROR_INVALID_REQUEST);
                return;
            }
            List<CheckPipeline.Detection> detections = new ArrayList<>();
            if (boxes != null) for (int i = 0; i < boxes.length(); i++) {
                JSONObject b = boxes.optJSONObject(i);
                if (b != null)
                    detections.add(new CheckPipeline.Detection(b.optInt("class_id", -1), (float) b.optDouble("score", 0)));
            }
            showDetectionOverlay(frame, stage, boxes);
            // HEAD 仅由同帧 detectFace 的单脸结果进入；不把帽子/口罩框当作入镜证据。
            if (stage == CheckPipeline.Stage.HEAD) pipeline.onHeadDetections(detections, true);
            else {
                pipeline.onDetections(detections);
                if (pipeline.getStage() != stage || pipeline.getProgress() > 0) {
                    // 坐标与本次送检 RGB 一起保留，不把前帧戒指框套在末帧正常照片上。
                    handCapture.accept(frame, boxes);
                    if (pipeline.getStage() != stage) {
                        if (stage == CheckPipeline.Stage.HAND_BACK)
                            backEvidence = handCapture.evidence();
                        else palmEvidence = handCapture.evidence();
                        handCapture.reset();
                    }
                } else handCapture.reset();
            }
            afterSample(stage, frame);
        };
        boolean ws = sdk.usesWebSocket();
        activeFrameRequest = stage == CheckPipeline.Stage.HEAD
                ? sdk.checkHead(frame.sdkPixels(ws), frame.width, frame.height, frame.sdkFormat(ws), 30, callback)
                : sdk.checkHand(frame.sdkPixels(ws), frame.width, frame.height, frame.sdkFormat(ws), 30, callback);
    }

    @Override
    protected String cameraRole() {
        return pipeline != null && (pipeline.getStage() == CheckPipeline.Stage.HAND_BACK || pipeline.getStage() == CheckPipeline.Stage.HAND_PALM)
                ? "hand" : "face";
    }

    private void updateFacePreview(CameraSource.Frame frame, int expectedSession, CheckPipeline.Stage expectedStage) {
        if (facePreviewBusy) return;
        facePreviewBusy = true;
        int expectedGeneration = ++facePreviewGeneration;
        try {
            facePreviewWorker.execute(() -> {
                PreviewFaceDetector.Result result = PreviewFaceDetector.detectResult(frame);
                main.post(() -> {
                    // 即使中途暂停或切换步骤，也由实际完成的定位任务释放，避免重新入页排队积帧。
                    facePreviewBusy = false;
                    acceptFacePreview(frame, result.boxes, result.available,
                            expectedSession, expectedStage, expectedGeneration, false);
                });
            });
        } catch (RejectedExecutionException rejected) {
            facePreviewBusy = false;
            traceFace("预览定位未入队", frame);
        }
    }

    private void acceptFacePreview(CameraSource.Frame frame, JSONArray boxes, boolean available, int expectedSession,
                                   CheckPipeline.Stage expectedStage, int expectedGeneration, boolean mirror) {
        if (expectedGeneration != facePreviewGeneration) {
            traceFace("忽略旧预览回执", frame);
            return;
        }
        if (!sameSession(expectedSession) || pipeline.getStage() != expectedStage
                || !freshStageFrame(frame) || camera != null && !camera.isCurrentFrame(frame)) {
            traceFace("预览回执过期或相机已切换", frame);
            return;
        }
        if (expectedStage == CheckPipeline.Stage.IDENTITY) {
            // 同帧识别已命中或已有更新的在场证据时，迟到的空结果不能缩短已有框的时限。
            if (available) {
                boolean present = boxes != null && boxes.length() > 0;
                if (!acceptFacePresence(frame, expectedStage, present) && !present) return;
            } else {
                if (!facePresence.unknown(frame.receivedAtNanos)) return;
                lastFaceLossNanos = Math.max(lastFaceLossNanos, frame.receivedAtNanos);
                syncTemperatureWithFace();
                updateVoice();
                // 定位不可用时没有新的几何结论，原框按原时限结束。
                return;
            }
        } else {
            // 仅头部检查需要配对同一帧的脸框和着装框。
            facePreviewFrame = frame;
            facePreviewBoxes = available ? boxes : null;
        }
        updateOverlay(frame, expectedStage, available ? boxes : null, null, mirror);
    }

    private void showDetectionOverlay(CameraSource.Frame frame, CheckPipeline.Stage stage, JSONArray boxes) {
        JSONArray face = null;
        if (stage == CheckPipeline.Stage.HEAD) {
            long now = System.nanoTime();
            if (!facePresence.isPresent(now) || facePresence.isMultiple(now)) return;
            if (frame == facePreviewFrame && facePreviewBoxes != null && facePreviewBoxes.length() == 1)
                face = facePreviewBoxes;
        }
        updateOverlay(frame, stage, face, boxes, false);
    }

    private void updateOverlay(CameraSource.Frame frame, CheckPipeline.Stage stage, JSONArray faces,
                               JSONArray detections, boolean mirror) {
        if (overlay == null || pipeline == null || pipeline.getStage() != stage
                || !freshStageFrame(frame) || camera != null && !camera.isCurrentFrame(frame)) return;
        int faceCount = faces == null ? 0 : faces.length();
        int count = faceCount + (detections == null ? 0 : detections.length());
        int previous = overlay.retainableBoxCount(frame.width, frame.height, mirror, faces);
        if (faceCount <= 1 && count < previous && System.nanoTime() < overlayDeadlineNanos) {
            if (stage == CheckPipeline.Stage.IDENTITY && count == 0) {
                // 空框另设短时限，识别先后返回都能撤销本次漏检，不改原框的最终到期时间。
                emptyFaceFrameNanos = frame.receivedAtNanos;
                if (emptyFaceDeadlineMs == 0) {
                    long delay = BOX_LOSS_GRACE_NANOS / 1_000_000L;
                    emptyFaceDeadlineMs = SystemClock.elapsedRealtime() + delay;
                    main.postDelayed(emptyFaceExpiry, delay);
                    traceFace("预览空框 进入保留期", frame);
                } else clearLostFaceIfDue();
                return;
            }
            // 头检先返回单脸、再返回着装。中间回执不算漏检，也不能覆盖已等候显示的完整回执。
            boolean waitingForClothing = stage == CheckPipeline.Stage.HEAD && faceCount == 1
                    && detections == null && overlay.hasHeadPair();
            if (waitingForClothing && pendingOverlay != null) return;
            // 只缓存最新的一整组结果，不将上一帧的帽子、口罩或手指框拼到新画面上。
            int expectedSession = session;
            pendingOverlay = count == 0 ? null : () -> {
                if (!sameSession(expectedSession) || pipeline.getStage() != stage || !freshStageFrame(frame)
                        || camera != null && !camera.isCurrentFrame(frame)) {
                    clearOverlay("待绘制帧失效");
                    return;
                }
                drawOverlay(frame, faces, detections, mirror);
            };
            if (!waitingForClothing) shortenOverlayExpiry();
            return;
        }
        if (count > 0) drawOverlay(frame, faces, detections, mirror);
        else if (overlayDeadlineNanos != 0) clearOverlay("空框且不可保留");
    }

    private void drawOverlay(CameraSource.Frame frame, JSONArray faces, JSONArray detections, boolean mirror) {
        boolean wasEmpty = overlayDeadlineNanos == 0;
        cancelEmptyFaceExpiry();
        pendingOverlay = null;
        if (detections == null) {
            overlay.show(faces, frame.width, frame.height, mirror, faces.length() > 1);
        } else if (faces != null) {
            overlay.showHead(detections, faces, frame.width, frame.height);
        } else {
            overlay.show(detections, frame.width, frame.height, false);
        }
        // 只补偿单脸框等待结果的时间，最多从本次绘制时已收到的最新画面起算。
        // 新相机帧本身不会续期旧框，断流、请求挂起时仍会超时，测温和身份仍按各自的原帧判定。
        long displayFrom = frame.receivedAtNanos;
        CameraSource.Frame latest = latestFrame;
        if (faces != null && faces.length() == 1 && camera != null && latest != null
                && latest.width == frame.width && latest.height == frame.height && camera.isCurrentFrame(latest)) {
            displayFrom = camera.lastPreviewNanos(frame);
        }
        scheduleOverlayExpiry(displayFrom + FacePresencePolicy.MAX_AGE_NANOS);
        if (wasEmpty && faces != null) traceFace("提交画框 框数=" + faces.length(), frame);
    }

    private void clearLostFaceIfDue() {
        if (emptyFaceDeadlineMs == 0 || SystemClock.elapsedRealtime() < emptyFaceDeadlineMs) return;
        // 同帧或更新帧正在识别，等回执判定。即使回执不来，原来的显示上限仍生效。
        if (identifyingFrameNanos != 0 && identifyingFrameNanos >= emptyFaceFrameNanos) return;
        clearOverlay("预览持续空框");
    }

    private void cancelEmptyFaceExpiry() {
        if (emptyFaceDeadlineMs == 0) return;
        main.removeCallbacks(emptyFaceExpiry);
        emptyFaceFrameNanos = 0;
        emptyFaceDeadlineMs = 0;
    }

    private void shortenOverlayExpiry() {
        // 连续空帧不能反复延长等待时间，也不能把更早到期的框留得更久。
        long deadline = System.nanoTime() + BOX_LOSS_GRACE_NANOS;
        if (deadline < overlayDeadlineNanos) {
            scheduleOverlayExpiry(deadline);
            traceFace("缩短框时限", null);
        }
    }

    private void scheduleOverlayExpiry(long deadlineNanos) {
        main.removeCallbacks(overlayExpiry);
        overlayDeadlineNanos = deadlineNanos;
        long remainingNanos = deadlineNanos - System.nanoTime();
        main.postDelayed(overlayExpiry, Math.max(1, (remainingNanos + 999_999L) / 1_000_000L));
    }

    private void expireOverlay() {
        if (pendingOverlay != null) pendingOverlay.run();
        else clearOverlay("显示时限到达");
    }

    private boolean acceptFacePresence(CameraSource.Frame frame, CheckPipeline.Stage expectedStage, boolean present) {
        if (pipeline == null || pipeline.getStage() != expectedStage) return false;
        expireTemperaturePresence();
        if (!facePresence.observe(frame.receivedAtNanos, present, System.nanoTime())) return false;
        if (present) cancelEmptyFaceExpiry();
        else lastFaceLossNanos = Math.max(lastFaceLossNanos, frame.receivedAtNanos);
        syncTemperatureWithFace();
        updateVoice();
        return true;
    }

    private void clearFacePresence() {
        main.removeCallbacks(facePresenceExpiry);
        facePresence.reset();
        stopFaceTemperature();
        facePreviewFrame = null;
        facePreviewBoxes = null;
    }

    private void scheduleFacePresenceExpiry(long nowNanos) {
        main.removeCallbacks(facePresenceExpiry);
        if (!facePresence.isAbsent(nowNanos) && !facePresence.isUnmatched(nowNanos)
                && !facePresence.isMultiple(nowNanos)) return;
        // 没有新有效帧时立即撤销提醒，不能对着断流画面无限重复入镜提示。
        long remaining = facePresence.expiresAtNanos() - nowNanos;
        main.postDelayed(facePresenceExpiry, Math.max(1, (remaining + 999_999L) / 1_000_000L));
    }

    private void inferenceFailure(int code) {
        inferenceFailure(code, null);
    }

    private void inferenceFailure(int code, String reason) {
        traceFace("推理异常 码=" + code, null);
        if (pipeline != null && pipeline.getStage() != CheckPipeline.Stage.IDENTITY) clearOverlay("推理异常");
        interruptSamples();
        nextFrameAt = SystemClock.elapsedRealtime() + (code == 40010 ? 1000 : 2000);
        inferenceIssue = code == 40010 ? getString(R.string.i18n_a_check_busy_please_wait) : getString(R.string.i18n_a_check_failed_recovering);
        if (!permissionGuideShown) {
            permissionGuideShown = guideSdkPermissions(code, reason);
        }
        updateVoice();
        if (code != 40010) sdk.refreshStatus(null);
    }

    private void afterSample(CheckPipeline.Stage before, CameraSource.Frame frame) {
        CheckPipeline.Stage now = pipeline.getStage();
        if (before != now) {
            traceFace("步骤切换 " + before + "→" + now, frame);
            // 同一镜头切换步骤也不能复用切换前已经采集、尚在旋转或排队交付的画面。
            stageStartedNanos = System.nanoTime();
            if (before == CheckPipeline.Stage.HEAD) facePhoto = frame;
            if (before == CheckPipeline.Stage.HAND_BACK)
                backPhoto = backEvidence == null || backEvidence.primary == null ? null : backEvidence.primary.frame;
            if (before == CheckPipeline.Stage.HAND_PALM)
                palmPhoto = palmEvidence == null || palmEvidence.primary == null ? null : palmEvidence.primary.frame;
            if (before == CheckPipeline.Stage.IDENTITY) {
                // 两项共同确认后结束身份采集，后续阶段保留本次锁定的体温。
                cancelFrame(now == CheckPipeline.Stage.HEAD);
                thermometer.stop();
            } else clearOverlay("步骤切换");
            // 同一支镜头也可能为头部和手部设置不同的方向、镜像或采集范围。
            if (now == CheckPipeline.Stage.HAND_BACK && camera != null
                    && (!setting("face_camera", "").equals(setting("hand_camera", ""))
                    || !CameraImageOptions.read(prefs, "face").sameSettings(CameraImageOptions.read(prefs, "hand")))) {
                session++;
                latestFrame = null;
                camera.stop();
                ensureCamera(cameraForStage());
            }
        }
        updateCheck();
        if (pipeline.getStage() == CheckPipeline.Stage.RESULT) finishCheck();
    }

    private void startThermometer() {
        if (!foreground || capturePaused() || !pageKey().equals("check") || pipeline == null
                || pipeline.getStage() != CheckPipeline.Stage.IDENTITY) return;
        stopFaceTemperature();
        clearTemperatureSample();
        if (waitingDeparture) {
            thermometer.stop();
            sensorState = getString(R.string.i18n_a_waiting_for_the_previous_person_to_leave);
            updateCheck();
            return;
        }
        if (!rule("temperature", true)) {
            sensorState = getString(R.string.i18n_a_temperature_check_disabled);
            updateCheck();
            return;
        }
        if (!canMeasureFaceTemperature() || thermometer == null) return;
        temperatureRequested = true;
        traceFace("启动测温", null);
        scheduleTemperaturePresenceExpiry();
        int baud;
        try {
            baud = Integer.parseInt(setting("baud", "115200"));
        } catch (NumberFormatException e) {
            baud = 115200;
        }
        thermometer.start(setting("serial_path", "/dev/ttyS4"), baud, setting("temperature_mode", "串口被动上报").equals("串口主动查询"));
    }

    private boolean canMeasureFaceTemperature() {
        return foreground && resumed && !destroyed && !capturePaused() && !waitingDeparture
                && pipeline != null && pipeline.getStage() == CheckPipeline.Stage.IDENTITY
                && !pipeline.isTemperatureSkipped() && captureIsCurrent() && cameraError.isEmpty()
                && facePresence.isPresent(System.nanoTime());
    }

    private void syncTemperatureWithFace() {
        if (!canMeasureFaceTemperature()) {
            stopFaceTemperature();
            return;
        }
        if (!temperatureRequested) startThermometer();
        else scheduleTemperaturePresenceExpiry();
    }

    private void expireTemperaturePresence() {
        long expiry = facePresence.presenceExpiresAtNanos();
        if (!temperatureRequested || expiry == 0 || System.nanoTime() < expiry) return;
        // 主线程可能先处理下一帧，再处理旧在场定时器。跨过断流边界也要重新测温。
        lastFaceLossNanos = Math.max(lastFaceLossNanos, expiry);
        stopFaceTemperature();
    }

    private void scheduleTemperaturePresenceExpiry() {
        main.removeCallbacks(temperaturePresenceExpiry);
        long remaining = facePresence.presenceExpiresAtNanos() - System.nanoTime();
        main.postDelayed(temperaturePresenceExpiry, Math.max(1, (remaining + 999_999L) / 1_000_000L));
    }

    private void stopFaceTemperature() {
        if (temperatureRequested || temperatureReceivedAt != 0) traceFace("停止测温并清读数", null);
        main.removeCallbacks(temperaturePresenceExpiry);
        temperatureRequested = false;
        if (thermometer != null) thermometer.stop();
        liveTemperature = Double.NaN;
        temperatureReceivedAt = temperatureReceivedNanos = 0;
        if (checkTemperature != null && pipeline != null && pipeline.getStage() == CheckPipeline.Stage.IDENTITY)
            checkTemperature.setText(R.string.mc_check_temperature_value_placeholder);
    }

    private void clearTemperatureSample() {
        liveTemperature = Double.NaN;
        temperatureReceivedAt = identityReceivedAt = 0;
        temperatureReceivedNanos = candidateFrameNanos = 0;
    }

    private void acceptTemperature(double value) {
        if (!canMeasureFaceTemperature()) return;
        if (temperatureReceivedAt == 0) traceFace("收到本轮首个测温读数", null);
        liveTemperature = value;
        temperatureReceivedAt = SystemClock.elapsedRealtime();
        temperatureReceivedNanos = System.nanoTime();
        // 识别及档案读取期间仅显示实时读数，必须先核对当前帧人员，再决定能否推进。
        applyTemperatureSample();
        afterSample(CheckPipeline.Stage.IDENTITY, null);
    }

    private void applyTemperatureSample() {
        long now = SystemClock.elapsedRealtime();
        if (!canMeasureFaceTemperature() || frameBusy || pipeline.getStage() != CheckPipeline.Stage.IDENTITY
                || !pipeline.isIdentityConfirmed() || temperatureReceivedAt == 0
                || candidateFrameNanos == 0 || temperatureReceivedNanos < candidateFrameNanos
                || now - temperatureReceivedAt > SAMPLE_MAX_AGE_MS
                || identityReceivedAt == 0 || now - identityReceivedAt > SAMPLE_MAX_AGE_MS) return;
        pipeline.onTemperature(liveTemperature);
    }

    private void updateCheck() {
        updatePreviewStatus();
        updateLighting();
        updateVoice();
        if (checkProgress == null || pipeline == null || !pageKey().equals("check") || currentRecord != null)
            return;
        CheckPipeline.Stage stage = pipeline.getStage();
        String[] names = {getString(R.string.i18n_a_face_recognition), getString(R.string.i18n_a_headwear_check),
                getString(R.string.i18n_a_backs_of_hands), getString(R.string.i18n_a_palms),
                getString(R.string.i18n_a_check_complete)};
        View handGuide = content.findViewById(R.id.check_hand_guide);
        boolean palm = stage == CheckPipeline.Stage.HAND_PALM;
        boolean hand = palm || stage == CheckPipeline.Stage.HAND_BACK;
        if (overlay != null) overlay.setGuideVisible(!hand && stage != CheckPipeline.Stage.RESULT);
        if (handGuide != null)
            handGuide.setVisibility(hand && !capturePaused() && cameraError.isEmpty() ? View.VISIBLE : View.GONE);
        if (hand && handGuide != null) {
            ((android.widget.ImageView) content.findViewById(R.id.check_hand_guide_image))
                    .setImageResource(palm ? R.drawable.mc_hand_palm_guide : R.drawable.mc_hand_back_guide);
            ((TextView) content.findViewById(R.id.check_hand_guide_caption))
                    .setText(palm ? R.string.design_hand_palm_guide : R.string.design_hand_back_guide);
        }
        checkPerson.setText(activeStaff == null ? getString(R.string.i18n_a_waiting_to_identify_staff) : activeStaff.optString("name"));
        checkPerson.setTextColor(ContextCompat.getColor(this, activeStaff == null ? R.color.mc_muted : R.color.mc_blue));
        if (checkPersonDetail != null) {
            String jobNumber = activeStaff == null ? "" : activeStaff.optString("staff_no").trim();
            checkPersonDetail.setText(jobNumber.isEmpty() ? "" : getString(R.string.i18n_a_staff_number, jobNumber));
            checkPersonDetail.setVisibility(jobNumber.isEmpty() ? View.GONE : View.VISIBLE);
        }
        checkProgress.setText(getString(R.string.i18n_a_check_progress, names[stage.ordinal()], (stage.ordinal() + 1), pipeline.getProgress(), pipeline.getRequiredSamples()));
        double temperature = stage == CheckPipeline.Stage.IDENTITY
                ? liveTemperature : pipeline.getTemperature();
        checkTemperature.setVisibility(pipeline.isTemperatureSkipped() ? View.GONE : View.VISIBLE);
        checkTemperature.setText(Double.isFinite(temperature) ? getString(R.string.i18n_a_temperature, temperature)
                : getString(R.string.i18n_a_temperature_c));
    }

    private void updatePreviewStatus() {
        if (content == null) return;
        TextView status = content.findViewById(R.id.check_camera_status);
        TextView stage = content.findViewById(R.id.check_camera_stage);
        if (status == null || stage == null) return;
        boolean paused = pipeline != null && capturePaused();
        boolean ready = pipeline != null && !paused && sdkReady() && captureIsCurrent()
                && cameraError.isEmpty() && latestFrame != null;
        status.setText(pipeline == null ? R.string.i18n_a_not_ready
                : paused ? R.string.i18n_a_check_paused
                : ready ? R.string.i18n_a_device_ready : R.string.i18n_a_waiting_for_device);
        status.setTextColor(ContextCompat.getColor(this, ready ? R.color.mc_green : R.color.mc_muted));
        status.setBackgroundResource(ready ? R.drawable.mc_badge_success : R.drawable.mc_field);
        String[] names = {getString(R.string.i18n_a_face_recognition), getString(R.string.i18n_a_headwear_check),
                getString(R.string.i18n_a_backs_of_hands), getString(R.string.i18n_a_palms),
                getString(R.string.i18n_a_check_complete)};
        stage.setText(pipeline == null ? getString(R.string.i18n_a_prepare_for_check) : names[pipeline.getStage().ordinal()]);
    }

    private void resetVoiceState() {
        inferenceIssue = identityIssue = "";
        storageError = identityReadError = false;
        facePresenceStage = null;
        clearFacePresence();
        if (speech != null) {
            // 暂离、重排或 SDK 恢复只清理采样；同一页面已播过的身份首句不能随重置再播。
            identityVoiceAnnounced |= speech.hasAnnounced(IDENTITY_VOICE_KEY);
            speech.reset();
            if (identityVoiceAnnounced) speech.restoreAnnounced(IDENTITY_VOICE_KEY);
        }
    }

    private void updateVoice() {
        if (destroyed) return;
        if (pipeline == null || currentRecord != null) {
            clearFacePresence();
            if (speech != null) speech.clearStatus();
            return;
        }
        CheckPipeline.Stage stage = pipeline.getStage();
        if (facePresenceStage != stage) {
            clearFacePresence();
            facePresenceStage = stage;
        }
        boolean canCapture = foreground && resumed && !storageError && !capturePaused() && sdkReady()
                && cameraError.isEmpty() && inferenceIssue.isEmpty() && !identityReadError && !waitingDeparture;
        if (!canCapture || stage == CheckPipeline.Stage.RESULT) clearFacePresence();
        // 文字不等待语音冷却，也不依赖语音开关；预览、匹配回包和到期任务共用这一刷新入口。
        renderCheckPrompt();
        if (speech == null) return;
        boolean identityEntry = stage == CheckPipeline.Stage.IDENTITY && foreground && resumed && !capturePaused();
        speech.enterStage("stage:" + stage, canCapture || identityEntry ? UiMessages.text(this, CheckVoiceText.stage(stage,
                checkRules == null || checkRules.requireMask, checkRules == null || checkRules.requireHat)) : "");
        if (!canCapture || stage == CheckPipeline.Stage.RESULT) {
            speech.clearStatus();
            return;
        }
        long nowNanos = System.nanoTime();
        if (stage == CheckPipeline.Stage.HEAD && facePresence.isMultiple(nowNanos)) {
            speech.update("face_multiple:" + stage, getString(R.string.i18n_a_multiple_people_detected), 0, 5000);
            scheduleFacePresenceExpiry(nowNanos);
        } else if ((stage == CheckPipeline.Stage.IDENTITY || stage == CheckPipeline.Stage.HEAD)
                && (facePresence.isAbsent(nowNanos)
                || stage == CheckPipeline.Stage.IDENTITY && facePresence.isUnmatched(nowNanos))) {
            // 无人先等待五秒；明确未匹配无需连续凑满五秒，仍由语音出口等待同阶段上一句结束。
            boolean absent = facePresence.isAbsent(nowNanos);
            speech.update((absent ? "face_absent:" : "face_unmatched:") + stage,
                    absent ? getString(R.string.i18n_a_please_step_into_view) : getString(R.string.i18n_a_no_staff_match), absent ? 5000 : 0, 5000);
            scheduleFacePresenceExpiry(nowNanos);
        } else {
            main.removeCallbacks(facePresenceExpiry);
            speech.clearStatus();
        }
    }

    private void renderCheckPrompt() {
        if (checkHint == null || pipeline == null) return;
        String error = !cameraError.isEmpty() ? cameraError
                : identityReadError ? identityIssue : inferenceIssue;
        if (!error.isEmpty() && !error.equals(shownPromptError)) notice(error.replace('\n', '，'));
        shownPromptError = error;
        boolean showGuidance = !storageError && !saving && sdkReady() && error.isEmpty();
        checkHint.setVisibility(showGuidance ? View.VISIBLE : View.GONE);
        if (checkPromptLabel != null)
            checkPromptLabel.setVisibility(showGuidance ? View.VISIBLE : View.GONE);
        if (!showGuidance) return;
        CheckGuidance.Prompt prompt;
        if (paused)
            prompt = new CheckGuidance.Prompt(getString(R.string.i18n_a_capture_paused_tap_resume_to_continue), false);
        else if (waitingDeparture)
            prompt = new CheckGuidance.Prompt(getString(R.string.i18n_a_check_complete_leave_the_camera_view_before_checking_again), false);
        else if (!identityIssue.isEmpty()) prompt = new CheckGuidance.Prompt(identityIssue, true);
        else if (pipeline.getStage() == CheckPipeline.Stage.HEAD && facePresence.isMultiple(System.nanoTime()))
            prompt = new CheckGuidance.Prompt(getString(R.string.i18n_a_multiple_people_detected_only_one_person_should_stay_in_view), true);
        else if (facePresence.isAbsent(System.nanoTime()))
            prompt = new CheckGuidance.Prompt(getString(R.string.i18n_a_no_face_detected_please_step_into_camera_view), true);
        else if (pipeline.getStage() == CheckPipeline.Stage.IDENTITY && facePresence.isUnmatched(System.nanoTime()))
            prompt = new CheckGuidance.Prompt(getString(R.string.i18n_a_no_staff_match_make_sure_your_face_is_enrolled), true);
        else prompt = CheckGuidance.from(pipeline, checkRules);
        // 相同采样提示不反复触发布局和无障碍播报，也不逐帧重建背景。
        String localizedPrompt = UiMessages.text(this, prompt.text);
        if (!localizedPrompt.contentEquals(checkHint.getText())) checkHint.setText(localizedPrompt);
        if (checkPromptWarning == null || checkPromptWarning != prompt.warning) {
            checkPromptWarning = prompt.warning;
            checkHint.setBackgroundResource(prompt.warning ? R.drawable.mc_check_prompt_warning : R.drawable.mc_check_prompt_normal);
            int ink = ContextCompat.getColor(checkHint.getContext(), prompt.warning
                    ? R.color.mc_check_prompt_warning_ink : R.color.mc_check_prompt_ink);
            checkHint.setTextColor(ink);
            if (checkPromptLabel != null) {
                checkPromptLabel.setText(prompt.warning ? R.string.mc_check_prompt_warning_label : R.string.mc_check_prompt_label);
                checkPromptLabel.setTextColor(ink);
            }
        }
    }

    private LoadingDialog workLoading;

    private void showWorkLoading(String message) {
        if (workLoading == null) workLoading = new LoadingDialog(this);
        workLoading.show(message);
    }

    private void finishCheck() {
        if (saving || currentRecord != null) return;
        saving = true;
        showWorkLoading(getString(R.string.i18n_a_saving_check_record));
        storageError = false;
        updateVoice();
        updateLighting();
        stopCamera();
        thermometer.stop();
        String id = UUID.randomUUID().toString();
        JSONObject result = RecordPolicy.create(id, activeStaff, pipeline.getTemperature(), pipeline.getFindings(), System.currentTimeMillis(), LocalDate.now(), rule("head", true));
        put(result, "capture_shop_name", currentShopName());
        try {
            long shop = Long.parseLong(setting("shop_id", "")), device = Long.parseLong(setting("device_id", ""));
            String base = setting("cloud_url", "").trim().replaceAll("/+$", "");
            if (shop > 0 && device > 0 && !base.isEmpty()) {
                put(result, "upload_base", base);
                put(result, "upload_shop_id", shop);
                put(result, "upload_device_id", device);
                put(result, "upload_shop_name", setting("shop_name", ""));
            }
        } catch (
                NumberFormatException ignored) {/* 未配置业务云时仍允许保存本机记录，首次上传时明确配置归属。 */}
        CameraSource.Frame identity = identityPhoto, f = facePhoto, b = backPhoto, p = palmPhoto;
        HandEvidenceCapture.Evidence back = backEvidence, palm = palmEvidence;
        CheckPipeline completedPipeline = pipeline;
        double measuredTemperature = completedPipeline.getTemperature();
        runIo(() -> {
            try {
                if (f == null || b == null || p == null || back == null || palm == null)
                    throw new IllegalStateException("采集照片不完整，不能生成完成记录");
                String faceFile = saveFaceFrame(id, "face", f, measuredTemperature);
                String backFile = saveHandFrame(id, "back", back.primary);
                String palmFile = saveHandFrame(id, "palm", palm.primary);
                put(result, "face_img_file", faceFile);
                put(result, "back_hand_img_file", backFile);
                put(result, "front_hand_img_file", palmFile);
                JSONArray captured = new JSONArray();
                // 身份与头部检查可能留下不同帧；保留实际证据，关闭头检时不重复保存同一帧。
                if (identity != null && identity != f)
                    captured.put(obj("file", saveFaceFrame(id, "identity", identity, measuredTemperature),
                            "label", "身份采集", "stage", "identity"));
                captured.put(obj("file", faceFile, "label", result.optBoolean("head_enabled") ? "头部检查" : "身份采集", "stage", "face"));
                captured.put(handPhotoInfo(backFile, "back", back.primary));
                captured.put(handPhotoInfo(palmFile, "palm", palm.primary));
                appendExtraHandPhotos(id, "back", back, captured);
                appendExtraHandPhotos(id, "palm", palm, captured);
                put(result, "captured_photos", captured);
                store.saveRecord(result);
                main.post(() -> {
                    application.notifyRecordsChanged();
                    if (!destroyed && pipeline == completedPipeline) {
                        saving = false;
                        workLoading.dismiss();
                        lastPerson = result.optLong("staff_id");
                        waitingDeparture = true;
                        currentRecord = result;
                        identityPhoto = facePhoto = backPhoto = palmPhoto = null;
                        handCapture.reset();
                        backEvidence = palmEvidence = null;
                        if (foreground) openResult();
                    }

                });
            } catch (Exception e) {
                main.post(() -> {
                    if (destroyed || pipeline != completedPipeline) return;
                    saving = false;
                    workLoading.dismiss();
                    notice(failure(e));
                    paused = true;
                    storageError = true;
                    updateVoice();
                    ImmersiveUi.show(new ProjectDialog.Builder(this).setTitle(getString(R.string.i18n_a_check_record_not_saved)).setMessage(failure(e))
                            .setNegativeButton(getString(R.string.i18n_a_check_again), (d, w) -> startCheck(true)).setPositiveButton(getString(R.string.i18n_a_retry_save), (d, w) -> {
                                if (pipeline == completedPipeline) {
                                    paused = false;
                                    finishCheck();
                                }
                            }).setCancelable(false).create());
                });
            }
        });
    }

    private String saveFaceFrame(String id, String stage, CameraSource.Frame frame, double temperature) throws Exception {
        Bitmap bitmap = frame.toBitmap();
        try {
            CheckPhotoAnnotator.annotateFace(this, bitmap, frame.captureTimeMillis, temperature);
            return store.savePhoto(id, stage, bitmap);
        } finally {
            bitmap.recycle();
        }
    }

    private String saveHandFrame(String id, String stage, HandEvidenceCapture.Photo photo) throws Exception {
        Bitmap bitmap = photo.frame.toBitmap();
        try {
            CheckPhotoAnnotator.annotateHand(this, bitmap, photo.abnormalities);
            return store.savePhoto(id, stage, bitmap);
        } finally {
            bitmap.recycle();
        }
    }

    private JSONObject handPhotoInfo(String file, String stage, HandEvidenceCapture.Photo photo) {
        String label = "back".equals(stage) ? "手背检查" : "手心检查";
        if (!photo.labels().isEmpty()) label += " · " + String.join("、", photo.labels());
        return obj("file", file, "stage", stage, "label", label, "class_ids", new JSONArray(photo.classIds()));
    }

    private void appendExtraHandPhotos(String id, String stage, HandEvidenceCapture.Evidence evidence,
                                       JSONArray captured) throws Exception {
        for (int index = 0; index < evidence.extras.size(); index++) {
            HandEvidenceCapture.Photo photo = evidence.extras.get(index);
            String file = saveHandFrame(id, stage + "-extra-" + (index + 1), photo);
            captured.put(handPhotoInfo(file, stage, photo));
        }
    }

    private void interruptSamples() {
        if (pipeline == null) return;
        traceFace("中断采样", null);
        pipeline.interruptSamples();
        handCapture.reset();
        if (pipeline.getStage() == CheckPipeline.Stage.IDENTITY) {
            clearTemperatureSample();
            activeStaff = null;
            identityPhoto = facePhoto = null;
            if (!paused && resumed) startThermometer();
        }
    }

    @Override
    protected void onCameraError() {
        traceFace("相机中断", null);
        cancelFrame();
        // 相机中断与流水线采样一起清理，恢复后不保留上一组异常照片。
        handCapture.reset();
        if (pipeline != null) {
            pipeline.interruptSamples();
            if (pipeline.getStage() == CheckPipeline.Stage.IDENTITY) {
                clearTemperatureSample();
                activeStaff = null;
                identityPhoto = facePhoto = null;
                thermometer.stop();
            }
        }
        updateCheck();
    }
}

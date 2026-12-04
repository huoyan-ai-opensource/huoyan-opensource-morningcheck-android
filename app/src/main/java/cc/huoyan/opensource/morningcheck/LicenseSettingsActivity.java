package cc.huoyan.opensource.morningcheck;

import android.os.Bundle;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONObject;

import cc.huoyan.opensource.morningcheck.sdk.SdkDetailsFormatter;

/**
 * 设备授权信息与激活入口；激活和模型切换统一由共享弹窗会话处理。
 */
public final class LicenseSettingsActivity extends BaseDeviceSettingsActivity {
    private static final String STATE_SCROLL = "license.detail_scroll";
    private int certificateScroll;
    private LoadingDialog refreshLoading;
    private long refreshRequest;
    private boolean refreshingAuthorization;

    @Override
    protected int settingsSection() {
        return 3;
    }

    @Override
    protected int regularFormLayout() {
        return R.layout.view_license_design;
    }

    @Override
    protected int compactFormLayout() {
        return R.layout.view_license_design;
    }

    @Override
    protected boolean designPanels() {
        return true;
    }

    @Override
    public boolean observesCertificateDetails() {
        return true;
    }

    @Override
    protected void setupSettings(@Nullable Bundle state) {
        refreshLoading = new LoadingDialog(this);
        getSupportFragmentManager().setFragmentResultListener(ActivationFlowFragment.RESULT, this,
                (key, result) -> sdkSession.refreshDetails());
        if (state != null) certificateScroll = state.getInt(STATE_SCROLL, 0);
    }

    @Override
    protected void bindRegular(View form) {
        bindLicense(form);
    }

    @Override
    protected void bindCompact(View form) {
        bindLicense(form);
    }

    private void bindLicense(View form) {
        ((TextView) findViewById(R.id.header_page_title)).setText(getString(R.string.i18n_a_license_details));
        ((TextView) form.findViewById(R.id.license_client_version)).setText(BuildConfig.VERSION_NAME);
        ((TextView) form.findViewById(R.id.license_device_model)).setText(android.os.Build.MODEL);
        ((TextView) form.findViewById(R.id.license_device_serial)).setText(DeviceIdentity.hardwareSerial(this));
        View.OnLongClickListener details = v -> {
            showDetails(getString(R.string.i18n_a_license_details), SdkDetailsFormatter.certificate(sdkSession.certificate()), "");
            return true;
        };
        form.findViewById(R.id.settings_license_fields).setOnLongClickListener(details);
        form.findViewById(R.id.settings_license_title).setOnLongClickListener(details);
        ScrollView fields = form.findViewById(R.id.settings_license_fields);
        fields.post(() -> {
            if (form == formView) fields.scrollTo(0, certificateScroll);
        });
        View activate = form.findViewById(R.id.settings_activate);
        // 授权信息读取不依赖操作入口，布局调整期间缺少按钮也不能让整页崩溃。
        if (activate != null)
            activate.setOnClickListener(view -> {
                if (uiReady()) ActivationFlowFragment.open(this);
            });
        form.findViewById(R.id.settings_switch_model).setOnClickListener(view -> {
            if (uiReady()) ActivationFlowFragment.switchModel(this);
        });
        form.findViewById(R.id.settings_authorization_refresh).setOnClickListener(view -> refreshAuthorization());
    }

    private void refreshAuthorization() {
        if (!uiReady() || refreshingAuthorization || sdkSession.operation().running || !sdk.isConnected())
            return;
        refreshingAuthorization = true;
        long request = ++refreshRequest;
        int expectedView = viewGeneration;
        long connection = sdkSession.generation();
        refreshStatus();
        refreshLoading.show(getString(R.string.sdk_authorization_refreshing));
        sdkSession.read("getStatus", (code, message, data) -> onUi(expectedView, () -> {
            if (request != refreshRequest || connection != sdkSession.generation()) return;
            if (code != 0) {
                finishAuthorizationRefresh(false, message);
                return;
            }
            sdkSession.read("getCertInfo", (certificateCode, certificateMessage, certificate) -> onUi(expectedView, () -> {
                if (request != refreshRequest || connection != sdkSession.generation()) return;
                finishAuthorizationRefresh(certificateCode == 0, certificateMessage);
            }));
        }));
    }

    private void finishAuthorizationRefresh(boolean success, String message) {
        refreshingAuthorization = false;
        refreshLoading.dismiss();
        refreshStatus();
        if (success) {
            toast(getString(R.string.sdk_authorization_refreshed));
        } else notice(message);
    }

    @Override
    public void onConnection(boolean connected, String message) {
        super.onConnection(connected, message);
        if (!connected) {
            refreshRequest++;
            refreshingAuthorization = false;
            if (refreshLoading != null) refreshLoading.dismiss();
        }
    }

    @Override
    protected void refreshStatus() {
        super.refreshStatus();
        if (formView == null || destroyed) return;
        ((TextView) formView.findViewById(R.id.license_sdk_version)).setText(
                sdkSession.certificate().optString("sdk_version", getString(R.string.i18n_a_pending)));
        updateCertificate();
        Object valid = sdkSession.status().opt("certificate_valid");
        int authorizationStatus = Boolean.TRUE.equals(valid) ? R.string.sdk_authorization_active
                : sdkSession.viewState().phase == cc.huoyan.opensource.morningcheck.sdk.MorningSdkState.Phase.CERTIFICATE_EXPIRED
                ? R.string.sdk_authorization_expired
                : sdkSession.viewState().phase == cc.huoyan.opensource.morningcheck.sdk.MorningSdkState.Phase.NOT_ACTIVATED
                ? R.string.sdk_authorization_inactive
                : Boolean.FALSE.equals(valid) ? R.string.sdk_authorization_invalid : R.string.i18n_a_pending;
        ((TextView) formView.findViewById(R.id.settings_license_state)).setText(getString(authorizationStatus));
        View refresh = formView.findViewById(R.id.settings_authorization_refresh);
        refresh.setEnabled(sdk.isConnected() && !sdkSession.operation().running && !refreshingAuthorization);
        refresh.setAlpha(refresh.isEnabled() ? 1f : .5f);
        View switchModel = formView.findViewById(R.id.settings_switch_model);
        switchModel.setEnabled(sdk.isConnected() && !sdkSession.operation().running);
        switchModel.setAlpha(switchModel.isEnabled() ? 1f : .5f);
    }

    @Override
    protected void releaseSettingsView() {
        refreshRequest++;
        refreshingAuthorization = false;
        if (refreshLoading != null) refreshLoading.dismiss();
        saveRowPosition();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle state) {
        saveRowPosition();
        state.putInt(STATE_SCROLL, certificateScroll);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onPause() {
        saveRowPosition();
        // 暂失前台时回执会被展示门禁丢弃，主动结束本次只读刷新，恢复后仍可再次操作。
        refreshRequest++;
        refreshingAuthorization = false;
        if (refreshLoading != null) refreshLoading.dismiss();
        super.onPause();
    }

    @Override
    protected void onStop() {
        refreshRequest++;
        refreshingAuthorization = false;
        if (refreshLoading != null) refreshLoading.dismiss();
        super.onStop();
    }

    private void saveRowPosition() {
        ScrollView fields = formView == null ? null : formView.findViewById(R.id.settings_license_fields);
        if (fields != null) certificateScroll = fields.getScrollY();
    }

    private void updateCertificate() {
        JSONObject certificate = sdkSession.certificate();
        ((TextView) formView.findViewById(R.id.settings_license_activated)).setText(
                UiMessages.text(this, SdkDetailsFormatter.seconds(certificate.opt("activated_at"))));
        ((TextView) formView.findViewById(R.id.settings_license_expires)).setText(
                UiMessages.text(this, SdkDetailsFormatter.seconds(certificate.opt("expires_at"))));
        ((TextView) formView.findViewById(R.id.settings_license_type)).setText(
                certificate.optString("license_type", getString(R.string.i18n_a_pending)));
    }
}

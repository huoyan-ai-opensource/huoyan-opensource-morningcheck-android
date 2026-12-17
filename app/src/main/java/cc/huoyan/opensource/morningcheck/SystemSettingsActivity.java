package cc.huoyan.opensource.morningcheck;

import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import cc.huoyan.opensource.morningcheck.sdk.SdkDetailsFormatter;
import cc.huoyan.opensource.morningcheck.sdk.MorningSdkSettings;
import cc.huoyan.opensource.morningcheck.sdk.SdkInstallationPolicy;

/**
 * 系统设置：独立 Activity 直接绑定对应 XML。
 */
public final class SystemSettingsActivity extends BaseDeviceSettingsActivity {
    private SdkInstallController sdkInstall;
    private SdkInstallController clientInstall;

    @Override
    protected void setupSettings(Bundle state) {
        sdkInstall = new SdkInstallController(this, state, () -> {
            try {
                cc.huoyan.morningcheck.sdk.client.SdkConfig config = MorningSdkSettings.read(prefs);
                if (SdkInstallationPolicy.requiresLocalShell(config, Build.VERSION.SDK_INT) && !sdk.isConnected())
                    sdkSession.reconnect(config);
            } catch (IllegalArgumentException invalid) {
                notice(failure(invalid));
            }
        }, null);
        clientInstall = SdkInstallController.forClient(this, state);
    }

    @Override
    protected void onPostResume() {
        super.onPostResume();
        sdkInstall.onResume(false);
        clientInstall.onResume(false);
    }

    @Override
    protected void onPause() {
        sdkInstall.onPause();
        clientInstall.onPause();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        sdkInstall.saveState(state);
        clientInstall.saveState(state);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onDestroy() {
        sdkInstall.onDestroy();
        clientInstall.onDestroy();
        super.onDestroy();
    }

    @Override
    protected int settingsSection() {
        return 7;
    }

    @Override
    protected boolean designPanels() {
        return true;
    }

    @Override
    protected int regularFormLayout() {
        return R.layout.view_system_design;
    }

    @Override
    protected int compactFormLayout() {
        return R.layout.view_system_design;
    }

    @Override
    protected void bindRegular(View form) {
        content.setPadding(0, 0, 0, 0);
        settingsAction(form, R.id.settings_business_cloud, this::showCloudAddress);
        form.findViewById(R.id.settings_business_cloud).setOnLongClickListener(v -> {
            navigate("settings", 1);
            return true;
        });
        bindCloudAddress(form);
        settingsAction(form, R.id.settings_system_sdk, () -> showDetails(getString(R.string.i18n_b_sdk_status), statusDetails(), "status"));
        TextView shopName = form.findViewById(R.id.settings_shop_name);
        shopName.setText(currentShopName());
        Runnable openPlace = () -> {
            if (navigating) return;
            navigating = true;
            startActivity(new Intent(this, PlaceSettingsActivity.class));
        };
        settingsAction(form, R.id.settings_place_entry, openPlace);
        settingsAction(form, R.id.settings_shop_name, openPlace);
        bindVersion(form);
        bindSecurity(form);
        settingsAction(form, R.id.settings_sdk_permissions, () -> SdkPermissionGuide.open(this));
        settingsAction(form, R.id.settings_get_sdk, () -> sdkInstall.downloadAndInstallForMaintenance());
        settingsAction(form, R.id.settings_get_client, () -> clientInstall.downloadAndInstallForMaintenance());
        settingsToggle(form, R.id.settings_voice, "voice", true);
        android.widget.Switch voice = form.findViewById(R.id.settings_voice);
        voice.setOnCheckedChangeListener((button, checked) -> {
            if (uiReady()) prefs.edit().putBoolean("voice", checked).apply();
        });
        settingsAction(form, R.id.settings_voice_row, voice::toggle);
        settingsAction(form, R.id.settings_capabilities, this::showCapabilities);
    }

    @Override
    protected void bindCompact(View form) {
        bindRegular(form);
    }

    private void bindVersion(View form) {
        ((TextView) form.findViewById(R.id.settings_version)).setText(
                getString(R.string.settings_version_value, BuildConfig.VERSION_NAME));
    }

    private void bindSecurity(View form) {
        settingsAction(form, R.id.settings_security_password, () -> {
            dismissFormDialog();
            formDialog = SecurityPasswordDialog.showChange(this, null);
        });
        android.widget.Switch automatic = form.findViewById(R.id.settings_auto_check);
        automatic.setChecked(SecuritySettings.isAutoCheckEnabled(this));
        automatic.setOnCheckedChangeListener((button, checked) -> {
            if (uiReady()) SecuritySettings.setAutoCheckEnabled(this, checked);
        });
        settingsAction(form, R.id.settings_auto_check_row, automatic::toggle);
    }

    private void showCapabilities() {
        showDetails("App " + BuildConfig.VERSION_NAME + getString(R.string.i18n_b_sdk_capabilities_suffix),
                SdkDetailsFormatter.capabilities(sdk.getCapabilities()), "capabilities");
    }

    @Override
    protected void refreshStatus() {
        super.refreshStatus();
        if (formView != null) {
            String version = sdkSession.certificate().optString("sdk_version", "").trim();
            TextView sdkVersion = formView.findViewById(R.id.settings_system_sdk_version);
            TextView sdkDetails = formView.findViewById(R.id.settings_system_sdk_details);
            // 证书快照变更时同时更新文字与占位，未知版本只保留原详情入口。
            boolean knownVersion = !version.isEmpty() && !getString(R.string.system_settings_unknown_version).equals(version);
            sdkVersion.setText(knownVersion ? version : "");
            sdkVersion.setVisibility(knownVersion ? View.VISIBLE : View.GONE);
            sdkDetails.setVisibility(knownVersion ? View.GONE : View.VISIBLE);
            ((TextView) formView.findViewById(R.id.settings_shop_name)).setText(currentShopName());
        }
    }

    private void bindCloudAddress(View form) {
        String address = setting("cloud_url", "");
        ((TextView) form.findViewById(R.id.settings_business_cloud_value)).setText(
                address.isEmpty() ? getString(R.string.i18n_b_not_configured) : address);
    }

    private void showCloudAddress() {
        dismissFormDialog();
        View form = getLayoutInflater().inflate(R.layout.dialog_business_cloud_design, null);
        android.widget.EditText address = form.findViewById(R.id.settings_cloud_url);
        address.setText(setting("cloud_url", ""));
        androidx.appcompat.app.AlertDialog dialog = new ProjectDialog.Builder(this)
                .setView(form).create();
        formDialog = dialog;
        form.findViewById(R.id.cloud_address_cancel).setOnClickListener(v -> dialog.dismiss());
        form.findViewById(R.id.settings_save_cloud).setOnClickListener(v -> {
            String value = address.getText().toString().trim();
            if (!validHttp(value)) {
                notice(getString(R.string.i18n_b_http_address_required));
                return;
            }
            prefs.edit().putString("cloud_url", value).apply();
            if (formView != null) bindCloudAddress(formView);
            dialog.dismiss();
            toast(getString(R.string.i18n_b_settings_saved));
        });
        ImmersiveUi.show(dialog);
    }
}

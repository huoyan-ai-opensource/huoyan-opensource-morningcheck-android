package cc.huoyan.opensource.morningcheck;

import static cc.huoyan.opensource.morningcheck.data.Jsons.obj;

import android.view.View;
import android.widget.Switch;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import java.lang.ref.WeakReference;

import cc.huoyan.opensource.morningcheck.sdk.MorningSdkSession;

/**
 * 云服务只在独立设置弹窗中读取与操作；写操作由进程会话持有，重建不重复提交。
 */
final class CloudServiceUi {
    private final BaseMorningActivity activity;
    private final MorningSdkSession session;
    private long queriedGeneration = -1;
    private AlertDialog controls, confirmation;
    private final LoadingDialog progress;
    private boolean renderingToggle;
    private boolean reading;
    private long readRequest;

    CloudServiceUi(BaseMorningActivity activity) {
        this.activity = activity;
        session = activity.sdkSession;
        progress = new LoadingDialog(activity);
    }

    void bind() {
        View badge = activity.findViewById(R.id.home_cloud_pending);
        if (badge != null)
            badge.setOnClickListener(badge.getVisibility() == View.VISIBLE ? v -> open() : null);
        View entry = activity.findViewById(R.id.settings_cloud_service);
        if (entry != null) entry.setOnClickListener(v -> open());
        refresh();
    }

    boolean isShowing() {
        return controls != null && controls.isShowing();
    }

    void open() {
        if (!active(activity) || isShowing()) return;
        View body = activity.getLayoutInflater().inflate(R.layout.dialog_cloud_service, null);
        AlertDialog shown = new ProjectDialog.Builder(activity)
                .setTitle(R.string.i18n_a_cloud_service).setView(body)
                .setNegativeButton(R.string.i18n_a_close, null)
                .setPositiveButton(R.string.sdk_cloud_service_refresh, null).create();
        controls = shown;
        body.<Switch>findViewById(R.id.license_cloud_enabled).setOnCheckedChangeListener((button, checked) -> {
            if (renderingToggle) return;
            refresh();
            confirm(checked);
        });
        shown.setOnDismissListener(dialog -> {
            if (controls != shown) return;
            controls = null;
            readRequest++;
            reading = false;
            progress.dismiss();
        });
        ImmersiveUi.show(shown);
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> requestStatus());
        refresh();
        requestStatus();
    }

    private void requestStatus() {
        if (!active(activity) || !isShowing() || reading || session.operation().running) return;
        if (!activity.sdk.isConnected()) {
            activity.notice(activity.getString(R.string.i18n_a_disconnected));
            return;
        }
        reading = true;
        long request = ++readRequest;
        queriedGeneration = session.generation();
        long connection = queriedGeneration;
        progress.show(activity.getString(R.string.sdk_cloud_service_reading));
        refresh();
        session.read("getCloudStatus", (code, message, data) -> activity.main.post(() -> {
            if (!active(activity) || !isShowing() || request != readRequest
                    || connection != session.generation()) return;
            reading = false;
            progress.dismiss();
            refresh();
            if (code == 0 && session.cloudStatus().opt("enabled") instanceof Boolean)
                activity.toast(activity.getString(R.string.sdk_cloud_service_refreshed));
            else if (code == 0)
                activity.notice(activity.getString(R.string.sdk_cloud_service_status_unavailable));
            else if (!activity.guideSdkPermissions(code, message)) activity.notice(message);
        }));
    }

    void refresh() {
        if (!active(activity)) return;
        boolean connected = activity.sdk.isConnected();
        MorningSdkSession.Operation operation = session.operation();
        boolean writing = operation.running && "setCloudStatus".equals(operation.command);
        Object value = session.cloudStatus().opt("enabled");
        boolean known = connected && value instanceof Boolean;
        boolean enabled = known && Boolean.TRUE.equals(value);
        if (reading && queriedGeneration != session.generation()) {
            readRequest++;
            reading = false;
        }
        TextView badge = activity.findViewById(R.id.home_cloud_pending);
        if (badge != null) {
            badge.setText((enabled ? "● " : "○ ") + activity.getString(R.string.i18n_a_cloud_service));
            badge.setTextColor(enabled ? Ui.GREEN : Ui.MUTED);
            badge.setContentDescription(activity.getString(R.string.i18n_a_cloud_description,
                    known ? enabled ? activity.getString(R.string.i18n_a_on) : activity.getString(R.string.i18n_a_off)
                            : activity.getString(R.string.i18n_a_unknown)));
        }
        TextView entryState = activity.findViewById(R.id.settings_cloud_service_value);
        if (entryState != null)
            entryState.setText(known ? enabled ? activity.getString(R.string.i18n_a_on)
                    : activity.getString(R.string.i18n_a_off) : activity.getString(R.string.i18n_a_unknown));
        Switch toggle = controls == null ? null : controls.findViewById(R.id.license_cloud_enabled);
        if (toggle != null) {
            renderingToggle = true;
            toggle.setChecked(enabled);
            renderingToggle = false;
            toggle.setEnabled(known && !operation.running && !reading);
        }
        TextView state = controls == null ? null : controls.findViewById(R.id.license_cloud_state);
        if (state != null)
            state.setText(known ? enabled ? activity.getString(R.string.i18n_a_on) : activity.getString(R.string.i18n_a_off)
                    : connected ? activity.getString(R.string.i18n_a_unknown) : activity.getString(R.string.i18n_a_disconnected));
        if (controls != null) {
            controls.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(connected && !operation.running && !reading);
            if (writing) showProgress(operation.label);
            else if (!reading) progress.dismiss();
        }
    }

    private void confirm(boolean enabled) {
        Object current = session.cloudStatus().opt("enabled");
        if (!(current instanceof Boolean) || enabled == (Boolean) current || session.operation().running)
            return;
        if (confirmation != null) confirmation.dismiss();
        long connection = session.generation();
        String action = enabled ? activity.getString(R.string.i18n_a_enable_cloud_service) : activity.getString(R.string.i18n_a_disable_cloud_service);
        confirmation = DesignConfirmationDialog.create(activity, activity.getString(R.string.i18n_a_question, action),
                enabled ? activity.getString(R.string.i18n_a_enable_the_cloud_service_for_this_sdk) : activity.getString(R.string.i18n_a_disable_the_cloud_service_for_this_sdk), action,
                (dialog, which) -> {
                    if (connection != session.generation()) {
                        activity.notice(activity.getString(R.string.sdk_cloud_service_connection_changed));
                        return;
                    }
                    submit(enabled);
                });
        ImmersiveUi.show(confirmation);
    }

    private void submit(boolean enabled) {
        if (!active(activity)) return;
        long expected = session.generation();
        WeakReference<BaseMorningActivity> host = new WeakReference<>(activity);
        session.execute("setCloudStatus", obj("enabled", enabled), enabled ? activity.getString(R.string.i18n_a_enable_cloud_service) : activity.getString(R.string.i18n_a_disable_cloud_service),
                (code, message, data) -> {
                    BaseMorningActivity page = host.get();
                    if (page == null || !active(page) || page.sdkSession.generation() != expected)
                        return;
                    if (code == 0)
                        page.toast(activity.getString(R.string.i18n_a_cloud_service_setting_submitted));
                    else if (!page.guideSdkPermissions(code, message))
                        page.notice(session.operation().message);
                });
        refresh();
    }

    private void showProgress(String label) {
        progress.show(activity.getString(R.string.i18n_a_operation_progress, UiMessages.text(activity, label)));
    }

    private static boolean active(BaseMorningActivity page) {
        return page.foreground && !page.destroyed && !page.isFinishing() && page.content != null;
    }

    void stop() {
        readRequest++;
        reading = false;
        progress.dismiss();
        if (controls != null) {
            controls.dismiss();
            controls = null;
        }
        if (confirmation != null) {
            confirmation.dismiss();
            confirmation = null;
        }
        queriedGeneration = -1;
    }
}

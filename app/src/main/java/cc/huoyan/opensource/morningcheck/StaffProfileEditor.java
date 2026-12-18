package cc.huoyan.opensource.morningcheck;

import static cc.huoyan.opensource.morningcheck.data.Jsons.obj;
import static cc.huoyan.opensource.morningcheck.data.Jsons.put;

import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import org.json.JSONObject;

import java.time.LocalDate;

import cc.huoyan.opensource.morningcheck.data.Jsons;
import cc.huoyan.opensource.morningcheck.data.StaffPolicy;
import cc.huoyan.opensource.morningcheck.domain.HealthDateSelection;

/**
 * 员工新增与编辑弹窗共用表单；仅写资料字段，保留旋转草稿及并发校验。
 */
final class StaffProfileEditor {
    private final LoadingDialog loading;
    private final BaseMorningActivity host;
    private final Saved saved;
    private final Runnable cancelled;
    private final long staffId;
    private View content;
    private boolean active = true;
    private long pendingSavedId;
    private JSONObject savingProfile;
    private boolean recoveringSave;

    interface Saved {
        void accept(long staffId);
    }

    StaffProfileEditor(BaseMorningActivity host, long staffId, Bundle state, Saved saved, Runnable cancelled) {
        this.host = host;
        this.loading = new LoadingDialog(host);
        this.staffId = staffId;
        this.saved = saved;
        this.cancelled = cancelled;
        restore(state);
    }

    HealthExpiryDialog dateDialog() {
        return dateDialog;
    }

    boolean isSaving() {
        return saving;
    }

    void resume() {
        if (!active || host.destroyed || !host.foreground) return;
        if (pendingSavedId > 0) deliverSaved();
        else updateUi();
    }

    private void deliverSaved() {
        if (!active || host.destroyed || !host.foreground || pendingSavedId <= 0) return;
        long value = pendingSavedId;
        pendingSavedId = 0;
        host.toast(host.getString(R.string.i18n_b_staff_saved));
        saved.accept(value);
    }

    void close() {
        active = false;
        loading.dismiss();
        readVersion++;
        if (dateDialog != null) {
            dateDialog.setOnDismissListener(null);
            dateDialog.dismiss();
            dateDialog = null;
        }
        content = null;
        nameInput = null;
        numberInput = null;
        healthInput = null;
        statusInput = null;
    }

    void requestCancel() {
        if (!active || host.destroyed || !host.foreground) return;
        if (saving || recoveringSave) {
            loading.show(host.getString(R.string.i18n_b_saving_staff));
            return;
        }
        captureDraft();
        boolean changed = expectedProfile == null
                ? !nameDraft.isEmpty() || !numberDraft.isEmpty() || !healthDraft.isEmpty()
                : !nameDraft.equals(expectedProfile.optString("name"))
                || !numberDraft.equals(expectedProfile.optString("staff_no"))
                || !healthDraft.equals(expectedProfile.optString("health_expiry"))
                || enabledDraft != expectedProfile.optBoolean("enabled", true);
        if (!changed) {
            cancelled.run();
            return;
        }
        ImmersiveUi.show(new ProjectDialog.Builder(host)
                .setTitle(host.getString(R.string.i18n_b_discard_title)).setMessage(host.getString(R.string.i18n_b_discard_message))
                .setNegativeButton(host.getString(R.string.i18n_b_continue_editing), null)
                .setPositiveButton(host.getString(R.string.i18n_b_discard), (dialog, which) -> cancelled.run()).create());
    }

    void setInitialProfile(JSONObject current) {
        if (current == null || draftReady) return;
        nameDraft = current.optString("name");
        numberDraft = current.optString("staff_no");
        healthDraft = current.optString("health_expiry");
        enabledDraft = current.optBoolean("enabled", true);
        expectedProfile = obj("name", nameDraft, "staff_no", numberDraft,
                "health_expiry", healthDraft, "enabled", enabledDraft);
        draftReady = true;
    }

    private JSONObject expectedProfile;
    private String nameDraft = "", numberDraft = "", healthDraft = "", feedback = "";
    private boolean enabledDraft = true;
    private boolean draftReady, formLoading, saving, missingEmployee;
    private int readVersion;
    private EditText nameInput, numberInput;
    private TextView healthInput;
    private LandscapeSwitch statusInput;
    private HealthExpiryDialog dateDialog;
    private HealthDateSelection dateSelection;
    private boolean dateOpen;
    private int selectedField;
    private int restoredFocus = -1, restoredSelection;
    private static final int[] FIELD_NAMES = {R.string.i18n_b_staff_name, R.string.i18n_b_staff_number,
            R.string.i18n_b_health_certificate};
    private static final int[] FIELD_GROUPS = {R.id.staff_edit_group_name,
            R.id.staff_edit_group_number, R.id.staff_edit_group_health};

    private void restore(Bundle state) {
        if (state == null) return;
        draftReady = state.getBoolean("draft_ready");
        nameDraft = state.getString("draft_name", "");
        numberDraft = state.getString("draft_number", "");
        healthDraft = state.getString("draft_health", "");
        enabledDraft = state.getBoolean("draft_enabled", true);
        feedback = state.getString("feedback", "");
        selectedField = Math.max(0, Math.min(FIELD_GROUPS.length - 1, state.getInt("selected_field", 0)));
        dateOpen = state.getBoolean("date_open");
        if (dateOpen) dateSelection = new HealthDateSelection(state.getString("date_selected", ""),
                state.getString("date_month", ""), LocalDate.now());
        restoredFocus = state.getInt("focused_field", -1);
        restoredSelection = state.getInt("field_selection", 0);
        if (staffId > 0) pendingSavedId = state.getLong("pending_saved_id", 0);
        try {
            String pending = state.getString("saving_profile", "");
            if (staffId > 0 && !pending.isEmpty()) {
                savingProfile = new JSONObject(pending);
                recoveringSave = true;
            }
            String raw = state.getString("expected_profile", "");
            if (!raw.isEmpty()) expectedProfile = new JSONObject(raw);
        } catch (Exception invalid) {
            draftReady = false;
        }
    }

    void beforeRender() {
        captureDraft();
        captureFocus();
        if (dateDialog != null) {
            // 原地旋转重建 XML 时保留日历草稿，随后按新方向重新打开。
            dateDialog.setOnDismissListener(null);
            dateDialog.dismiss();
            dateDialog = null;
        }
    }

    private void captureFocus() {
        if (nameInput == null) return;
        restoredFocus = -1;
        TextView[] values = fieldValues();
        for (int i = 0; i < values.length; i++)
            if (values[i].hasFocus()) {
                restoredFocus = i;
                // 平板完整表单切成手机分项表单时，保留正在编辑的资料项。
                selectedField = i;
                if (values[i] instanceof EditText)
                    restoredSelection = values[i].getSelectionStart();
            }
    }

    private TextView[] fieldValues() {
        return new TextView[]{nameInput, numberInput, healthInput};
    }

    private void captureDraft() {
        if (nameInput == null) return;
        nameDraft = nameInput.getText().toString();
        numberDraft = numberInput.getText().toString();
        if (staffId > 0) enabledDraft = statusInput.isChecked();
    }

    void saveState(Bundle state) {
        captureDraft();
        captureFocus();
        state.putBoolean("draft_ready", draftReady);
        state.putString("draft_name", nameDraft);
        state.putString("draft_number", numberDraft);
        state.putString("draft_health", healthDraft);
        state.putBoolean("draft_enabled", enabledDraft);
        state.putBoolean("date_open", dateOpen);
        if (dateSelection != null) {
            state.putString("date_selected", dateSelection.selected().toString());
            state.putString("date_month", dateSelection.month().toString());
        }
        state.putString("feedback", feedback);
        state.putInt("selected_field", selectedField);
        state.putInt("focused_field", restoredFocus);
        state.putInt("field_selection", restoredSelection);
        if (expectedProfile != null)
            state.putString("expected_profile", expectedProfile.toString());
        state.putLong("pending_saved_id", pendingSavedId);
        if (savingProfile != null) state.putString("saving_profile", savingProfile.toString());
    }

    void bind(View root) {
        content = root;
        {
            ((TextView) host.findViewById(R.id.header_page_title)).setText(staffId > 0 ? host.getString(R.string.i18n_b_edit_staff) : host.getString(R.string.i18n_b_add_staff));
            TextView dialogTitle = host.findViewById(R.id.staff_edit_dialog_title);
            if (dialogTitle != null)
                dialogTitle.setText(staffId > 0 ? host.getString(R.string.i18n_b_edit_staff) : host.getString(R.string.i18n_b_add_staff));
            host.findViewById(R.id.header_home).setOnClickListener(view -> requestCancel());
            ((TextView) host.findViewById(R.id.header_back_label)).setText(R.string.department_back);
            host.findViewById(R.id.header_home).setContentDescription(host.getString(R.string.i18n_b_back_staff));
        }
        nameInput = content.findViewById(R.id.staff_edit_name);
        numberInput = content.findViewById(R.id.staff_edit_number);
        healthInput = content.findViewById(R.id.staff_edit_health);
        statusInput = content.findViewById(R.id.staff_edit_status);
        View statusRow = content.findViewById(R.id.staff_edit_group_status);
        statusRow.setVisibility(staffId > 0 ? View.VISIBLE : View.GONE);
        statusRow.setOnClickListener(view -> {
            if (active && statusInput.isEnabled()) statusInput.toggle();
        });
        showDraft();
        healthInput.setOnClickListener(view -> openDatePicker());
        content.findViewById(R.id.staff_edit_save).setOnClickListener(view -> saveProfile());
        content.findViewById(R.id.staff_edit_cancel).setOnClickListener(view -> requestCancel());
        content.findViewById(R.id.staff_edit_reload).setOnClickListener(view -> {
            draftReady = false;
            expectedProfile = null;
            feedback = "";
            reload(false, null);
        });
        content.findViewById(R.id.staff_edit_previous_field).setOnClickListener(view -> selectField(selectedField - 1, true));
        content.findViewById(R.id.staff_edit_next_field).setOnClickListener(view -> selectField(selectedField + 1, true));
        showField();
        updateUi();
        if (dateOpen) content.post(this::openDatePicker);
        if (restoredFocus >= 0 && restoredFocus < fieldValues().length) {
            TextView restored = fieldValues()[restoredFocus];
            if (restored.isEnabled() && restored.isShown()) {
                restored.requestFocus();
                if (restored instanceof EditText) ((EditText) restored).setSelection(Math.max(0,
                        Math.min(restoredSelection, restored.getText().length())));
            }
        }
    }

    private void selectField(int index, boolean focus) {
        if (!steppedForm() || index < 0 || index >= FIELD_GROUPS.length || saving || formLoading)
            return;
        captureDraft();
        selectedField = index;
        showField();
        TextView selected = fieldValues()[index];
        if (focus && selected.isEnabled()) {
            selected.requestFocus();
        }
        updateUi();
    }

    private void showField() {
        boolean phone = steppedForm();
        content.findViewById(R.id.staff_edit_field_navigation).setVisibility(phone ? View.VISIBLE : View.GONE);
        for (int i = 0; i < FIELD_GROUPS.length; i++)
            content.findViewById(FIELD_GROUPS[i]).setVisibility(!phone || selectedField == i ? View.VISIBLE : View.GONE);
        ((TextView) content.findViewById(R.id.staff_edit_field_position)).setText((selectedField + 1)
                + "/" + FIELD_GROUPS.length + " · " + host.getString(FIELD_NAMES[selectedField]));
    }

    private boolean steppedForm() {
        if (host instanceof StaffEditActivity && ((StaffEditActivity) host).isDialogEditor())
            return false;
        return host.getResources().getBoolean(R.bool.mc_phone);
    }

    private void invalidField(int index, EditText input, String message) {
        if (steppedForm()) {
            selectedField = index;
            showField();
            updateUi();
        }
        input.requestFocus();
        ToastEx.showFailureToast(host, message);
    }

    private void showDraft() {
        nameInput.setText(nameDraft);
        numberInput.setText(numberDraft);
        showHealthDate();
        statusInput.setChecked(enabledDraft);
    }

    private void showHealthDate() {
        healthInput.setText(healthDraft.isEmpty() ? host.getString(R.string.i18n_b_choose_expiry_optional) : healthDraft);
    }

    private void openDatePicker() {
        if (!active || host.destroyed || !host.foreground || saving || formLoading || missingEmployee || !draftReady || dateDialog != null)
            return;
        if (!dateOpen || dateSelection == null)
            dateSelection = new HealthDateSelection(healthDraft, "", LocalDate.now());
        dateOpen = true;
        dateDialog = new HealthExpiryDialog(host, dateSelection, chosen -> {
            healthDraft = chosen;
            showHealthDate();
        });
        dateDialog.setOnDismissListener(dialog -> {
            dateOpen = false;
            dateDialog = null;
            dateSelection = null;
        });
        ImmersiveUi.show(dateDialog);
    }

    void stop() {
        loading.dismiss();
        readVersion++;
        formLoading = false;
        if (dateDialog != null) {
            dateDialog.dismiss();
            dateDialog = null;
        }
    }

    void reload(boolean recover, Runnable done) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            host.main.post(() -> reload(recover, done));
            return;
        }
        if (!active || host.destroyed || !host.foreground || saving) return;
        if (staffId <= 0) {
            draftReady = true;
            host.loaded = true;
            formLoading = false;
            updateUi();
            if (done != null) done.run();
            return;
        }
        int version = ++readVersion;
        formLoading = true;
        updateUi();
        host.runIo(() -> {
            try {
                JSONObject current = host.store.staff(staffId);
                host.main.post(() -> {
                    if (!active || host.destroyed || !host.foreground || version != readVersion)
                        return;
                    if (recoveringSave) {
                        // 业务存储为单线程队列；恢复读取排在已提交保存之后，确认结果而不再次提交旧草稿。
                        boolean persisted = current != null && profileMatches(current, savingProfile);
                        recoveringSave = false;
                        savingProfile = null;
                        if (persisted) {
                            formLoading = false;
                            pendingSavedId = staffId;
                            deliverSaved();
                            return;
                        }
                        notice(host.getString(R.string.i18n_b_save_incomplete));
                    }
                    missingEmployee = current == null;
                    if (missingEmployee) notice(host.getString(R.string.i18n_b_staff_removed));
                    else if (!draftReady) {
                        setInitialProfile(current);
                        showDraft();
                    } else if (expectedProfile != null && !expectedProfile.has("enabled")) {
                        // 旧版本保存的表单没有启停字段，恢复时以档案当前值为准。
                        enabledDraft = current.optBoolean("enabled", true);
                        put(expectedProfile, "enabled", enabledDraft);
                        statusInput.setChecked(enabledDraft);
                    }
                    formLoading = false;
                    host.loaded = true;
                    updateUi();
                    if (done != null) done.run();
                });
            } catch (Exception error) {
                host.main.post(() -> {
                    if (!active || host.destroyed || !host.foreground || version != readVersion)
                        return;
                    formLoading = false;
                    missingEmployee = true;
                    notice(host.getString(R.string.i18n_b_staff_read_failed) + host.failure(error));
                });
            }
        });
    }

    void notice(String value) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            host.main.post(() -> notice(value));
            return;
        }
        if (!active || host.destroyed || !host.foreground) return;
        feedback = value == null ? host.getString(R.string.i18n_b_save_failed) : value;
        ToastEx.showFailureToast(host, feedback);
        updateUi();
    }

    void updateUi() {
        if (!active || content == null || nameInput == null || host.destroyed) return;
        boolean enabled = draftReady && !formLoading && !saving && !recoveringSave && !missingEmployee;
        if (enabled && dateOpen && dateDialog == null && host.foreground)
            content.post(this::openDatePicker);
        nameInput.setEnabled(enabled);
        boolean designDialog = host instanceof StaffEditActivity && ((StaffEditActivity) host).isDialogEditor();
        numberInput.setEnabled(enabled && (!designDialog || staffId <= 0));
        healthInput.setEnabled(enabled);
        statusInput.setEnabled(enabled);
        content.findViewById(R.id.staff_edit_group_status).setEnabled(enabled);
        content.findViewById(R.id.staff_edit_previous_field).setEnabled(enabled && selectedField > 0);
        content.findViewById(R.id.staff_edit_next_field).setEnabled(enabled && selectedField + 1 < FIELD_GROUPS.length);
        View save = content.findViewById(R.id.staff_edit_save);
        save.setEnabled(enabled);
        save.setAlpha(enabled ? 1f : 0.45f);
        ((TextView) save).setText(designDialog ? host.getString(R.string.i18n_b_confirm) : host.getString(R.string.i18n_b_save_staff));
        content.findViewById(R.id.staff_edit_feedback).setVisibility(View.GONE);
        content.findViewById(R.id.staff_edit_reload).setVisibility(View.GONE);
        if (host.foreground && (formLoading || saving || recoveringSave))
            loading.show(formLoading ? host.getString(R.string.i18n_b_reading_staff) : host.getString(R.string.i18n_b_saving_staff));
        else loading.dismiss();
    }

    private static boolean profileMatches(JSONObject current, JSONObject expected) {
        if (expected == null) return false;
        for (String key : new String[]{"name", "staff_no", "health_expiry"})
            if (!current.optString(key).equals(expected.optString(key))) return false;
        return !expected.has("enabled")
                || current.optBoolean("enabled", true) == expected.optBoolean("enabled", true);
    }

    private void saveProfile() {
        if (!active || host.destroyed || !host.foreground || saving || formLoading || recoveringSave || missingEmployee || !draftReady)
            return;
        captureDraft();
        if (nameDraft.trim().isEmpty()) {
            invalidField(0, nameInput, host.getString(R.string.i18n_b_name_required));
            return;
        }
        final String staffNumber;
        try {
            staffNumber = StaffPolicy.requireStaffNumber(numberDraft);
        } catch (IllegalArgumentException invalid) {
            invalidField(1, numberInput, invalid.getMessage());
            return;
        }
        String expiry = healthDraft.trim();
        if (!expiry.isEmpty()) {
            try {
                expiry = LocalDate.parse(expiry).toString();
            } catch (Exception invalid) {
                notice(host.getString(R.string.i18n_b_health_date_invalid));
                return;
            }
        }
        final JSONObject changes = obj("name", nameDraft.trim(),
                "staff_no", staffNumber, "health_expiry", expiry);
        final JSONObject expected = expectedProfile == null ? null : Jsons.copy(expectedProfile);
        // 只在操作员切换启停时带上该字段，避免旧表单写回并发更新的状态。
        if (staffId > 0 && expected != null && enabledDraft != expected.optBoolean("enabled", true))
            put(changes, "enabled", enabledDraft);
        saving = true;
        savingProfile = Jsons.copy(changes);
        feedback = "";
        updateUi();
        host.runIo(() -> {
            try {
                final long savedId;
                if (staffId <= 0) {
                    JSONObject value = Jsons.copy(changes);
                    put(value, "created_at", System.currentTimeMillis());
                    put(value, "enabled", true);
                    put(value, "face_registered", false);
                    savedId = host.store.createStaffProfile(value);
                } else {
                    if (expected == null)
                        throw new IllegalStateException(host.getString(R.string.i18n_b_reload_before_save));
                    // 合并表单字段，保留人脸样本回执和人员标识。
                    host.store.patchStaffProfile(staffId, expected, changes);
                    savedId = staffId;
                }
                host.main.post(() -> {
                    saving = false;
                    savingProfile = null;
                    host.application.notifyStaffChanged();
                    if (!active || host.destroyed) return;
                    pendingSavedId = savedId;
                    deliverSaved();
                });
            } catch (Exception error) {
                host.main.post(() -> {
                    saving = false;
                    savingProfile = null;
                    if (!active || host.destroyed) return;
                    String message = host.failure(error);
                    feedback = message;
                    if (!host.foreground) return;
                    // 字段定位依据原始错误，不能依赖翻译后的提示文案。
                    String rawMessage = error.getMessage();
                    if (rawMessage != null && rawMessage.contains("工号"))
                        invalidField(1, numberInput, message);
                    else notice(message);
                    updateUi();
                });
            }
        });
    }
}

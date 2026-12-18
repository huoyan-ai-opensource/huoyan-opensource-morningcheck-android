package cc.huoyan.opensource.morningcheck;


import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import cc.huoyan.opensource.morningcheck.data.AppStore;
import cc.huoyan.opensource.morningcheck.domain.FaceResultPolicy;

/**
 * 员工分页列表；查看、编辑和人脸管理由独立页面负责。
 */
public final class StaffActivity extends BaseMorningActivity {
    private final Runnable staffChanged = () -> reload(false, null);
    private final Runnable searchChanged = () -> reload(false, null);
    private String staffQuery = "";
    private int staffPage = 1, enabledFilter, readVersion;
    private androidx.appcompat.app.AlertDialog deleteConfirmation;
    private boolean deletingStaff;
    private LoadingDialog deletingDialog;
    private boolean pageLoading;
    private boolean pageError;
    private String loadedQuery = "";
    private int loadedEnabledFilter;
    private AppStore.DataPage staffData;
    private final StaffRows rowsAdapter = new StaffRows();
    private RecyclerView staffList;
    private List<JSONObject> submittedRows;
    private boolean submittingRows, appendError, restoreScroll;
    private String scrollId = "";
    private int scrollPosition, scrollOffset, rowsVersion;

    @Override
    protected void setup(Bundle state) {
        staff = new ArrayList<>();
        if (state != null) {
            staffQuery = state.getString("staff_query", "");
            staffPage = Math.max(1, state.getInt("staff_page", 1));
            enabledFilter = Math.max(0, Math.min(2, state.getInt("staff_enabled_filter", 0)));
            scrollId = state.getString("staff_scroll_id", "");
            scrollPosition = state.getInt("staff_scroll_position", 0);
            scrollOffset = state.getInt("staff_scroll_offset", 0);
            restoreScroll = true;
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        saveScroll();
        state.putString("staff_query", staffQuery);
        state.putInt("staff_page", staffPage);
        state.putInt("staff_enabled_filter", enabledFilter);
        state.putString("staff_scroll_id", scrollId);
        state.putInt("staff_scroll_position", scrollPosition);
        state.putInt("staff_scroll_offset", scrollOffset);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onStart() {
        super.onStart();
        application.addStaffChangeListener(staffChanged);
    }

    @Override
    protected void onStop() {
        saveScroll();
        application.removeStaffChangeListener(staffChanged);
        readVersion++;
        pageLoading = false;
        main.removeCallbacks(searchChanged);
        if (listLoading != null) listLoading.dismiss();
        if (deletingDialog != null) deletingDialog.dismiss();
        if (deleteConfirmation != null) deleteConfirmation.dismiss();
        super.onStop();
    }

    @Override
    protected String pageKey() {
        return "staff";
    }

    @Override
    protected int activityLayout() {
        return R.layout.activity_staff;
    }

    @Override
    protected void beforeRender() {
        saveScroll();
        if (staffList != null) staffList.setAdapter(null);
        staffList = null;
        submittedRows = null;
        rowsVersion++;
    }

    @Override
    protected void bindPage() {
        View body = content;
        EditText search = body.findViewById(R.id.staff_search);
        search.setText(staffQuery);
        staffList = body.findViewById(R.id.staff_list);
        BusinessListUi.bind(staffList);
        staffList.setAdapter(rowsAdapter);
        ChoiceSpinner enabled = body.findViewById(R.id.staff_enabled_filter);
        enabled.setAdapter(Ui.managementStatusAdapter(this,
                java.util.Arrays.asList(getResources().getStringArray(R.array.list_filter_staff_statuses))));
        enabled.setSelection(enabledFilter, false);
        enabled.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }

            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position == enabledFilter) return;
                enabledFilter = position;
                resetFilters();
            }
        });
        body.findViewById(R.id.staff_add).setOnClickListener(v -> openStaffPage(new Intent(this, StaffEditActivity.class)
                .putExtra(StaffEditActivity.EXTRA_DIALOG, true)));
        body.findViewById(R.id.staff_load_more).setOnClickListener(v -> loadMore());
        staffList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView view, int dx, int dy) {
                LinearLayoutManager manager = (LinearLayoutManager) view.getLayoutManager();
                if (dy > 0 && manager != null && manager.findLastVisibleItemPosition() >= rowsAdapter.getItemCount() - 5)
                    loadMore();
            }
        });
        search.addTextChangedListener(watcher(() -> {
            String q = search.getText().toString().trim();
            if (q.equals(staffQuery)) return;
            staffQuery = q;
            staffPage = 1;
            readVersion++;
            staffData = null;
            staff = new ArrayList<>();
            resetScroll();
            pageLoading = true;
            showStaffPage();
            main.removeCallbacks(searchChanged);
            main.postDelayed(searchChanged, 250);
        }));
        showStaffPage();
    }

    @Override
    protected void reload(boolean recover, Runnable done) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> reload(recover, done));
            return;
        }
        main.removeCallbacks(searchChanged);
        if (!loadedQuery.equals(staffQuery) || loadedEnabledFilter != enabledFilter) {
            staffData = null;
            staff = new ArrayList<>();
        }
        saveScroll();
        readStaffPage(false, staffPage, done);
    }

    private void readStaffPage(boolean append, int requestedPage, Runnable done) {
        int version = ++readVersion;
        String query = staffQuery;
        int enabled = enabledFilter;
        pageError = false;
        appendError = false;
        pageLoading = true;
        showStaffPage();
        runIo(() -> {
            try {
                AppStore.DataPage data = append
                        ? store.staffPage(query, enabled, 0L, requestedPage, 24)
                        : store.staffWindow(query, enabled, 0L, requestedPage, 24);
                main.post(() -> {
                    if (destroyed || version != readVersion) return;
                    staffData = data;
                    loadedQuery = query;
                    loadedEnabledFilter = enabled;
                    // 只有读页成功才推进边界，重试失败页不会漏页；偏移分页重叠的 ID 只保留一份。
                    Map<String, JSONObject> merged = new LinkedHashMap<>();
                    if (append)
                        for (JSONObject item : staff) merged.put(item.optString("id"), item);
                    for (JSONObject item : data.rows) merged.put(item.optString("id"), item);
                    staff = new ArrayList<>(merged.values());
                    staffPage = data.page;
                    pageLoading = false;
                    loaded = true;
                    if (!foreground) return;
                    showStaffPage();
                    if (done != null) done.run();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (destroyed || version != readVersion) return;
                    pageLoading = false;
                    pageError = true;
                    appendError = append;
                    showStaffPage();
                    notice(getString(R.string.i18n_b_staff_read_failed) + failure(error));
                });
            }
        });
    }

    private void resetFilters() {
        staffPage = 1;
        staffData = null;
        staff = new ArrayList<>();
        resetScroll();
        reload(false, null);
    }

    private void loadMore() {
        if (!foreground || pageLoading || submittingRows) return;
        if ((pageError && !appendError) || staffData == null) {
            if (pageError) reload(false, null);
            return;
        }
        if (staffData.page >= staffData.totalPages) return;
        readStaffPage(true, staffData.page + 1, null);
    }

    private LoadingDialog listLoading;

    private void showStaffPage() {
        if (listLoading == null) listLoading = new LoadingDialog(this);
        if (pageLoading && foreground)
            listLoading.showReadOnly(getString(R.string.i18n_b_reading_list));
        else listLoading.dismiss();
        if (content == null) return;
        List<JSONObject> values = staff;
        if (submittedRows != values) {
            submittedRows = values;
            submittingRows = true;
            int version = ++rowsVersion;
            rowsAdapter.submitRows(values, () -> {
                if (destroyed || version != rowsVersion || staffList == null) return;
                submittingRows = false;
                restoreScroll();
            });
        }
        staffList.setEnabled(!values.isEmpty() || !pageLoading);
        TextView more = content.findViewById(R.id.staff_load_more);
        boolean hasMore = staffData != null && staffData.page < staffData.totalPages;
        more.setVisibility(!pageLoading && (pageError || hasMore) ? View.VISIBLE : View.GONE);
        more.setText(pageError ? R.string.i18n_b_retry_read : R.string.i18n_b_load_more);
        TextView empty = content.findViewById(R.id.staff_empty);
        empty.setText(staffData == null || staffData.totalRows == 0
                ? R.string.business_staff_empty : R.string.business_staff_no_match);
        empty.setVisibility(!pageLoading && !pageError && staffData != null && values.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void saveScroll() {
        if (restoreScroll || staffList == null || rowsAdapter.getItemCount() == 0) return;
        LinearLayoutManager manager = (LinearLayoutManager) staffList.getLayoutManager();
        int first = manager == null ? RecyclerView.NO_POSITION : manager.findFirstVisibleItemPosition();
        View row = first == RecyclerView.NO_POSITION ? null : manager.findViewByPosition(first);
        if (row == null || first >= rowsAdapter.getItemCount()) return;
        scrollId = rowsAdapter.item(first).optString("id");
        scrollPosition = first;
        scrollOffset = manager.getDecoratedTop(row) - staffList.getPaddingTop();
        restoreScroll = true;
    }

    private void resetScroll() {
        scrollId = "";
        scrollPosition = scrollOffset = 0;
        restoreScroll = true;
    }

    private void restoreScroll() {
        if (!restoreScroll || pageLoading || staffData == null || staffList == null) return;
        int count = rowsAdapter.getItemCount();
        int position = Math.min(scrollPosition, Math.max(0, count - 1));
        for (int index = 0; index < count; index++) {
            if (scrollId.equals(rowsAdapter.item(index).optString("id"))) {
                position = index;
                break;
            }
        }
        // 返回和资料变更以业务 ID 为锚点；锚点已删除时保留相邻位置，不跳回列表开头。
        ((LinearLayoutManager) staffList.getLayoutManager()).scrollToPositionWithOffset(position, scrollOffset);
        restoreScroll = false;
    }

    private void openStaffPage(Intent intent) {
        if (!foreground || navigating || isFinishing()) return;
        navigating = true;
        startActivity(intent);
    }

    private final class StaffRows extends JsonRowsAdapter<StaffRow> {
        StaffRows() {
            super("id");
        }

        @Override
        public StaffRow onCreateViewHolder(ViewGroup parent, int viewType) {
            return new StaffRow(getLayoutInflater().inflate(R.layout.item_staff_row, parent, false));
        }

        @Override
        public void onBindViewHolder(StaffRow holder, int position) {
            JSONObject item = item(position);
            String name = item.isNull("name") ? "" : item.optString("name").trim();
            holder.name.setText(name.isEmpty() ? getString(R.string.i18n_b_none) : name);
            String number = item.isNull("staff_no") ? "" : item.optString("staff_no").trim();
            holder.detail.setText(getString(R.string.mc_staff_row_detail,
                    number.isEmpty() ? getString(R.string.i18n_b_none) : number,
                    getString(item.optBoolean("enabled", true) ? R.string.i18n_b_enabled : R.string.i18n_b_disabled),
                    getString(item.optBoolean("face_registered") ? R.string.i18n_b_face_enrolled : R.string.i18n_b_face_not_enrolled)));
            long staffId = item.optLong("id");
            holder.enroll.setContentDescription(getString(R.string.i18n_b_enroll_face_prefix) + name);
            holder.edit.setContentDescription(getString(R.string.i18n_b_edit_staff_prefix) + name);
            holder.delete.setContentDescription(getString(R.string.i18n_b_delete_staff_prefix) + name);
            holder.enroll.setOnClickListener(v -> {
                if (!pageLoading)
                    afterSdkPermissionCheck(() -> openStaffPage(new Intent(StaffActivity.this,
                            FaceEnrollmentActivity.class).putExtra(FaceEnrollmentActivity.EXTRA_STAFF_ID, staffId)));
            });
            holder.edit.setOnClickListener(v -> openProfile(staffId));
            holder.delete.setOnClickListener(v -> {
                if (!pageLoading) confirmDeleteStaff(item);
            });
            holder.itemView.setOnClickListener(v -> openProfile(staffId));
        }
    }

    private void openProfile(long staffId) {
        if (pageLoading) return;
        openStaffPage(new Intent(this, StaffEditActivity.class)
                .putExtra(StaffEditActivity.EXTRA_STAFF_ID, staffId)
                .putExtra(StaffEditActivity.EXTRA_DIALOG, true));
    }

    private static final class StaffRow extends RecyclerView.ViewHolder {
        final TextView name, detail;
        final View enroll, edit, delete;

        StaffRow(View row) {
            super(row);
            name = row.findViewById(R.id.staff_row_name);
            detail = row.findViewById(R.id.staff_row_detail);
            enroll = row.findViewById(R.id.staff_row_enroll);
            edit = row.findViewById(R.id.staff_row_edit);
            delete = row.findViewById(R.id.staff_row_delete);
        }
    }

    private void confirmDeleteStaff(JSONObject person) {
        if (deletingStaff || !foreground || deleteConfirmation != null && deleteConfirmation.isShowing())
            return;
        long staffId = person.optLong("id");
        deleteConfirmation = ImmersiveUi.show(DesignConfirmationDialog.create(this, getString(R.string.i18n_b_delete_staff_title),
                getString(R.string.i18n_b_delete_staff_message, person.optString("name")),
                getString(R.string.i18n_b_confirm_delete), (dialog, which) -> {
                    if (deletingStaff) return;
                    if (!sdk.isConnected()) {
                        notice(getString(R.string.i18n_b_delete_connect_sdk));
                        return;
                    }
                    if (!application.faceOperations.beginWrite(staffId)) {
                        notice(getString(R.string.i18n_b_face_operation_busy));
                        return;
                    }
                    long generation = sdkGeneration();
                    deletingStaff = true;
                    deletingDialog = new LoadingDialog(this);
                    deletingDialog.show(getString(R.string.i18n_b_deleting_staff));
                    runIo(() -> {
                        try {
                            JSONObject current = store.staff(staffId);
                            if (current == null || current.optLong("person_id") <= 0)
                                throw new IllegalStateException(getString(R.string.i18n_b_staff_changed));
                            long personId = current.optLong("person_id");
                            main.post(() -> deleteStaffFaces(staffId, personId, generation));
                        } catch (Exception error) {
                            main.post(() -> {
                                finishStaffDelete(staffId);
                                notice(failure(error));
                            });
                        }
                    });
                }));
    }

    private void deleteStaffFaces(long staffId, long personId, long generation) {
        if (sdkGeneration() != generation || !sdk.isConnected()) {
            finishStaffDelete(staffId);
            notice(getString(R.string.i18n_b_connection_changed));
            return;
        }
        try {
            sdk.forget(personId, (code, message, data) -> {
                if (sdkGeneration() != generation || !FaceResultPolicy.isAbsentOrDeleted(code)) {
                    finishStaffDelete(staffId);
                    if (sdkGeneration() != generation)
                        notice(getString(R.string.i18n_b_delete_pending));
                    else if (!guideSdkPermissions(code, message)) notice(message);
                    return;
                }
                runIo(() -> {
                    try {
                        JSONObject current = store.staff(staffId);
                        if (current != null && current.optLong("person_id") != personId)
                            throw new IllegalStateException(getString(R.string.i18n_b_identity_changed));
                        // SDK 人脸确认清除后，仅软删除本地档案，永久保留 person_id 占用。
                        store.removeStaff(staffId);
                        main.post(() -> {
                            finishStaffDelete(staffId);
                            application.notifyStaffChanged();
                            toast(getString(R.string.i18n_b_staff_deleted));
                        });
                    } catch (Exception error) {
                        main.post(() -> {
                            finishStaffDelete(staffId);
                            notice(failure(error));
                        });
                    }
                });
            });
        } catch (RuntimeException error) {
            finishStaffDelete(staffId);
            notice(getString(R.string.i18n_b_delete_unconfirmed_prefix) + failure(error));
        }
    }

    private void finishStaffDelete(long staffId) {
        application.faceOperations.finishWrite(staffId);
        deletingStaff = false;
        if (deletingDialog != null) deletingDialog.dismiss();
    }

    private void staffWriteSucceeded(Runnable feedback) {
        main.post(() -> {
            // 旧页面发起的网络请求可能在新员工页打开后才落盘；通知当前订阅者，不能只刷新旧实例。
            application.notifyStaffChanged();
            if (!destroyed && foreground && feedback != null) feedback.run();
        });
    }

    private void importStaff(TextView button) {
        final String base = setting("cloud_url", ""), token = setting("cloud_token", "");
        if (base.isEmpty() || token.isEmpty()) {
            notice(getString(R.string.i18n_b_cloud_config_needed));
            return;
        }
        button.setEnabled(false);
        button.setText(getString(R.string.i18n_b_importing));
        toast(getString(R.string.i18n_b_importing_roster));
        application.networkIo.execute(() -> {
            try {
                Map<Long, JSONObject> imported = new LinkedHashMap<>();
                int pages = 1;
                for (int number = 1; number <= pages; number++) {
                    JSONObject response = cloud.listStaff(base, token, number, 100);
                    JSONArray rows = cc.huoyan.opensource.morningcheck.data.StaffPolicy.pageRecords(response);
                    pages = cc.huoyan.opensource.morningcheck.data.StaffPolicy.pageCount(response);
                    JSONObject data = response.optJSONObject("data");
                    if (data.has("current") && data.optInt("current") != number)
                        throw new IllegalStateException(getString(R.string.i18n_b_roster_page_mismatch));
                    for (int i = 0; i < rows.length(); i++) {
                        JSONObject remote = rows.optJSONObject(i);
                        long id = remote == null ? 0 : remote.optLong("id");
                        // 网络阶段只校验远端资料；合并时回到存储线程读取当时最新的人脸与启停状态。
                        cc.huoyan.opensource.morningcheck.data.StaffPolicy.fromCloud(null, remote, id, System.currentTimeMillis());
                        imported.put(id, remote);
                    }
                }
                runIo(() -> {
                    try {
                        List<JSONObject> merged = new ArrayList<>();
                        for (Map.Entry<Long, JSONObject> entry : imported.entrySet())
                            merged.add(cc.huoyan.opensource.morningcheck.data.StaffPolicy.fromCloud(
                                    store.staff(entry.getKey()), entry.getValue(), entry.getKey(), System.currentTimeMillis()));
                        store.saveStaffBatch(merged);
                        staffWriteSucceeded(() -> toast(getString(R.string.i18n_b_staff_imported, merged.size())));
                    } catch (Exception error) {
                        main.post(() -> notice(getString(R.string.i18n_b_roster_not_imported_prefix) + failure(error)));
                    } finally {
                        main.post(() -> {
                            button.setEnabled(true);
                            button.setText(getString(R.string.i18n_b_cloud_import));
                        });
                    }
                });
            } catch (Exception error) {
                main.post(() -> {
                    notice(getString(R.string.i18n_b_roster_not_imported_prefix) + failure(error));
                    button.setEnabled(true);
                    button.setText(getString(R.string.i18n_b_cloud_import));
                });
            }
        });
    }

}

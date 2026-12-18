package cc.huoyan.opensource.morningcheck;

import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import cc.huoyan.opensource.morningcheck.data.AppStore;
import cc.huoyan.opensource.morningcheck.domain.RecordDateRange;
import cc.huoyan.opensource.morningcheck.sdk.MorningSdkState;

/**
 * 晨检记录列表保留筛选与分页，单条详情由独立页面负责。
 */
public final class RecordsActivity extends RecordSupportActivity {
    private static final RecordDateRange.Bounds ALL_DATES = RecordDateRange.Bounds.all();

    private final Runnable recordsChanged = () -> reload(false, null);
    private final Runnable searchChanged = () -> reload(false, null);
    private int recordPage = 1, recordFilter, readVersion;
    private String recordQuery = "", loadedQuery = "";
    private boolean pageLoading;
    private boolean pageError;
    private int loadedFilter;
    private AppStore.DataPage recordData;
    private final RecordRows rowsAdapter = new RecordRows();
    private RecyclerView recordList;
    private List<JSONObject> submittedRows;
    private boolean submittingRows, appendError, restoreScroll;
    private String scrollId = "";
    private int scrollPosition, scrollOffset, rowsVersion;

    @Override
    protected void setup(Bundle state) {
        records = new ArrayList<>();
        if (state != null) {
            recordPage = Math.max(1, state.getInt("record_page", 1));
            recordFilter = Math.max(0, Math.min(2, state.getInt("record_filter", 0)));
            recordQuery = state.getString("record_query", "");
            scrollId = state.getString("record_scroll_id", "");
            scrollPosition = state.getInt("record_scroll_position", 0);
            scrollOffset = state.getInt("record_scroll_offset", 0);
            restoreScroll = true;
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        application.addRecordChangeListener(recordsChanged);
    }

    @Override
    protected void onStop() {
        saveScroll();
        application.removeRecordChangeListener(recordsChanged);
        readVersion++;
        pageLoading = false;
        main.removeCallbacks(searchChanged);
        if (listLoading != null) listLoading.dismiss();
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        saveScroll();
        state.putInt("record_page", recordPage);
        state.putInt("record_filter", recordFilter);
        state.putString("record_query", recordQuery);
        state.putString("record_scroll_id", scrollId);
        state.putInt("record_scroll_position", scrollPosition);
        state.putInt("record_scroll_offset", scrollOffset);
        super.onSaveInstanceState(state);
    }

    @Override
    protected String pageKey() {
        return "records";
    }

    @Override
    protected int activityLayout() {
        return R.layout.activity_records;
    }

    @Override
    protected void beforeRender() {
        saveScroll();
        if (recordList != null) recordList.setAdapter(null);
        recordList = null;
        submittedRows = null;
        rowsVersion++;
    }

    @Override
    protected void bindPage() {
        View body = content;
        recordList = body.findViewById(R.id.records_list);
        BusinessListUi.bind(recordList);
        recordList.setAdapter(rowsAdapter);
        EditText search = body.findViewById(R.id.records_search);
        search.setText(recordQuery);
        search.addTextChangedListener(watcher(() -> {
            String query = search.getText().toString().trim();
            if (recordQuery.equals(query)) return;
            recordQuery = query;
            recordPage = 1;
            readVersion++;
            recordData = null;
            records = new ArrayList<>();
            resetScroll();
            pageLoading = true;
            showRecordPage();
            main.removeCallbacks(searchChanged);
            main.postDelayed(searchChanged, 250);
        }));
        Spinner filter = body.findViewById(R.id.records_filter);
        filter.setAdapter(Ui.managementStatusAdapter(this,
                java.util.Arrays.asList(getResources().getStringArray(R.array.list_filter_record_results))));
        filter.setSelection(recordFilter, false);
        filter.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onNothingSelected(AdapterView<?> a) {
            }

            public void onItemSelected(AdapterView<?> a, View v, int pos, long id) {
                if (recordFilter == pos) return;
                recordFilter = pos;
                resetFilters();
            }
        });
        body.findViewById(R.id.records_add).setOnClickListener(v -> startCheck());
        body.findViewById(R.id.records_load_more).setOnClickListener(v -> loadMore());
        recordList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView view, int dx, int dy) {
                LinearLayoutManager manager = (LinearLayoutManager) view.getLayoutManager();
                if (dy > 0 && manager != null && manager.findLastVisibleItemPosition() >= rowsAdapter.getItemCount() - 5)
                    loadMore();
            }
        });
        showRecordPage();
    }

    private void startCheck() {
        if (!foreground || navigating || isFinishing()) return;
        // 沿用主页的权限与激活检查，记录由真实晨检完成后生成。
        afterSdkPermissionCheck(() -> {
            MorningSdkState state = sdkSession.viewState();
            if (state.needsActivation) ActivationFlowFragment.open(this);
            else if (state.ready) navigate("check");
            else notice(getString(R.string.mc_records_check_unavailable));
        });
    }

    @Override
    protected void reload(boolean recover, Runnable done) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> reload(recover, done));
            return;
        }
        main.removeCallbacks(searchChanged);
        readRecordPage(false, recordPage, done);
    }

    private void readRecordPage(boolean append, int requestedPage, Runnable done) {
        int version = ++readVersion, filter = recordFilter;
        String query = recordQuery;
        if (loadedFilter != filter || !loadedQuery.equals(query)) {
            recordData = null;
            records = new ArrayList<>();
            append = false;
        }
        final boolean adding = append;
        if (!adding) saveScroll();
        pageError = false;
        appendError = false;
        pageLoading = true;
        showRecordPage();
        runIo(() -> {
            try {
                AppStore.DataPage data = adding
                        ? store.recordsPage(query, filter, 0L, ALL_DATES, requestedPage, 24)
                        : store.recordsWindow(query, filter, 0L, ALL_DATES, requestedPage, 24);
                main.post(() -> {
                    if (destroyed || version != readVersion) return;
                    recordData = data;
                    loadedFilter = filter;
                    loadedQuery = query;
                    // 追加只读新页并按 ID 合并；页码随成功回执推进，失败重试仍读取同一边界。
                    Map<String, JSONObject> merged = new LinkedHashMap<>();
                    if (adding)
                        for (JSONObject item : records) merged.put(item.optString("id"), item);
                    for (JSONObject item : data.rows) merged.put(item.optString("id"), item);
                    records = new ArrayList<>(merged.values());
                    recordPage = data.page;
                    pageLoading = false;
                    loaded = true;
                    if (!foreground) return;
                    showRecordPage();
                    if (done != null) done.run();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (destroyed || version != readVersion) return;
                    pageLoading = false;
                    pageError = true;
                    appendError = adding;
                    showRecordPage();
                    notice(getString(R.string.i18n_b_records_failed) + failure(error));
                });
            }
        });
    }

    private void resetFilters() {
        recordPage = 1;
        recordData = null;
        records = new ArrayList<>();
        resetScroll();
        reload(false, null);
    }

    private void loadMore() {
        if (!foreground || pageLoading || submittingRows) return;
        if ((pageError && !appendError) || recordData == null) {
            if (pageError) reload(false, null);
            return;
        }
        if (recordData.page >= recordData.totalPages) return;
        readRecordPage(true, recordData.page + 1, null);
    }

    private LoadingDialog listLoading;

    private void showRecordPage() {
        if (listLoading == null) listLoading = new LoadingDialog(this);
        if (pageLoading && foreground)
            listLoading.showReadOnly(getString(R.string.i18n_b_reading_list));
        else listLoading.dismiss();
        if (content == null) return;
        List<JSONObject> values = records;
        if (submittedRows != values) {
            submittedRows = values;
            submittingRows = true;
            int version = ++rowsVersion;
            rowsAdapter.submitRows(values, () -> {
                if (destroyed || version != rowsVersion || recordList == null) return;
                submittingRows = false;
                restoreScroll();
            });
        }
        recordList.setEnabled(!values.isEmpty() || !pageLoading);
        TextView footer = content.findViewById(R.id.records_load_more);
        boolean hasMore = recordData != null && recordData.page < recordData.totalPages;
        footer.setVisibility(!pageLoading && (pageError || hasMore) ? View.VISIBLE : View.GONE);
        footer.setText(pageError ? R.string.i18n_b_retry_read : R.string.i18n_b_load_more);
        TextView empty = content.findViewById(R.id.records_empty);
        empty.setText(recordData == null || recordData.totalRows == 0
                ? R.string.business_records_empty : R.string.business_records_no_match);
        empty.setVisibility(!pageLoading && !pageError && recordData != null && values.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void saveScroll() {
        if (restoreScroll || recordList == null || rowsAdapter.getItemCount() == 0) return;
        LinearLayoutManager manager = (LinearLayoutManager) recordList.getLayoutManager();
        int first = manager == null ? RecyclerView.NO_POSITION : manager.findFirstVisibleItemPosition();
        View row = first == RecyclerView.NO_POSITION ? null : manager.findViewByPosition(first);
        if (row == null || first >= rowsAdapter.getItemCount()) return;
        scrollId = rowsAdapter.item(first).optString("id");
        scrollPosition = first;
        scrollOffset = manager.getDecoratedTop(row) - recordList.getPaddingTop();
        restoreScroll = true;
    }

    private void resetScroll() {
        scrollId = "";
        scrollPosition = scrollOffset = 0;
        restoreScroll = true;
    }

    private void restoreScroll() {
        if (!restoreScroll || pageLoading || recordData == null || recordList == null) return;
        int count = rowsAdapter.getItemCount();
        int position = Math.min(scrollPosition, Math.max(0, count - 1));
        for (int index = 0; index < count; index++) {
            if (scrollId.equals(rowsAdapter.item(index).optString("id"))) {
                position = index;
                break;
            }
        }
        ((LinearLayoutManager) recordList.getLayoutManager()).scrollToPositionWithOffset(position, scrollOffset);
        restoreScroll = false;
    }

    private void openRecord(JSONObject record) {
        if (!foreground || navigating || isFinishing()) return;
        navigating = true;
        // 仅传记录 ID；列表留在返回栈，避免返回后丢失筛选、页码或传递大图。
        startActivity(new Intent(this, RecordDetailActivity.class)
                .putExtra(RecordDetailActivity.EXTRA_RECORD_ID, record.optString("id")));
    }

    private final class RecordRows extends JsonRowsAdapter<RecordRow> {
        private final SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA);

        RecordRows() {
            super("id");
        }

        @Override
        public RecordRow onCreateViewHolder(ViewGroup parent, int viewType) {
            return new RecordRow(getLayoutInflater().inflate(R.layout.item_record_row, parent, false));
        }

        @Override
        public void onBindViewHolder(RecordRow holder, int position) {
            JSONObject record = item(position);
            int status = record.optInt("status", -1);
            int color = status == 1 ? R.color.mc_green : status == 0 ? R.color.mc_orange : R.color.mc_muted;
            String outcome = getString(status == 1 ? R.string.record_row_result_normal
                    : status == 0 ? R.string.record_row_result_abnormal : R.string.record_row_missing);
            SpannableStringBuilder title = new SpannableStringBuilder(value(record, "staff_name")).append("  ");
            int start = title.length();
            title.append(outcome);
            title.setSpan(new ForegroundColorSpan(ContextCompat.getColor(RecordsActivity.this, color)),
                    start, title.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            holder.name.setText(title);
            long time = record.optLong("created_at");
            String checkedAt = time > 0 ? dateFormat.format(new Date(time)) : getString(R.string.record_row_missing);
            holder.info.setText(getString(R.string.mc_records_detail, value(record, "staff_no"), checkedAt));
            holder.details.setContentDescription(getString(R.string.i18n_b_view_record_prefix) + value(record, "staff_name"));
            View.OnClickListener open = v -> {
                if (!pageLoading) openRecord(record);
            };
            holder.details.setOnClickListener(open);
            holder.itemView.setOnClickListener(open);
        }

        private String value(JSONObject record, String key) {
            String text = record.isNull(key) ? "" : record.optString(key).trim();
            return text.isEmpty() ? getString(R.string.record_row_missing) : text;
        }
    }

    private static final class RecordRow extends RecyclerView.ViewHolder {
        final TextView name, info;
        final View details;

        RecordRow(View row) {
            super(row);
            name = row.findViewById(R.id.record_row_name);
            info = row.findViewById(R.id.record_row_info);
            details = row.findViewById(R.id.record_row_view);
        }
    }

}

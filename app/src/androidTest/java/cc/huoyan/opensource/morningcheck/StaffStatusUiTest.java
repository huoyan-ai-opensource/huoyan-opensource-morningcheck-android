package cc.huoyan.opensource.morningcheck;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.text.Layout;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;

import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.net.InetAddress;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import cc.huoyan.opensource.morningcheck.data.AppStore;
import cc.huoyan.opensource.morningcheck.sdk.MorningSdkSettings;
import cc.huoyan.morningcheck.sdk.client.SdkConfig;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/**
 * 员工列表在模拟器或指定 C106 / NB55 的 UUID 数据库中验收，SDK 使用本机 503 端点。
 */
@RunWith(AndroidJUnit4.class)
public final class StaffStatusUiTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final AtomicInteger cloudRequests = new AtomicInteger();
    private final AtomicInteger sdkRequests = new AtomicInteger();
    private final Map<Long, JSONObject> fixtures = new LinkedHashMap<>();
    private MorningApplication app;
    private AppStore originalStore, isolatedStore;
    private SharedPreferences preferences;
    private Map<String, Object> originalPreferences;
    private MockWebServer endpoint;
    private String databaseName;
    private String isolatedWsEndpoint;
    private ActivityScenario<? extends Activity> scenario;

    @Before
    public void isolateStaffFixtures() throws Exception {
        boolean x86 = false;
        for (String abi : Build.SUPPORTED_ABIS) x86 |= abi.startsWith("x86");
        String hardware = Build.HARDWARE.toLowerCase(Locale.ROOT);
        assumeTrue("仅允许模拟器或指定 C106 / NB55 运行隔离夹具",
                "C106".equals(Build.MODEL) || "NB55".equals(Build.MODEL)
                        || x86 && (hardware.contains("ranchu") || hardware.contains("goldfish")));
        app = (MorningApplication) instrumentation.getTargetContext().getApplicationContext();
        assumeTrue("不能中断现有门店绑定", onMain(() -> !app.shopLogin().getState().isRunning()));
        preferences = app.getSharedPreferences("device", Context.MODE_PRIVATE);
        originalPreferences = snapshot(preferences);
        onMain(() -> {
            finishPages();
            app.sdkSession().disconnect();
            return null;
        });
        drainIo();
        originalStore = app.store;
        databaseName = "staff-status-ui-" + UUID.randomUUID() + ".db";
        isolatedStore = new AppStore(new ContextWrapper(app) {
            @Override
            public File getDatabasePath(String name) {
                return app.getDatabasePath(databaseName);
            }

            @Override
            public SQLiteDatabase openOrCreateDatabase(String name, int mode, SQLiteDatabase.CursorFactory factory) {
                return app.openOrCreateDatabase(databaseName, mode, factory);
            }

            @Override
            public SQLiteDatabase openOrCreateDatabase(String name, int mode, SQLiteDatabase.CursorFactory factory, DatabaseErrorHandler handler) {
                return app.openOrCreateDatabase(databaseName, mode, factory, handler);
            }
        });
        onMain(() -> {
            app.store = isolatedStore;
            return null;
        });
        endpoint = new MockWebServer();
        endpoint.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (request.getPath() != null && request.getPath().startsWith("/cloud"))
                    cloudRequests.incrementAndGet();
                else if ("/sdk".equals(request.getPath())) sdkRequests.incrementAndGet();
                return new MockResponse().setResponseCode(503).setBody("员工资料界面回归：本机 SDK 保持未连接");
            }
        });
        // LocalWsTransport 会为 127.0.0.1/localhost 绑定现场壳以维持存活；127.0.0.2
        // 同属本机回环，但不命中该规则，所有请求只到这份 MockWebServer。
        endpoint.start(InetAddress.getByName("127.0.0.2"), 0);
        isolatedWsEndpoint = "ws://127.0.0.2:" + endpoint.getPort() + "/sdk";
        assertTrue(preferences.edit().putString(MorningSdkSettings.TRANSPORT_KEY, "ws")
                .putString(MorningSdkSettings.ENDPOINT_KEY, isolatedWsEndpoint)
                .putString("cloud_url", "http://127.0.0.2:" + endpoint.getPort() + "/cloud").putString("cloud_token", "LOCAL-STAFF-UI-TEST")
                .putBoolean("voice", false).commit());
        onMain(() -> {
            app.sdkSession().reconnect(MorningSdkSettings.read(preferences));
            assertIsolatedConnection();
            return null;
        });
        await(() -> sdkRequests.get() > 0, "WS 连接请求应实际抵达本机测试端点");
        LocalDate today = LocalDate.now();
        fixtures.put(99101L, person(99101, "空配置员工", "", "", true));
        fixtures.put(99102L, person(99102, "缺失配置员工", null, null, true));
        fixtures.put(99103L, person(99103, "有效健康证员工", "S003", today.plusDays(30).toString(), true));
        fixtures.put(99104L, person(99104, "停用过期员工", "S004", today.minusDays(1).toString(), false));
        fixtures.put(99105L, person(99105, "当日健康证员工", "S005", today.toString(), true));
        fixtures.put(99106L, person(99106, "需要换行显示的长姓名测试员工", "STAFF-LONG-NUMBER-20261010-006", today.plusDays(60).toString(), true));
        // 直接向独立库保存原始 JSON，保留 null 字段，覆盖历史资料尚未配置的路径。
        app.io.submit(() -> {
            SQLiteDatabase db = isolatedStore.getWritableDatabase();
            for (JSONObject person : fixtures.values()) {
                ContentValues fields = new ContentValues();
                fields.put("id", person.optString("id"));
                fields.put("data", person.toString());
                fields.put("time", person.optLong("created_at"));
                fields.put("name", person.optString("name"));
                fields.put("staff_no", string(person, "staff_no"));
                fields.put("enabled", person.optBoolean("enabled") ? 1 : 0);
                db.insertOrThrow("staff", null, fields);
            }
        }).get(10, TimeUnit.SECONDS);
    }

    @After
    public void restoreStaffFixtures() throws Exception {
        if (app == null || originalStore == null) return;
        try {
            if (scenario != null) scenario.close();
            onMain(() -> {
                finishPages();
                app.sdkSession().disconnect();
                return null;
            });
            drainIo();
            assertEquals("浏览员工列表与详情不能调用业务云", 0, cloudRequests.get());
        } finally {
            try {
                onMain(() -> {
                    app.store = originalStore;
                    return null;
                });
                if (isolatedStore != null) isolatedStore.close();
                if (databaseName != null)
                    assertTrue("仅删除本用例 UUID 数据库", app.deleteDatabase(databaseName));
                if (originalPreferences != null) restore(preferences, originalPreferences);
            } finally {
                if (endpoint != null) endpoint.shutdown();
            }
        }
    }


    @Test
    public void listShowsStaffDetailsAndResetsRecycledRows() throws Exception {
        launchList();
        onMain(() -> {
            StaffActivity activity = resumed(StaffActivity.class);
            RecyclerView list = activity.findViewById(R.id.staff_list);
            assertEquals(fixtures.size(), RecyclerListTestHelper.count(list));
            assertListCaption(activity);
            RecyclerView.ViewHolder recycled = null;
            // 正反向复用同一行，检查姓名、工号、启停和人脸状态不会串行。
            for (int pass = 0; pass < 2; pass++)
                for (int i = 0; i < RecyclerListTestHelper.count(list); i++) {
                    int position = pass == 0 ? i : RecyclerListTestHelper.count(list) - i - 1;
                    JSONObject person = RecyclerListTestHelper.item(list, position);
                    RecyclerView.ViewHolder holder = RecyclerListTestHelper.bind(list, position, recycled);
                    View row = holder.itemView;
                    if (recycled != null) assertSame("员工列表应复用传入的行", recycled, holder);
                    row.measure(View.MeasureSpec.makeMeasureSpec(list.getWidth(), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    row.layout(0, 0, row.getMeasuredWidth(), row.getMeasuredHeight());
                    assertFields(row, person);
                    assertRowLayout((ViewGroup) row);
                    recycled = holder;
                }
            return null;
        });
        // 滚动员工列表时，搜索、筛选、新增与列表说明保持在原位。
        Map<Integer, Rect> fixed = onMain(() -> fixedControls(resumed(StaffActivity.class)));
        for (int position = 0; position < fixtures.size(); position++) {
            showListPosition(position);
            final int target = position;
            onMain(() -> {
                StaffActivity activity = resumed(StaffActivity.class);
                RecyclerView list = activity.findViewById(R.id.staff_list);
                View row = RecyclerListTestHelper.row(list, target);
                assertFields(row, RecyclerListTestHelper.item(list, target));
                assertRowLayout((ViewGroup) row);
                assertFixedControls(activity, fixed);
                assertIsolatedConnection();
                return null;
            });
            assertVisibleRow(position);
        }
        showListPosition(0);
        captureList();
    }

    @Test
    public void listHeaderAndActionsStayFixedWhileRowsScroll() throws Exception {
        // 仅扩充本用例的 UUID 数据库，不向现场库或业务云添加资料。
        ArrayList<JSONObject> extra = new ArrayList<>();
        for (int index = 0; fixtures.size() < AppStore.DEFAULT_PAGE_SIZE; index++) {
            long id = 99200L + index;
            JSONObject value = person(id, "用于纵向滚动验收的长姓名测试员工第" + index + "号", "LONG-STAFF-NUMBER-" + index,
                    LocalDate.now().plusDays(30).toString(), true);
            fixtures.put(id, value);
            extra.add(value);
        }
        app.io.submit(() -> {
            for (JSONObject value : extra) isolatedStore.saveStaff(value);
        }).get(10, TimeUnit.SECONDS);
        launchList();
        Map<Integer, Rect> fixed = onMain(() -> fixedControls(resumed(StaffActivity.class)));
        showListPosition(fixtures.size() - 1);
        onMain(() -> {
            StaffActivity activity = resumed(StaffActivity.class);
            RecyclerView list = activity.findViewById(R.id.staff_list);
            assertTrue("验收必须实际滚动到较后面的数据行", RecyclerListTestHelper.first(list) > 0);
            assertListCaption(activity);
            assertFixedControls(activity, fixed);
            return null;
        });
        assertVisibleRow(fixtures.size() - 1);
        onMain(() -> {
            assertFixedControls(resumed(StaffActivity.class), fixed);
            return null;
        });
        showListPosition(0);
    }

    private void assertFields(View root, JSONObject person) {
        String number = string(person, "staff_no");
        String status = app.getString(person.optBoolean("enabled", true)
                ? R.string.i18n_b_enabled : R.string.i18n_b_disabled);
        String face = app.getString(person.optBoolean("face_registered")
                ? R.string.i18n_b_face_enrolled : R.string.i18n_b_face_not_enrolled);
        assertEquals(person.optString("name"), text(root, R.id.staff_row_name));
        String details = text(root, R.id.staff_row_detail);
        assertEquals(app.getString(R.string.mc_staff_row_detail,
                number.isEmpty() ? app.getString(R.string.i18n_b_none) : number, status, face), details);
        assertFalse("缺省工号不能显示 JSON null", details.contains("null"));
        assertEquals(app.getString(R.string.mc_staff_enroll_face), text(root, R.id.staff_row_enroll));
        assertEquals(app.getString(R.string.design_edit), text(root, R.id.staff_row_edit));
        assertEquals(app.getString(R.string.face_samples_delete), text(root, R.id.staff_row_delete));
        assertTrue(root.hasOnClickListeners());
    }

    private static void assertListCaption(StaffActivity activity) {
        ViewGroup root = activity.findViewById(android.R.id.content);
        TextView caption = activity.findViewById(R.id.staff_list_caption);
        assertEquals(1, countViews(root, R.id.staff_list_caption));
        assertEquals(activity.getString(R.string.mc_staff_list_caption), caption.getText().toString());
        assertFullyVisible(caption);
        assertTrue(screenBounds(caption).bottom <= screenBounds(activity.findViewById(R.id.staff_list)).top);
        assertFalse("末页不显示页尾提示", activity.findViewById(R.id.staff_load_more).isShown());
    }

    private static int countViews(View root, int id) {
        int count = root.getId() == id ? 1 : 0;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int index = 0; index < group.getChildCount(); index++)
                count += countViews(group.getChildAt(index), id);
        }
        return count;
    }

    private static void assertRowLayout(ViewGroup row) {
        Rect name = descendantBounds(row, row.findViewById(R.id.staff_row_name));
        Rect detail = descendantBounds(row, row.findViewById(R.id.staff_row_detail));
        assertTrue("姓名与详细信息分行显示", name.height() > 0 && detail.height() > 0 && name.bottom <= detail.top);
        assertTrue("详细信息需要有可用宽度", name.width() > 0 && detail.width() > 0);
        assertEquals(name.left, detail.left);
        assertEquals(name.right, detail.right);
        int previousRight = detail.right;
        for (int id : new int[]{R.id.staff_row_enroll, R.id.staff_row_edit, R.id.staff_row_delete}) {
            TextView action = row.findViewById(id);
            assertTrue(action.isEnabled() && action.hasOnClickListeners());
            Rect bounds = descendantBounds(row, action);
            assertTrue("行内操作按顺序排列且不覆盖信息", bounds.left >= previousRight && bounds.right <= row.getWidth());
            assertTrue(bounds.width() > 0 && bounds.height() > 0);
            previousRight = bounds.right;
            Layout layout = action.getLayout();
            assertNotNull(layout);
            for (int line = 0; line < layout.getLineCount(); line++)
                assertEquals(0, layout.getEllipsisCount(line));
            assertTrue(layout.getHeight() <= action.getHeight());
        }
    }

    private static Rect descendantBounds(ViewGroup root, View child) {
        Rect bounds = new Rect();
        child.getDrawingRect(bounds);
        root.offsetDescendantRectToMyCoords(child, bounds);
        return bounds;
    }

    private static Rect screenBounds(View view) {
        int[] origin = new int[2];
        view.getLocationOnScreen(origin);
        return new Rect(origin[0], origin[1], origin[0] + view.getWidth(), origin[1] + view.getHeight());
    }

    private static Map<Integer, Rect> fixedControls(StaffActivity activity) {
        Map<Integer, Rect> result = new LinkedHashMap<>();
        Rect previous = null;
        for (int id : new int[]{R.id.staff_search, R.id.staff_enabled_filter, R.id.staff_add}) {
            View control = activity.findViewById(id);
            assertFullyVisible(control);
            Rect bounds = screenBounds(control);
            if (previous != null) {
                assertTrue("搜索、状态和新增需水平排列并留有间隔", previous.right < bounds.left);
                assertEquals(previous.centerY(), bounds.centerY(), 1);
            }
            previous = bounds;
            result.put(id, bounds);
        }
        result.put(R.id.staff_list_caption, screenBounds(activity.findViewById(R.id.staff_list_caption)));
        return result;
    }

    private static void assertFixedControls(StaffActivity activity, Map<Integer, Rect> expected) {
        for (Map.Entry<Integer, Rect> entry : expected.entrySet())
            assertEquals("滚动数据不能移动列表说明、搜索、状态和新增控件", entry.getValue(), screenBounds(activity.findViewById(entry.getKey())));
    }

    private void assertVisibleRow(int position) {
        onMain(() -> {
            StaffActivity activity = resumed(StaffActivity.class);
            RecyclerView list = activity.findViewById(R.id.staff_list);
            ViewGroup row = (ViewGroup) RecyclerListTestHelper.row(list, position);
            assertRowLayout(row);
            for (int id : rowIds()) assertFullyVisible(row.findViewById(id));
            return null;
        });
    }

    private void assertIsolatedConnection() {
        assertEquals("夹具必须显式使用 WS，不能退回 AIDL", SdkConfig.Channel.WS, app.sdkSession().client().getActiveChannel());
        assertEquals("页面不能改写测试端点", isolatedWsEndpoint, MorningSdkSettings.read(preferences).getWsEndpoint());
        assertTrue("共享会话应使用当前本机测试配置", app.sdkSession().matchesConfiguration(SdkConfig.webSocket(isolatedWsEndpoint)));
    }


    private static void assertFullyVisible(View view) {
        String label = view.getId() == View.NO_ID ? ((TextView) view).getText().toString()
                : view.getResources().getResourceEntryName(view.getId());
        assertTrue("字段或按钮应实际显示：" + label, view.isShown());
        assertTrue("字段或按钮应有完整尺寸：" + label, view.getWidth() > 0 && view.getHeight() > 0);
        Rect visible = new Rect();
        assertTrue("字段或按钮应进入实际视口：" + label, view.getGlobalVisibleRect(visible));
        assertEquals("字段或按钮不能被父容器横向裁切：" + label, view.getWidth(), visible.width());
        assertEquals("字段或按钮不能被父容器纵向裁切：" + label, view.getHeight(), visible.height());
        Rect viewport = new Rect();
        assertTrue(view.getRootView().getGlobalVisibleRect(viewport));
        assertTrue("字段或按钮应完全位于窗口视口内：" + label, viewport.contains(visible));
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            Layout layout = text.getLayout();
            assertNotNull("实际文字布局应已完成：" + label, layout);
            if (view.getId() != R.id.staff_search)
                for (int line = 0; line < layout.getLineCount(); line++)
                    assertEquals("员工资料及按钮文字不能省略：" + label, 0, layout.getEllipsisCount(line));
            int availableHeight = text.getHeight() - text.getCompoundPaddingTop() - text.getCompoundPaddingBottom();
            assertTrue("字段或按钮文字不能纵向裁切：" + label + "，文字高度=" + layout.getHeight()
                    + "，可用高度=" + availableHeight, layout.getHeight() <= availableHeight);
        }
    }

    private void showListPosition(int position) {
        onMain(() -> {
            RecyclerListTestHelper.scroll(((RecyclerView) resumed(StaffActivity.class).findViewById(R.id.staff_list)), position, 0);
            return null;
        });
        await(() -> onMain(() -> {
            RecyclerView list = resumed(StaffActivity.class).findViewById(R.id.staff_list);
            View row = RecyclerListTestHelper.row(list, position);
            if (row == null) return false;
            JSONObject person = (JSONObject) RecyclerListTestHelper.item(list, position);
            if (!person.optString("name").equals(text(row, R.id.staff_row_name))) return false;
            for (int id : rowIds()) {
                View field = row.findViewById(id);
                Rect fieldBounds = screenBounds(field), listBounds = screenBounds(list);
                if (!field.isShown() || field.getWidth() <= 0 || field.getHeight() <= 0
                        || fieldBounds.top < listBounds.top || fieldBounds.bottom > listBounds.bottom)
                    return false;
            }
            return true;
        }), "滚动后员工资料和操作应完整进入列表视口：" + position);
    }

    private static int[] rowIds() {
        return new int[]{R.id.staff_row_name, R.id.staff_row_detail, R.id.staff_row_enroll,
                R.id.staff_row_edit, R.id.staff_row_delete};
    }

    private static String text(View root, int id) {
        return ((TextView) root.findViewById(id)).getText().toString();
    }

    private static String string(JSONObject person, String key) {
        return person.isNull(key) ? "" : person.optString(key, "").trim();
    }

    private static JSONObject person(long id, String name, String number, String expiry, boolean enabled) throws Exception {
        return new JSONObject().put("id", id).put("name", name).put("staff_no", number == null ? JSONObject.NULL : number)
                .put("health_expiry", expiry == null ? JSONObject.NULL : expiry)
                .put("enabled", enabled).put("face_registered", id == 99103L || id == 99105L).put("created_at", id);
    }

    private void launchList() {
        scenario = ActivityScenario.launch(new Intent(app, StaffActivity.class));
        awaitExpectedStaffOrientation(StaffActivity.class);
        await(() -> onMain(() -> {
            StaffActivity activity = resumed(StaffActivity.class);
            if (activity == null) return false;
            RecyclerView list = activity.findViewById(R.id.staff_list);
            return RecyclerListTestHelper.count(list) == fixtures.size() && list.isEnabled() && list.getWidth() > 0;
        }), "员工列表应读取独立夹具并完成布局");
    }


    private <T extends Activity> void awaitExpectedStaffOrientation(Class<T> type) {
        String expected = InstrumentationRegistry.getArguments().getString("expectedStaffLayoutOrientation", "");
        if (expected.isEmpty()) return;
        assertTrue("验收方向只允许 portrait 或 landscape", "portrait".equals(expected) || "landscape".equals(expected));
        boolean portrait = "portrait".equals(expected);
        await(() -> onMain(() -> resumed(type) != null), "指定方向前员工页面应已恢复");
        onMain(() -> {
            resumed(type).setRequestedOrientation(portrait
                    ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            return null;
        });
        await(() -> onMain(() -> {
            T page = resumed(type);
            if (page == null) return false;
            View root = page.findViewById(android.R.id.content);
            return root.getWidth() > 0 && root.getHeight() > 0 && !root.isLayoutRequested()
                    && (portrait ? root.getHeight() > root.getWidth() : root.getWidth() > root.getHeight())
                    && page.getResources().getConfiguration().orientation == (portrait
                    ? Configuration.ORIENTATION_PORTRAIT : Configuration.ORIENTATION_LANDSCAPE);
        }), "实际员工页面窗口应符合验收方向：" + expected);
    }

    /**
     * 可选截图只写应用自己的外部 files；由执行方拉回工作区 codexFile。
     */
    private void captureList() throws Exception {
        String prefix = InstrumentationRegistry.getArguments().getString("staffUiCapturePrefix", "");
        if (prefix.isEmpty()) return;
        instrumentation.waitForIdleSync();
        // 等待系统合成器的旋转过渡结束，再保存实际列表布局。
        SystemClock.sleep(500);
        File directory = new File(app.getExternalFilesDir(null), "staff-status-ui");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        Bitmap image = instrumentation.getUiAutomation().takeScreenshot();
        assertNotNull(image);
        try (FileOutputStream output = new FileOutputStream(new File(directory,
                prefix.replaceAll("[^A-Za-z0-9_-]", "_") + ".png"))) {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, output));
        } finally {
            image.recycle();
        }
    }

    private void drainIo() throws Exception {
        instrumentation.waitForIdleSync();
        app.networkIo.submit(() -> null).get(10, TimeUnit.SECONDS);
        app.io.submit(() -> null).get(10, TimeUnit.SECONDS);
        instrumentation.waitForIdleSync();
    }

    private <T extends Activity> T resumed(Class<T> type) {
        for (Activity activity : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED))
            if (type.isInstance(activity)) return type.cast(activity);
        return null;
    }

    private void finishPages() {
        for (Stage stage : Stage.values())
            for (Activity activity : new ArrayList<>(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(stage)))
                if (activity.getPackageName().equals(app.getPackageName()) && !activity.isFinishing())
                    activity.finish();
    }

    private <T> T onMain(Callable<T> action) {
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                value.set(action.call());
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) throw new AssertionError(failure.get());
        return value.get();
    }

    private static Map<String, Object> snapshot(SharedPreferences preferences) {
        Map<String, Object> result = new HashMap<>();
        for (Map.Entry<String, ?> entry : preferences.getAll().entrySet())
            result.put(entry.getKey(), entry.getValue() instanceof Set ? new HashSet<>((Set<?>) entry.getValue()) : entry.getValue());
        return result;
    }

    @SuppressWarnings("unchecked")
    private static void restore(SharedPreferences preferences, Map<String, Object> original) {
        SharedPreferences.Editor editor = preferences.edit().clear();
        for (Map.Entry<String, Object> entry : original.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof String) editor.putString(entry.getKey(), (String) value);
            else if (value instanceof Boolean) editor.putBoolean(entry.getKey(), (Boolean) value);
            else if (value instanceof Integer) editor.putInt(entry.getKey(), (Integer) value);
            else if (value instanceof Long) editor.putLong(entry.getKey(), (Long) value);
            else if (value instanceof Float) editor.putFloat(entry.getKey(), (Float) value);
            else if (value instanceof Set) editor.putStringSet(entry.getKey(), (Set<String>) value);
            else throw new AssertionError("未知配置类型：" + entry.getKey());
        }
        assertTrue(editor.commit());
        assertEquals(original, preferences.getAll());
    }

    private static void await(BooleanSupplier condition, String message) {
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        do {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail(message);
    }
}


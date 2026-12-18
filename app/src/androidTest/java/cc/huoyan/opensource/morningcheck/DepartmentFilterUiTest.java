package cc.huoyan.opensource.morningcheck;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ListAdapter;
import android.widget.ListView;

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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import cc.huoyan.opensource.morningcheck.data.AppStore;
import cc.huoyan.opensource.morningcheck.data.Jsons;
import cc.huoyan.opensource.morningcheck.sdk.MorningSdkSettings;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/**
 * 以独立业务库和本机 SDK 验收通用选择弹窗的按需布局和滚动选择。
 */
@RunWith(AndroidJUnit4.class)
public final class DepartmentFilterUiTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final CopyOnWriteArrayList<WebSocket> sockets = new CopyOnWriteArrayList<>();
    private final AtomicInteger businessRequests = new AtomicInteger();
    private final AtomicReference<Throwable> serverFailure = new AtomicReference<>();
    private MorningApplication app;
    private AppStore originalStore, isolatedStore;
    private SharedPreferences preferences;
    private Map<String, Object> originalPreferences;
    private MockWebServer endpoint;
    private String databaseName;
    private ActivityScenario<? extends BaseMorningActivity> scenario;

    @Before
    public void isolateStoreAndSdk() throws Exception {
        app = (MorningApplication) instrumentation.getTargetContext().getApplicationContext();
        preferences = app.getSharedPreferences("device", Context.MODE_PRIVATE);
        originalPreferences = snapshot(preferences);
        onMain(() -> {
            assertFalse("不能中断门店登录", app.shopLogin().getState().isRunning());
            finishPages();
            app.sdkSession().disconnect();
            return null;
        });
        instrumentation.waitForIdleSync();
        app.io.submit(() -> {
        }).get(10, TimeUnit.SECONDS);
        originalStore = app.store;
        databaseName = "choice-dialog-ui-" + UUID.randomUUID() + ".db";
        isolatedStore = new AppStore(new ContextWrapper(app) {
            @Override
            public File getDatabasePath(String name) {
                return app.getDatabasePath(databaseName);
            }

            @Override
            public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                                                       SQLiteDatabase.CursorFactory factory) {
                return app.openOrCreateDatabase(databaseName, mode, factory);
            }

            @Override
            public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                                                       SQLiteDatabase.CursorFactory factory, DatabaseErrorHandler handler) {
                return app.openOrCreateDatabase(databaseName, mode, factory, handler);
            }
        });
        app.io.submit(() -> isolatedStore.getWritableDatabase()).get(10, TimeUnit.SECONDS);
        onMain(() -> {
            app.store = isolatedStore;
            return null;
        });
        endpoint = new MockWebServer();
        endpoint.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (!"/sdk".equals(request.getPath())) {
                    businessRequests.incrementAndGet();
                    return new MockResponse().setResponseCode(503);
                }
                return new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                    @Override
                    public void onOpen(WebSocket socket, Response response) {
                        sockets.add(socket);
                    }

                    @Override
                    public void onMessage(WebSocket socket, String text) {
                        try {
                            JSONObject request = new JSONObject(text);
                            JSONObject data = "getStatus".equals(request.optString("cmd"))
                                    ? Jsons.obj("sdk_state", "READY", "model_ready", true, "certificate_valid", true)
                                    : new JSONObject();
                            socket.send(Jsons.obj("requestId", request.getString("requestId"), "code", 0,
                                    "reason", "通用选择隔离夹具", "data", data).toString());
                        } catch (Throwable error) {
                            serverFailure.set(error);
                        }
                    }
                });
            }
        });
        endpoint.start();
        assertTrue(preferences.edit().putString(MorningSdkSettings.TRANSPORT_KEY, "ws")
                .putString(MorningSdkSettings.ENDPOINT_KEY, endpoint.url("/sdk").toString().replaceFirst("http", "ws"))
                .putString("cloud_url", endpoint.url("/cloud").toString()).putString("cloud_token", "")
                .putBoolean("voice", false).commit());
    }

    @After
    public void restoreStoreAndSdk() throws Exception {
        try {
            if (scenario != null) scenario.close();
            if (app != null) onMain(() -> {
                finishPages();
                app.sdkSession().disconnect();
                return null;
            });
            instrumentation.waitForIdleSync();
            if (app != null) app.networkIo.submit(() -> {
            }).get(10, TimeUnit.SECONDS);
            if (app != null) app.io.submit(() -> {
            }).get(10, TimeUnit.SECONDS);
            instrumentation.waitForIdleSync();
        } finally {
            try {
                if (originalStore != null) onMain(() -> {
                    app.store = originalStore;
                    return null;
                });
                if (isolatedStore != null) isolatedStore.close();
                if (databaseName != null) assertTrue(app.deleteDatabase(databaseName));
                if (originalPreferences != null) restore(preferences, originalPreferences);
            } finally {
                for (WebSocket socket : sockets) socket.close(1001, "选项筛选测试结束");
                if (endpoint != null) endpoint.shutdown();
            }
        }
        assertEquals("筛选不能访问业务云", 0, businessRequests.get());
        assertNull("隔离 SDK 不能发生异常", serverFailure.get());
    }

    @Test
    public void largeChoiceListMeasuresOnlyVisibleRangeAndCanSelectLastAtSystemFont() throws Exception {
        scenario = ActivityScenario.launch(new Intent(app, StaffActivity.class));
        await(() -> onMain(() -> resumed(StaffActivity.class) != null
                && resumed(StaffActivity.class).loaded), "员工管理页面应加载完成");
        for (int orientation : new int[]{ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT}) {
            onMain(() -> {
                resumed(StaffActivity.class).setRequestedOrientation(orientation);
                return null;
            });
            int expected = orientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
            await(() -> onMain(() -> resumed(StaffActivity.class) != null
                    && resumed(StaffActivity.class).getResources().getConfiguration().orientation == expected
                    && resumed(StaffActivity.class).loaded), "应完成方向切换");
            AtomicInteger highestBound = new AtomicInteger(-1), created = new AtomicInteger(), selected = new AtomicInteger(-1);
            Dialog choices = onMain(() -> {
                List<String> labels = new ArrayList<>();
                for (int index = 0; index < 1500; index++) labels.add("测试选项" + index);
                androidx.appcompat.app.AlertDialog dialog = DesignChoiceDialog.create(resumed(StaffActivity.class),
                        "选择选项", "请选择一项", labels, 0, selected::set);
                dialog.create();
                ListView rows = list(dialog);
                ListAdapter source = rows.getAdapter();
                rows.setAdapter(new BaseAdapter() {
                    public int getCount() {
                        return source.getCount();
                    }

                    public Object getItem(int position) {
                        return source.getItem(position);
                    }

                    public long getItemId(int position) {
                        return source.getItemId(position);
                    }

                    public View getView(int position, View recycled, ViewGroup parent) {
                        highestBound.set(Math.max(highestBound.get(), position));
                        if (recycled == null) created.incrementAndGet();
                        return source.getView(position, recycled, parent);
                    }
                });
                return ImmersiveUi.show(dialog);
            });
            try {
                await(() -> onMain(() -> list(choices).getChildCount() > 0), "选项列表应可见");
                onMain(() -> {
                    assertTrue("打开弹窗不能测量全部1500项", highestBound.get() < 100);
                    assertTrue("测量应复用行，创建量只与视口有关", created.get() < 60);
                    assertTrue("弹窗不能越出宿主页面", bounds(choices.getWindow().getDecorView()).height()
                            <= resumed(StaffActivity.class).getWindow().getDecorView().getHeight());
                    list(choices).setSelection(1499);
                    return null;
                });
                await(() -> onMain(() -> list(choices).getLastVisiblePosition() == 1499), "最后一个选项应可滚入视口");
                onMain(() -> {
                    ListView rows = list(choices);
                    View last = rows.getChildAt(1499 - rows.getFirstVisiblePosition());
                    assertTrue(rows.performItemClick(last, 1499, rows.getItemIdAtPosition(1499)));
                    assertEquals(1499, selected.get());
                    assertFalse(choices.isShowing());
                    return null;
                });
            } finally {
                onMain(() -> {
                    choices.dismiss();
                    return null;
                });
            }
        }
    }

    private static ListView list(Dialog dialog) {
        return dialog.findViewById(R.id.department_filter_options);
    }

    private static Rect bounds(View view) {
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        return new Rect(location[0], location[1], location[0] + view.getWidth(), location[1] + view.getHeight());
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
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                result.set(action.call());
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) throw new AssertionError(failure.get());
        return result.get();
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

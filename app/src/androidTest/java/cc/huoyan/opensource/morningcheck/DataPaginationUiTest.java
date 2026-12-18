package cc.huoyan.opensource.morningcheck;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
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
 * 使用独立数据库和本机 WS 夹具，验收分页控件、筛选及页面重建，不读写真实业务资料。
 */
@RunWith(AndroidJUnit4.class)
public final class DataPaginationUiTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final CopyOnWriteArrayList<WebSocket> sockets = new CopyOnWriteArrayList<>();
    private final AtomicInteger businessRequests = new AtomicInteger();
    private final CopyOnWriteArrayList<String> sdkCommands = new CopyOnWriteArrayList<>();
    private final AtomicReference<Throwable> serverFailure = new AtomicReference<>();
    private final CountDownLatch delayedStaffRequest = new CountDownLatch(1);
    private final CountDownLatch finishStaffResponse = new CountDownLatch(1);
    private final AtomicInteger delayedStaffRequests = new AtomicInteger();
    private volatile boolean allowDelayedStaffQuery;
    private volatile JSONObject isolatedFaceDetail;
    private MorningApplication app;
    private AppStore originalStore, isolatedStore;
    private SharedPreferences preferences;
    private Map<String, Object> originalPreferences;
    private MockWebServer endpoint;
    private String databaseName;
    private final ArrayList<String> testPhotoNames = new ArrayList<>();
    private ActivityScenario<? extends BaseMorningActivity> scenario;

    @Before
    public void isolateDatabaseAndConnections() throws Exception {
        app = (MorningApplication) instrumentation.getTargetContext().getApplicationContext();
        preferences = app.getSharedPreferences("device", Context.MODE_PRIVATE);
        originalPreferences = snapshot(preferences);
        onMain(() -> {
            assertFalse("不能中断操作员的门店登录", app.shopLogin().getState().isRunning());
            finishPages();
            app.sdkSession().disconnect();
            return null;
        });
        instrumentation.waitForIdleSync();
        app.io.submit(() -> {
        }).get(10, TimeUnit.SECONDS);
        originalStore = app.store;
        databaseName = "pagination-ui-" + UUID.randomUUID() + ".db";
        // SQLiteOpenHelper 在不同 Android 版本调用不同重载，全部映射到这份 UUID 测试库。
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
            public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                if (allowDelayedStaffQuery && "/cloud/staff/1/".equals(request.getPath())) {
                    if (!"pagination-test-token".equals(request.getHeader("X-USER-TOKEN"))) {
                        serverFailure.set(new AssertionError("本机云查询应携带配置的测试令牌"));
                        return new MockResponse().setResponseCode(401);
                    }
                    delayedStaffRequests.incrementAndGet();
                    delayedStaffRequest.countDown();
                    if (!finishStaffResponse.await(10, TimeUnit.SECONDS))
                        return new MockResponse().setResponseCode(504);
                    return new MockResponse().setBody(Jsons.obj("code", 0, "data",
                            Jsons.obj("id", 1, "name", "回执更新员工", "staff_no", "S1")).toString());
                }
                if (request.getPath() == null || !request.getPath().startsWith("/sdk")) {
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
                            sdkCommands.add(request.optString("cmd"));
                            JSONObject data = "getStatus".equals(request.optString("cmd"))
                                    ? Jsons.obj("sdk_state", "READY", "model_ready", true, "certificate_valid", true)
                                    : "userDetail".equals(request.optString("cmd")) && isolatedFaceDetail != null
                                    ? isolatedFaceDetail
                                    : new JSONObject();
                            socket.send(Jsons.obj("requestId", request.getString("requestId"), "code", 0,
                                    "reason", "分页本机测试夹具", "data", data).toString());
                        } catch (Throwable error) {
                            serverFailure.set(error);
                        }
                    }
                });
            }
        });
        endpoint.start(java.net.InetAddress.getByName("127.0.0.2"), 0);
        assertTrue(preferences.edit().putString(MorningSdkSettings.TRANSPORT_KEY, "ws")
                .putString(MorningSdkSettings.ENDPOINT_KEY, endpoint.url("/sdk").toString().replaceFirst("http", "ws"))
                .putString("cloud_url", endpoint.url("/cloud").toString()).putString("cloud_token", "")
                .putString("face_camera", "usb:UI-DESIGN-NO-CAMERA")
                .putString("hand_camera", "usb:UI-DESIGN-NO-CAMERA")
                .putBoolean("voice", false).commit());
    }

    @After
    public void restoreDatabaseAndConfiguration() throws Exception {
        finishStaffResponse.countDown();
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
                if (isolatedStore != null) app.io.submit(() -> {
                    for (String name : testPhotoNames) {
                        File photo = isolatedStore.photo(name);
                        assertTrue("仅清理本用例创建的照片", !photo.exists() || photo.delete());
                    }
                    return null;
                }).get(10, TimeUnit.SECONDS);
                if (originalStore != null) onMain(() -> {
                    app.store = originalStore;
                    return null;
                });
                if (isolatedStore != null) isolatedStore.close();
                if (databaseName != null) assertTrue(app.deleteDatabase(databaseName));
                if (originalPreferences != null) restore(preferences, originalPreferences);
            } finally {
                for (WebSocket socket : sockets) socket.close(1001, "分页测试结束");
                if (endpoint != null) endpoint.shutdown();
            }
        }
        assertEquals("分页不能访问业务云", 0, businessRequests.get());
        assertEquals("普通页面和详情刷新不能查询暂停的云端托管", 0, sdkCommandCount("getCloudStatus"));
        assertEquals("隐藏入口不能提交云端托管开关", 0, sdkCommandCount("setCloudStatus"));
        assertNull(serverFailure.get());
    }


    @Test
    public void staffSearchPagesAndRestoresSameQueryAfterRecreation() throws Exception {
        app.io.submit(() -> {
            for (int i = 1; i <= 55; i++)
                isolatedStore.saveStaff(Jsons.obj("id", i,
                        "name", (i <= 45 ? "分页员工 " : "其他员工 ") + i, "staff_no", "S" + i,
                        "created_at", i));
        }).get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(new Intent(app, StaffActivity.class));
        awaitStaffPage(1, 55, 24);
        onMain(() -> {
            StaffActivity page = resumed(StaffActivity.class);
            assertTrue("仍可添加本机员工", page.findViewById(R.id.staff_add).isShown());
            ((EditText) page.findViewById(R.id.staff_search)).setText("分页员工");
            return null;
        });
        awaitStaffPage(1, 45, 24);
        String firstId = onMain(() -> personAt(resumed(StaffActivity.class), 0).optString("id"));
        click(StaffActivity.class, R.id.staff_load_more);
        awaitStaffPage(2, 45, 45);
        assertEquals("累计追加保留已加载的首条", firstId, onMain(() -> personAt(resumed(StaffActivity.class), 0).optString("id")));
        onMain(() -> {
            assertFalse(resumed(StaffActivity.class).findViewById(R.id.staff_load_more).isShown());
            return null;
        });
        scenario.recreate();
        awaitStaffPage(2, 45, 45);
        onMain(() -> {
            assertEquals("分页员工", ((EditText) resumed(StaffActivity.class).findViewById(R.id.staff_search)).getText().toString());
            ((EditText) resumed(StaffActivity.class).findViewById(R.id.staff_search)).setText("不存在");
            return null;
        });
        awaitStaffPage(1, 0, 0);
        onMain(() -> {
            StaffActivity page = resumed(StaffActivity.class);
            assertTrue(page.findViewById(R.id.staff_empty).isShown());
            assertFalse(page.findViewById(R.id.staff_load_more).isShown());
            return null;
        });
    }

    @Test
    public void staffAppendRestoresPageAndClampsAfterRefresh() throws Exception {
        app.io.submit(() -> {
            for (int i = 1; i <= 55; i++)
                isolatedStore.saveStaff(Jsons.obj("id", i,
                        "name", "跳页员工 " + i, "staff_no", "J" + i, "created_at", i));
        }).get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(new Intent(app, StaffActivity.class));
        awaitListTestOrientation(StaffActivity.class);
        awaitStaffPage(1, 55, 24);
        captureUi("staff-list-refined");
        click(StaffActivity.class, R.id.staff_load_more);
        awaitStaffPage(2, 55, 48);
        assertEquals("累加后第二页首条应在原有 24 条之后", 31L,
                onMain(() -> personAt(resumed(StaffActivity.class), 24).optLong("id")).longValue());
        scenario.recreate();
        awaitStaffPage(2, 55, 48);
        onMain(() -> {
            resumed(StaffActivity.class).<EditText>findViewById(R.id.staff_search).setText("不存在的跳页员工");
            return null;
        });
        awaitStaffPage(1, 0, 0);
        onMain(() -> {
            StaffActivity page = resumed(StaffActivity.class);
            assertTrue(page.findViewById(R.id.staff_empty).isShown());
            assertFalse(page.findViewById(R.id.staff_load_more).isShown());
            page.<EditText>findViewById(R.id.staff_search).setText("");
            return null;
        });
        awaitStaffPage(1, 55, 24);
        click(StaffActivity.class, R.id.staff_load_more);
        awaitStaffPage(2, 55, 48);
        click(StaffActivity.class, R.id.staff_load_more);
        awaitStaffPage(3, 55, 55);
        app.io.submit(() -> {
            for (int i = 21; i <= 55; i++) isolatedStore.removeStaff(i);
        }).get(10, TimeUnit.SECONDS);
        // 用进程内实际资料变更通知触发刷新，验证末页消失后页码会收敛。
        onMain(() -> {
            app.notifyStaffChanged();
            return null;
        });
        awaitStaffPage(1, 20, 20);
        assertEquals(20L, onMain(() -> personAt(resumed(StaffActivity.class), 0).optLong("id")).longValue());
    }


    @Test
    public void staffEditorKeepsFocusedTabletFieldWhenWindowBecomesPhone() throws Exception {
        scenario = ActivityScenario.launch(new Intent(app, StaffEditActivity.class));
        awaitPage(StaffEditActivity.class, R.id.staff_edit_save);
        StaffEditActivity page = onMain(() -> resumed(StaffEditActivity.class));
        Configuration original = onMain(() -> new Configuration(page.getResources().getConfiguration()));
        int[] fields = {R.id.staff_edit_name, R.id.staff_edit_number};
        int[] groups = {R.id.staff_edit_group_name, R.id.staff_edit_group_number};
        String[] drafts = {"重排中的员工姓名", "0023"};
        try {
            for (int index = 0; index < fields.length; index++) {
                final int inputId = fields[index], groupId = groups[index];
                final String draft = drafts[index];
                onMain(() -> {
                    reflowStaffEditor(page, original, 800, 1280);
                    assertFalse("起点必须实际采用平板资源", page.getResources().getBoolean(R.bool.mc_phone));
                    EditText input = page.findViewById(inputId);
                    assertTrue("平板完整表单应显示待编辑项", input.isShown());
                    input.setText(draft);
                    assertTrue(input.requestFocus());
                    input.setSelection(2);
                    reflowStaffEditor(page, original, 360, 640);
                    assertTrue("重排后必须实际采用手机资源", page.getResources().getBoolean(R.bool.mc_phone));
                    EditText restored = page.findViewById(inputId);
                    assertNotSame("重排必须加载新 XML，不能仅保留旧控件", input, restored);
                    assertTrue("手机必须继续显示重排前正在编辑的资料项", page.findViewById(groupId).isShown());
                    assertEquals("草稿不能因窗口变窄丢失", draft, restored.getText().toString());
                    assertTrue("重排后焦点必须仍在当前编辑项", restored.hasFocus());
                    assertEquals("重排后光标位置必须保留", 2, restored.getSelectionStart());
                    return null;
                });
            }
        } finally {
            onMain(() -> {
                // 只改变测试进程的资源选择并立即还原，不修改系统分辨率、密度或字体。
                page.getResources().updateConfiguration(original, page.getResources().getDisplayMetrics());
                page.onConfigurationChanged(new Configuration(original));
                return null;
            });
        }
    }

    @SuppressWarnings("deprecation")
    private static void reflowStaffEditor(StaffEditActivity page, Configuration baseline, int width, int height) {
        Configuration config = new Configuration(baseline);
        config.smallestScreenWidthDp = width;
        config.screenWidthDp = width;
        config.screenHeightDp = height;
        config.orientation = Configuration.ORIENTATION_PORTRAIT;
        config.screenLayout = (config.screenLayout & ~Configuration.SCREENLAYOUT_SIZE_MASK)
                | (width >= 600 ? Configuration.SCREENLAYOUT_SIZE_XLARGE : Configuration.SCREENLAYOUT_SIZE_NORMAL);
        page.getResources().updateConfiguration(config, page.getResources().getDisplayMetrics());
        page.onConfigurationChanged(config);
    }


    private static Rect pageBounds(View view) {
        int[] origin = new int[2];
        view.getLocationOnScreen(origin);
        return new Rect(origin[0], origin[1], origin[0] + view.getWidth(), origin[1] + view.getHeight());
    }

    private void assertReadableStaffControl(BaseMorningActivity page, int id, int minimumDp) {
        TextView value = page.findViewById(id);
        View root = page.findViewById(R.id.main_root);
        Rect visible = new Rect();
        assertTrue("当前资料与操作控件必须可见：" + id, value.getGlobalVisibleRect(visible));
        assertEquals("输入与操作控件不能被上层裁切：" + id, value.getHeight(), visible.height());
        assertTrue("固定控件不能被键盘压矮：" + id,
                value.getHeight() >= minimumDp * page.getResources().getDisplayMetrics().density - 1);
        assertNotNull("有文字的控件必须完成文本排版", value.getLayout());
        assertTrue("字体与上下内边距必须完整容纳在控件中：" + id,
                value.getLayout().getLineBottom(0) + value.getPaddingTop() + value.getPaddingBottom() <= value.getHeight());
        int[] origin = new int[2];
        root.getLocationOnScreen(origin);
        assertTrue("控件必须完整位于输入法上方：" + id,
                visible.bottom <= origin[1] + root.getHeight() - root.getPaddingBottom());
    }

    @Test
    public void recordDetailPhotosNavigateAllFramesAndReturnWithoutChangingEvidence() throws Exception {
        String recordId = "photo-navigation-" + UUID.randomUUID();
        app.io.submit(() -> {
            JSONArray photos = new JSONArray();
            int[] colors = {Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW};
            for (int i = 0; i < colors.length; i++) {
                Bitmap bitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(colors[i]);
                String name;
                try {
                    name = isolatedStore.savePhoto(recordId, "frame-" + i, bitmap);
                } finally {
                    bitmap.recycle();
                }
                testPhotoNames.add(name);
                photos.put(Jsons.obj("file", name, "label", "采集照片 " + (i + 1)));
            }
            isolatedStore.saveRecord(Jsons.obj("id", recordId, "staff_id", 9,
                    "staff_name", "照片导航测试员工", "status", 0, "upload", "已上传", "created_at", 1,
                    "temperature", "38.1", "abnormal_temperature", 1, "captured_photos", photos));
            return null;
        }).get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(new Intent(app, RecordsActivity.class));
        awaitRecordPage(1, 1, 1);
        awaitListTestOrientation(RecordsActivity.class);
        onMain(() -> {
            RecyclerView list = resumed(RecordsActivity.class).findViewById(R.id.records_list);
            assertTrue(RecyclerListTestHelper.click(list, 0));
            return null;
        });
        awaitPage(RecordDetailActivity.class, R.id.record_detail_photos);
        awaitListTestOrientation(RecordDetailActivity.class);
        await(() -> onMain(() -> {
            RecordDetailActivity page = resumed(RecordDetailActivity.class);
            RecyclerView list = page == null ? null : page.findViewById(R.id.record_detail_photos);
            return list != null && list.isShown() && list.getAdapter() != null
                    && list.getAdapter().getItemCount() == 4
                    && list.getLayoutManager() instanceof GridLayoutManager
                    && !list.isLayoutRequested() && list.getChildCount() > 0;
        }), "详情应展示全部四张采集照片");
        onMain(() -> {
            RecordDetailActivity page = resumed(RecordDetailActivity.class);
            RecyclerView list = page.findViewById(R.id.record_detail_photos);
            Rect visible = new Rect();
            View viewport = (View) list.getParent();
            assertEquals("照片网格应铺满采集照片区域宽度",
                    viewport.getWidth() - viewport.getPaddingLeft() - viewport.getPaddingRight(), list.getWidth());
            assertEquals("照片网格应铺满采集照片区域高度",
                    viewport.getHeight() - viewport.getPaddingTop() - viewport.getPaddingBottom(), list.getHeight());
            assertTrue("采集照片列表必须可见", list.getGlobalVisibleRect(visible));
            assertEquals("采集照片列表不能被横向裁切", list.getWidth(), visible.width());
            assertEquals("采集照片列表不能被上下裁切", list.getHeight(), visible.height());
            TextView hint = page.findViewById(R.id.record_photo_hint);
            assertTrue("照片下方应保留查看入口说明", hint.isShown());
            assertEquals("点击图片查看详情", hint.getText().toString());
            GridLayoutManager manager = (GridLayoutManager) list.getLayoutManager();
            assertEquals("采集照片每行应展示两张", 2, manager.getSpanCount());
            assertEquals("采集照片应按竖向网格排列", RecyclerView.VERTICAL, manager.getOrientation());
            View first = manager.findViewByPosition(0), second = manager.findViewByPosition(1);
            assertNotNull("第一张采集照片应完成布局", first);
            assertNotNull("第二张采集照片应完成布局", second);
            Rect left = new Rect(), right = new Rect();
            manager.getDecoratedBoundsWithMargins(first, left);
            manager.getDecoratedBoundsWithMargins(second, right);
            assertEquals("同一行的采集照片顶部应对齐", left.top, right.top);
            assertTrue("每行两张采集照片应等宽", Math.abs(left.width() - right.width()) <= 1);
            assertEquals("首列应从照片区域左边缘开始", list.getPaddingLeft(), left.left);
            assertEquals("两列应连续占满照片区域", left.right, right.left);
            assertEquals("第二列应覆盖到照片区域右边缘", list.getWidth() - list.getPaddingRight(), right.right);
            assertFalse("采集照片网格不应横向滚动", list.canScrollHorizontally(1) || list.canScrollHorizontally(-1));
            return null;
        });
        captureUi("record-photo-list-start");
        RecordDetailActivity source = onMain(() -> resumed(RecordDetailActivity.class));
        onMain(() -> {
            RecyclerView list = source.findViewById(R.id.record_detail_photos);
            list.scrollToPosition(3);
            return null;
        });
        await(() -> onMain(() -> {
            RecyclerView list = source.findViewById(R.id.record_detail_photos);
            GridLayoutManager manager = (GridLayoutManager) list.getLayoutManager();
            View last = manager.findViewByPosition(3);
            Rect visible = new Rect();
            return !list.isLayoutRequested() && last != null && last.isShown()
                    && last.getLocalVisibleRect(visible) && visible.width() > 0 && visible.height() > 0;
        }), "竖向网格应能查看最后一张照片");
        captureUi("record-photo-list-end");
        onMain(() -> {
            RecyclerView list = source.findViewById(R.id.record_detail_photos);
            ((GridLayoutManager) list.getLayoutManager()).scrollToPositionWithOffset(1, 0);
            return null;
        });
        await(() -> onMain(() -> {
            RecyclerView list = source.findViewById(R.id.record_detail_photos);
            GridLayoutManager manager = (GridLayoutManager) list.getLayoutManager();
            View second = manager.findViewByPosition(1);
            return !list.isLayoutRequested() && second != null && second.isShown()
                    && second.findViewById(R.id.record_photo_thumbnail).hasOnClickListeners();
        }), "照片网格应能返回第二张照片并打开原始下标");
        int[] scrollPosition = onMain(() -> {
            RecyclerView list = source.findViewById(R.id.record_detail_photos);
            GridLayoutManager manager = (GridLayoutManager) list.getLayoutManager();
            int first = manager.findFirstVisibleItemPosition();
            int offset = manager.getDecoratedTop(manager.findViewByPosition(first)) - list.getPaddingTop();
            assertTrue(manager.findViewByPosition(1).findViewById(R.id.record_photo_thumbnail).performClick());
            return new int[]{first, offset};
        });
        awaitPhotoPosition(2, 4);
        click(RecordPhotoActivity.class, R.id.photo_next);
        awaitPhotoPosition(3, 4);
        click(RecordPhotoActivity.class, R.id.photo_next);
        awaitPhotoPosition(4, 4);
        onMain(() -> {
            RecordPhotoActivity photo = resumed(RecordPhotoActivity.class);
            assertFalse("最后一张不能继续向后", photo.findViewById(R.id.photo_next).isEnabled());
            assertInsidePage(photo, R.id.photo_previous);
            assertInsidePage(photo, R.id.photo_next);
            return null;
        });
        click(RecordPhotoActivity.class, R.id.photo_previous);
        awaitPhotoPosition(3, 4);
        RecordPhotoActivity oldViewer = onMain(() -> resumed(RecordPhotoActivity.class));
        onMain(() -> {
            oldViewer.recreate();
            return null;
        });
        await(() -> onMain(() -> resumed(RecordPhotoActivity.class) != null
                && resumed(RecordPhotoActivity.class) != oldViewer), "查看器重建应替换原页面");
        awaitPhotoPosition(3, 4);
        click(RecordPhotoActivity.class, R.id.header_home);
        awaitPage(RecordDetailActivity.class, R.id.record_detail_photos);
        await(() -> onMain(() -> {
            RecyclerView list = source.findViewById(R.id.record_detail_photos);
            GridLayoutManager manager = (GridLayoutManager) list.getLayoutManager();
            View first = manager.findViewByPosition(scrollPosition[0]);
            return !list.isLayoutRequested() && first != null
                    && manager.findFirstVisibleItemPosition() == scrollPosition[0]
                    && manager.getDecoratedTop(first) - list.getPaddingTop() == scrollPosition[1];
        }), "查看器返回后应保留照片竖向浏览位置");
        onMain(() -> {
            assertSame("查看器返回原详情而不是新建页面", source, resumed(RecordDetailActivity.class));
            assertTrue(source.findViewById(R.id.record_detail_fields).isShown());
            assertTrue(source.findViewById(R.id.record_detail_photos).isShown());
            source.recreate();
            return null;
        });
        await(() -> onMain(() -> {
                    RecordDetailActivity page = resumed(RecordDetailActivity.class);
                    if (page == null || page == source || !page.findViewById(R.id.record_detail_fields).isShown())
                        return false;
                    RecyclerView list = page.findViewById(R.id.record_detail_photos);
                    if (list.getAdapter() == null || list.getAdapter().getItemCount() != 4
                            || !(list.getLayoutManager() instanceof GridLayoutManager) || list.isLayoutRequested())
                        return false;
                    GridLayoutManager manager = (GridLayoutManager) list.getLayoutManager();
                    View first = manager.findViewByPosition(scrollPosition[0]);
                    return first != null && manager.findFirstVisibleItemPosition() == scrollPosition[0]
                            && manager.getDecoratedTop(first) - list.getPaddingTop() == scrollPosition[1];
                }),
                "详情重建应同时展示字段与完整照片列表");
        click(RecordDetailActivity.class, R.id.header_home);
        awaitRecordPage(1, 1, 1);
        JSONObject result = app.io.submit(() -> isolatedStore.record(recordId)).get(10, TimeUnit.SECONDS);
        assertEquals(0, result.optInt("status"));
        assertEquals(1, result.optInt("abnormal_temperature"));
        assertEquals("38.1", result.optString("temperature"));
        assertEquals("已上传", result.optString("upload"));
        assertEquals(4, result.optJSONArray("captured_photos").length());
        for (String name : testPhotoNames)
            assertTrue("页面导航不能删除证据照片", isolatedStore.photo(name).isFile());
    }

    private void awaitPhotoPosition(int selected, int total) {
        awaitListTestOrientation(RecordPhotoActivity.class);
        await(() -> onMain(() -> {
            RecordPhotoActivity photo = resumed(RecordPhotoActivity.class);
            if (photo == null) return false;
            TextView position = photo.findViewById(R.id.photo_position);
            TextView caption = photo.findViewById(R.id.photo_caption);
            RecyclerView pager = photo.findViewById(R.id.photo_pager);
            if (pager == null || pager.isLayoutRequested() || pager.getScrollState() != RecyclerView.SCROLL_STATE_IDLE)
                return false;
            RecyclerView.ViewHolder holder = pager.findViewHolderForAdapterPosition(selected - 1);
            if (holder == null || pager.getLayoutManager().getDecoratedLeft(holder.itemView) != pager.getPaddingLeft())
                return false;
            ImageView image = holder.itemView.findViewById(R.id.photo_image);
            return position != null && (selected + "/" + total).equals(position.getText().toString().replaceAll("\\s+", ""))
                    && caption != null && caption.getText().toString().contains("采集照片 " + selected)
                    && image != null && image.getDrawable() != null
                    && holder.itemView.findViewById(R.id.photo_empty).getVisibility() == View.GONE;
        }), "照片查看器未收敛到第 " + selected + " / " + total + " 张");
    }

    @Test
    public void sdkCertificateAndModelDetailsAreIndependentPages() throws Exception {
        assertFalse("旧版 cloud kind 已不属于可访问的详情类型", SdkDetailsActivity.isDetailKind("cloud"));
        for (String kind : new String[]{"certificate", "model", "status", "capabilities", "cloud"}) {
            scenario = ActivityScenario.launch(new Intent(app, SdkDetailsActivity.class).putExtra(SdkDetailsActivity.EXTRA_KIND, kind));
            awaitListTestOrientation(SdkDetailsActivity.class);
            awaitPage(SdkDetailsActivity.class, R.id.sdk_detail_fields);
            captureUi("sdk-" + kind);
            String expectedTitle = "certificate".equals(kind) ? "设备授权" : "model".equals(kind) ? "模型准备进度"
                    : "capabilities".equals(kind) ? "SDK 能力" : "SDK 状态";
            String command = "certificate".equals(kind) ? "getCertInfo" : "model".equals(kind) ? "getDownloadProgress"
                    : "capabilities".equals(kind) ? "getCapabilities" : "getStatus";
            boolean statusPage = "status".equals(kind) || "cloud".equals(kind);
            onMain(() -> {
                SdkDetailsActivity page = resumed(SdkDetailsActivity.class);
                if (statusPage) {
                    View refresh = page.findViewById(R.id.sdk_detail_refresh);
                    assertEquals("SDK 状态页不提供手动刷新入口", View.GONE, refresh.getVisibility());
                    assertFalse(refresh.isEnabled());
                    assertFalse(refresh.hasOnClickListeners());
                } else assertInsidePage(page, R.id.sdk_detail_refresh);
                assertEquals("旧版 cloud Intent 应回退为设备状态，其余详情类型仍各自显示", expectedTitle,
                        ((TextView) page.findViewById(R.id.header_page_title)).getText().toString());
                assertCloudHostingUnavailable(page);
                return null;
            });
            if (!statusPage) {
                awaitPage(SdkDetailsActivity.class, R.id.sdk_detail_refresh);
                int previousRequests = sdkCommandCount(command);
                click(SdkDetailsActivity.class, R.id.sdk_detail_refresh);
                await(() -> sdkCommandCount(command) > previousRequests, "详情刷新仍应发出对应的真实只读查询：" + command);
                awaitPage(SdkDetailsActivity.class, R.id.sdk_detail_refresh);
            }
            scenario.recreate();
            awaitPage(SdkDetailsActivity.class, R.id.sdk_detail_fields);
            onMain(() -> {
                SdkDetailsActivity page = resumed(SdkDetailsActivity.class);
                assertEquals("重建不能恢复云端托管类型", expectedTitle,
                        ((TextView) page.findViewById(R.id.header_page_title)).getText().toString());
                if (statusPage) {
                    View refresh = page.findViewById(R.id.sdk_detail_refresh);
                    assertEquals("重建后也不恢复状态页刷新按钮", View.GONE, refresh.getVisibility());
                    assertFalse(refresh.hasOnClickListeners());
                }
                assertCloudHostingUnavailable(page);
                return null;
            });
            assertEquals(0, sdkCommandCount("getCloudStatus"));
            assertEquals(0, sdkCommandCount("setCloudStatus"));
            scenario.close();
            scenario = null;
        }
    }

    private int sdkCommandCount(String command) {
        int count = 0;
        for (String actual : sdkCommands) if (command.equals(actual)) count++;
        return count;
    }

    private static void assertCloudHostingUnavailable(SdkDetailsActivity page) {
        View enable = page.findViewById(R.id.sdk_detail_cloud_enable);
        assertEquals("详情页不再提供云端托管开关", View.GONE, enable.getVisibility());
        assertFalse("隐藏开关不能被状态刷新重新启用", enable.isEnabled());
        assertFalse("隐藏开关不能残留写操作监听", enable.hasOnClickListeners());
        assertFalse("程序点击也不能进入开启确认", enable.performClick());
        ListView list = page.findViewById(R.id.sdk_detail_fields);
        assertNotNull("其余 SDK 详情仍有数据列表", list.getAdapter());
        for (int index = 0; index < list.getCount(); index++) {
            String[] row = (String[]) list.getItemAtPosition(index);
            for (String field : row)
                assertFalse("SDK 状态详情不再展示云端托管文案", field.contains("云端托管"));
        }
    }


    private <T extends BaseMorningActivity> void awaitPage(Class<T> type, int control) {
        await(() -> onMain(() -> {
            T page = resumed(type);
            return page != null && page.findViewById(control) != null && page.findViewById(control).isEnabled()
                    && page.findViewById(control).getHeight() > 0;
        }), "页面未就绪：" + type.getSimpleName());
    }

    private void captureUi(String name) throws Exception {
        instrumentation.waitForIdleSync();
        // 等系统旋转过渡和上一条短提示结束，截图记录稳定的列表布局。
        SystemClock.sleep(2100);
        android.graphics.Bitmap bitmap = instrumentation.getUiAutomation().takeScreenshot();
        assertNotNull("页面截图必须可读取", bitmap);
        if ("landscape".equals(InstrumentationRegistry.getArguments().getString("expected_orientation")))
            assertTrue("横屏验证必须实际使用横屏视口", bitmap.getWidth() > bitmap.getHeight());
        File folder = new File(app.getFilesDir(), "codex-ui-evidence");
        assertTrue(folder.isDirectory() || folder.mkdirs());
        try (java.io.FileOutputStream output = new java.io.FileOutputStream(new File(folder, name + ".png"))) {
            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output));
        } finally {
            bitmap.recycle();
        }
    }

    private void assertInsidePage(BaseMorningActivity page, int id) {
        View root = page.findViewById(R.id.main_root), action = page.findViewById(id);
        Rect visible = new Rect();
        assertTrue("操作控件必须可见", action.getGlobalVisibleRect(visible));
        assertEquals("操作控件不能被裁切", action.getHeight(), visible.height());
        assertTrue("操作控件必须在当前页面内", visible.bottom <= root.getHeight());
    }

    private <T extends BaseMorningActivity> void awaitListTestOrientation(Class<T> type) {
        String expected = InstrumentationRegistry.getArguments().getString("expected_orientation", "");
        if (expected.isEmpty()) return;
        setListTestOrientation(type, "portrait".equals(expected));
    }

    private <T extends BaseMorningActivity> void setListTestOrientation(Class<T> type, boolean portrait) {
        await(() -> onMain(() -> resumed(type) != null), "方向检查前页面应已恢复");
        onMain(() -> {
            resumed(type).setRequestedOrientation(portrait ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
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
        }), "列表必须实际使用指定方向：" + (portrait ? "portrait" : "landscape"));
    }

    @Test
    public void recordsAppendKeepsPageAfterRecreationAndResetsForResultFilter() throws Exception {
        app.io.submit(() -> {
            for (int i = 1; i <= 55; i++)
                isolatedStore.saveRecord(Jsons.obj("id", "jump-record-" + i,
                        "staff_id", i, "staff_name", "跳页记录员工 " + i, "staff_no", "R" + i,
                        "created_at", i, "status", i <= 45 ? 0 : 1, "temperature", "36.5"));
        }).get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(new Intent(app, RecordsActivity.class));
        awaitListTestOrientation(RecordsActivity.class);
        awaitRecordPage(1, 55, 24);
        captureUi("records-list-refined");
        click(RecordsActivity.class, R.id.records_load_more);
        awaitRecordPage(2, 55, 48);
        click(RecordsActivity.class, R.id.records_load_more);
        awaitRecordPage(3, 55, 55);
        assertEquals("jump-record-55", onMain(() -> ((JSONObject) RecyclerListTestHelper.item(((RecyclerView) resumed(RecordsActivity.class)
                .findViewById(R.id.records_list)), 0)).optString("id")));
        scenario.recreate();
        awaitRecordPage(3, 55, 55);
        selectRecordFilter(1);
        awaitRecordPage(1, 10, 10);
        scenario.recreate();
        awaitRecordPage(1, 10, 10);
        onMain(() -> {
            assertEquals("重建后保留正常结果筛选", 1,
                    ((Spinner) resumed(RecordsActivity.class).findViewById(R.id.records_filter)).getSelectedItemPosition());
            return null;
        });
    }

    @Test
    public void recordFiltersPageAndStaySelectedAfterRecreationAndRefresh() throws Exception {
        app.io.submit(() -> {
            for (int i = 1; i <= 55; i++)
                isolatedStore.saveRecord(Jsons.obj("id", "row-" + i,
                        "staff_id", 1, "staff_name", "测试员工", "created_at", i, "status", i <= 45 ? 0 : 1,
                        "temperature", "36.5", "upload", i <= 25 ? "结果待核实" : "已上传"));
        }).get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(new Intent(app, RecordsActivity.class));
        awaitListTestOrientation(RecordsActivity.class);
        awaitRecordPage(1, 55, 24);
        selectRecordFilter(2);
        awaitRecordPage(1, 45, 24);
        click(RecordsActivity.class, R.id.records_load_more);
        awaitRecordPage(2, 45, 45);
        selectRecordFilter(1);
        awaitRecordPage(1, 10, 10);
        scenario.recreate();
        awaitRecordPage(1, 10, 10);
        onMain(() -> {
            Spinner result = resumed(RecordsActivity.class).findViewById(R.id.records_filter);
            assertEquals(3, result.getCount());
            assertEquals(1, result.getSelectedItemPosition());
            return null;
        });
        app.io.submit(() -> {
            for (int i = 46; i <= 55; i++)
                isolatedStore.patchRecord("row-" + i, Jsons.obj("status", 0));
        }).get(10, TimeUnit.SECONDS);
        onMain(() -> {
            resumed(RecordsActivity.class).reload(false, null);
            return null;
        });
        awaitRecordPage(1, 0, 0);
        onMain(() -> {
            RecordsActivity page = resumed(RecordsActivity.class);
            assertTrue(page.findViewById(R.id.records_empty).isShown());
            assertEquals(1, ((Spinner) page.findViewById(R.id.records_filter)).getSelectedItemPosition());
            return null;
        });
    }

    @Test
    public void combinedStaffFiltersSearchNameOrNumberAndSurviveRecreation() throws Exception {
        seedFilterRows();
        scenario = ActivityScenario.launch(new Intent(app, StaffActivity.class));
        awaitListTestOrientation(StaffActivity.class);
        awaitStaffPage(1, 45, 24);
        onMain(() -> {
            ((Spinner) resumed(StaffActivity.class).findViewById(R.id.staff_enabled_filter)).setSelection(1);
            return null;
        });
        awaitStaffPage(1, 30, 24);
        captureUi("staff-combined-filters");
        click(StaffActivity.class, R.id.staff_load_more);
        awaitStaffPage(2, 30, 30);
        scenario.recreate();
        awaitStaffPage(2, 30, 30);
        onMain(() -> {
            StaffActivity page = resumed(StaffActivity.class);
            assertEquals(1, ((Spinner) page.findViewById(R.id.staff_enabled_filter)).getSelectedItemPosition());
            assertEquals(3, page.<ChoiceSpinner>findViewById(R.id.staff_enabled_filter).getCount());
            ((EditText) page.findViewById(R.id.staff_search)).setText("JOB-00");
            return null;
        });
        awaitStaffPage(1, 6, 6);
        onMain(() -> {
            StaffActivity page = resumed(StaffActivity.class);
            RecyclerView list = page.findViewById(R.id.staff_list);
            for (int i = 0; i < RecyclerListTestHelper.count(list); ++i) {
                JSONObject person = (JSONObject) RecyclerListTestHelper.item(list, i);
                assertTrue(person.optBoolean("enabled", true));
                assertTrue(person.optString("staff_no").startsWith("JOB-00"));
            }
            ((EditText) page.findViewById(R.id.staff_search)).setText("名单%_");
            return null;
        });
        awaitStaffPage(1, 0, 0);
        onMain(() -> {
            StaffActivity page = resumed(StaffActivity.class);
            assertTrue(page.findViewById(R.id.staff_empty).isShown());
            assertInsidePage(page, R.id.staff_empty);
            assertInsidePage(page, R.id.staff_enabled_filter);
            assertInsidePage(page, R.id.staff_search);
            assertInsidePage(page, R.id.staff_add);
            return null;
        });
        assertEquals(0, businessRequests.get());
    }

    @Test
    public void combinedRecordFiltersSearchSnapshotsAndKeepOnlyThreeResultChoices() throws Exception {
        seedFilterRows();
        scenario = ActivityScenario.launch(new Intent(app, RecordsActivity.class));
        awaitListTestOrientation(RecordsActivity.class);
        awaitRecordPage(1, 45, 24);
        onMain(() -> {
            Spinner result = resumed(RecordsActivity.class).findViewById(R.id.records_filter);
            String[] labels = result.getResources().getStringArray(R.array.list_filter_record_results);
            assertEquals(3, result.getCount());
            assertEquals(labels.length, result.getCount());
            for (int i = 0; i < labels.length; i++) {
                assertEquals(labels[i], result.getItemAtPosition(i));
            }
            result.setSelection(2);
            return null;
        });
        awaitRecordPage(1, 23, 23);
        captureUi("records-combined-filters");
        onMain(() -> {
            assertFalse(resumed(RecordsActivity.class).findViewById(R.id.records_load_more).isShown());
            return null;
        });
        scenario.recreate();
        awaitRecordPage(1, 23, 23);
        onMain(() -> {
            RecordsActivity page = resumed(RecordsActivity.class);
            assertEquals(2, ((Spinner) page.findViewById(R.id.records_filter)).getSelectedItemPosition());
            ((EditText) page.findViewById(R.id.records_search)).setText("JOB-00");
            return null;
        });
        awaitRecordPage(1, 5, 5);
        onMain(() -> {
            RecordsActivity page = resumed(RecordsActivity.class);
            RecyclerView list = page.findViewById(R.id.records_list);
            for (int i = 0; i < RecyclerListTestHelper.count(list); ++i) {
                JSONObject record = (JSONObject) RecyclerListTestHelper.item(list, i);
                assertTrue(record.optString("staff_no").startsWith("JOB-00"));
                assertEquals(0, record.optInt("status"));
            }
            assertInsidePage(page, R.id.records_filter);
            assertInsidePage(page, R.id.records_search);
            assertInsidePage(page, R.id.records_add);
            return null;
        });
        assertEquals(0, businessRequests.get());
    }

    private void seedFilterRows() throws Exception {
        app.io.submit(() -> {
            for (int i = 0; i < 45; ++i) {
                String number = String.format(java.util.Locale.ROOT, "JOB-%03d", i);
                isolatedStore.saveStaff(Jsons.obj("id", 200 + i, "name", "名单员工" + i,
                        "staff_no", number, "enabled", i % 3 != 0, "created_at", i));
                isolatedStore.saveRecord(Jsons.obj("id", "filter-record-" + i, "staff_id", 200 + i,
                        "staff_name", "历史员工" + i, "staff_no", number, "status", i % 2,
                        "created_at", i, "temperature", "36.5", "upload", "未上传"));
            }
        }).get(10, TimeUnit.SECONDS);
    }

    @Test
    public void staffRecyclerKeepsAdapterAndAnchorAcrossAppendRefreshReturnAndRecreation() throws Exception {
        app.io.submit(() -> {
            for (int index = 1; index <= 80; index++)
                isolatedStore.saveStaff(Jsons.obj("id", index,
                        "name", "滚动员工" + index, "staff_no", "SCROLL-" + index, "created_at", index));
            AppStore.DataPage window = isolatedStore.staffWindow("", 0, 0, 3, 24);
            assertEquals(3, window.page);
            assertEquals(72, window.rows.size());
            assertEquals(80, window.rows.get(0).optLong("id"));
            assertEquals(9, window.rows.get(71).optLong("id"));
        }).get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(new Intent(app, StaffActivity.class));
        awaitListTestOrientation(StaffActivity.class);
        awaitStaffPage(1, 80, 24);
        RecyclerView.Adapter<?> adapter = onMain(() -> resumed(StaffActivity.class)
                .<RecyclerView>findViewById(R.id.staff_list).getAdapter());
        click(StaffActivity.class, R.id.staff_load_more);
        awaitStaffPage(2, 80, 48);
        click(StaffActivity.class, R.id.staff_load_more);
        awaitStaffPage(3, 80, 72);
        positionRecycler(StaffActivity.class, R.id.staff_list, 38, -7);
        String anchor = onMain(() -> RecyclerListTestHelper.item(resumed(StaffActivity.class)
                .findViewById(R.id.staff_list), 38).optString("id"));
        int offset = recyclerOffset(StaffActivity.class, R.id.staff_list);
        onMain(() -> {
            RecyclerView list = resumed(StaffActivity.class).findViewById(R.id.staff_list);
            assertSame("追加页不能重建员工 Adapter", adapter, list.getAdapter());
            Set<String> ids = new HashSet<>();
            for (JSONObject row : resumed(StaffActivity.class).staff) ids.add(row.optString("id"));
            assertEquals(72, ids.size());
            assertTrue(RecyclerListTestHelper.click(list, RecyclerListTestHelper.first(list)));
            return null;
        });
        awaitPage(StaffEditActivity.class, R.id.staff_edit_save);
        onMain(() -> {
            resumed(StaffEditActivity.class).finish();
            return null;
        });
        awaitStaffPage(3, 80, 72);
        awaitRecyclerAnchor(StaffActivity.class, R.id.staff_list, anchor, offset);
        app.io.submit(() -> isolatedStore.saveStaff(Jsons.obj("id", 81, "name", "最新员工",
                "staff_no", "SCROLL-81", "created_at", 81))).get(10, TimeUnit.SECONDS);
        onMain(() -> {
            app.notifyStaffChanged();
            return null;
        });
        awaitStaffPage(3, 81, 72);
        awaitRecyclerAnchor(StaffActivity.class, R.id.staff_list, anchor, offset);
        onMain(() -> {
            assertSame("资料刷新和返回均复用员工 Adapter", adapter,
                    resumed(StaffActivity.class).<RecyclerView>findViewById(R.id.staff_list).getAdapter());
            return null;
        });
        scenario.recreate();
        awaitStaffPage(3, 81, 72);
        awaitRecyclerAnchor(StaffActivity.class, R.id.staff_list, anchor, offset);
        int oldPosition = onMain(() -> RecyclerListTestHelper.first(resumed(StaffActivity.class)
                .findViewById(R.id.staff_list)));
        app.io.submit(() -> {
            isolatedStore.removeStaff(Long.parseLong(anchor));
            return null;
        }).get(10, TimeUnit.SECONDS);
        onMain(() -> {
            app.notifyStaffChanged();
            return null;
        });
        awaitStaffPage(3, 80, 72);
        await(() -> onMain(() -> {
            RecyclerView list = resumed(StaffActivity.class).findViewById(R.id.staff_list);
            View first = RecyclerListTestHelper.row(list, RecyclerListTestHelper.first(list));
            return RecyclerListTestHelper.first(list) == oldPosition && recyclerIdle(resumed(StaffActivity.class))
                    && !anchor.equals(RecyclerListTestHelper.item(list, oldPosition).optString("id"))
                    && first != null && ((LinearLayoutManager) list.getLayoutManager()).getDecoratedTop(first)
                    - list.getPaddingTop() == offset;
        }), "锚点员工删除后应留在邻近行并保留偏移");
    }

    @Test
    public void recordsRecyclerKeepsAdapterAndAnchorAndClampsAfterLastPageDisappears() throws Exception {
        app.io.submit(() -> {
            for (int index = 1; index <= 80; index++)
                isolatedStore.saveRecord(Jsons.obj("id", "scroll-record-" + index,
                        "staff_id", index, "staff_name", "滚动记录" + index, "created_at", index, "status", 1));
            AppStore.DataPage window = isolatedStore.recordsWindow("", 0, 0,
                    cc.huoyan.opensource.morningcheck.domain.RecordDateRange.all().resolvedAt(
                            System.currentTimeMillis(), java.util.TimeZone.getDefault()), 3, 24);
            assertEquals(3, window.page);
            assertEquals(72, window.rows.size());
            assertEquals("scroll-record-80", window.rows.get(0).optString("id"));
            assertEquals("scroll-record-9", window.rows.get(71).optString("id"));
        }).get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(new Intent(app, RecordsActivity.class));
        awaitListTestOrientation(RecordsActivity.class);
        awaitRecordPage(1, 80, 24);
        RecyclerView.Adapter<?> adapter = onMain(() -> resumed(RecordsActivity.class)
                .<RecyclerView>findViewById(R.id.records_list).getAdapter());
        click(RecordsActivity.class, R.id.records_load_more);
        awaitRecordPage(2, 80, 48);
        click(RecordsActivity.class, R.id.records_load_more);
        awaitRecordPage(3, 80, 72);
        positionRecycler(RecordsActivity.class, R.id.records_list, 38, -7);
        String anchor = onMain(() -> RecyclerListTestHelper.item(resumed(RecordsActivity.class)
                .findViewById(R.id.records_list), 38).optString("id"));
        int offset = recyclerOffset(RecordsActivity.class, R.id.records_list);
        onMain(() -> {
            RecyclerView list = resumed(RecordsActivity.class).findViewById(R.id.records_list);
            assertSame("追加页不能重建记录 Adapter", adapter, list.getAdapter());
            assertTrue(RecyclerListTestHelper.click(list, RecyclerListTestHelper.first(list)));
            return null;
        });
        await(() -> onMain(() -> {
            RecordDetailActivity detail = resumed(RecordDetailActivity.class);
            return detail != null && detail.currentRecord != null && anchor.equals(detail.currentRecord.optString("id"));
        }), "真实行点击应打开当前锚点记录详情");
        onMain(() -> {
            resumed(RecordDetailActivity.class).finish();
            return null;
        });
        awaitRecordPage(3, 80, 72);
        awaitRecyclerAnchor(RecordsActivity.class, R.id.records_list, anchor, offset);
        app.io.submit(() -> {
            isolatedStore.saveRecord(Jsons.obj("id", "scroll-record-81", "staff_id", 81,
                    "staff_name", "最新记录", "created_at", 81, "status", 1));
            return null;
        }).get(10, TimeUnit.SECONDS);
        onMain(() -> {
            app.notifyRecordsChanged();
            return null;
        });
        awaitRecordPage(3, 81, 72);
        awaitRecyclerAnchor(RecordsActivity.class, R.id.records_list, anchor, offset);
        onMain(() -> {
            assertSame("返回和资料刷新均复用记录 Adapter", adapter,
                    resumed(RecordsActivity.class).<RecyclerView>findViewById(R.id.records_list).getAdapter());
            return null;
        });
        scenario.recreate();
        awaitRecordPage(3, 81, 72);
        awaitRecyclerAnchor(RecordsActivity.class, R.id.records_list, anchor, offset);
        app.io.submit(() -> isolatedStore.getWritableDatabase().delete("records", "id<>?",
                new String[]{"scroll-record-1"})).get(10, TimeUnit.SECONDS);
        onMain(() -> {
            app.notifyRecordsChanged();
            return null;
        });
        awaitRecordPage(1, 1, 1);
        app.io.submit(() -> isolatedStore.getWritableDatabase().delete("records", null, null)).get(10, TimeUnit.SECONDS);
        onMain(() -> {
            app.notifyRecordsChanged();
            return null;
        });
        awaitRecordPage(1, 0, 0);
        onMain(() -> {
            assertTrue(resumed(RecordsActivity.class).findViewById(R.id.records_empty).isShown());
            assertFalse(resumed(RecordsActivity.class).findViewById(R.id.records_load_more).isShown());
            return null;
        });
    }

    private static boolean recyclerIdle(BaseMorningActivity page) {
        try {
            java.lang.reflect.Field loading = page.getClass().getDeclaredField("pageLoading");
            loading.setAccessible(true);
            if (loading.getBoolean(page)) return false;
            try {
                java.lang.reflect.Field submitting = page.getClass().getDeclaredField("submittingRows");
                submitting.setAccessible(true);
                return !submitting.getBoolean(page);
            } catch (NoSuchFieldException ignored) {
                return true;
            }
        } catch (ReflectiveOperationException invalid) {
            throw new AssertionError(invalid);
        }
    }

    private <T extends BaseMorningActivity> void positionRecycler(Class<T> type, int listId, int position, int offset) {
        onMain(() -> {
            RecyclerListTestHelper.scroll(resumed(type).findViewById(listId), position, offset);
            return null;
        });
        await(() -> onMain(() -> {
            T page = resumed(type);
            RecyclerView list = page == null ? null : page.findViewById(listId);
            return list != null && RecyclerListTestHelper.first(list) == position
                    && !list.isLayoutRequested() && RecyclerListTestHelper.row(list, position) != null;
        }), "指定业务行应滚入视口：" + position);
    }

    private <T extends BaseMorningActivity> int recyclerOffset(Class<T> type, int listId) {
        return onMain(() -> {
            RecyclerView list = resumed(type).findViewById(listId);
            View first = RecyclerListTestHelper.row(list, RecyclerListTestHelper.first(list));
            return ((LinearLayoutManager) list.getLayoutManager()).getDecoratedTop(first) - list.getPaddingTop();
        });
    }

    private <T extends BaseMorningActivity> void awaitRecyclerAnchor(Class<T> type, int listId, String id, int offset) {
        await(() -> onMain(() -> {
            T page = resumed(type);
            RecyclerView list = page == null ? null : page.findViewById(listId);
            if (list == null || !recyclerIdle(page) || list.isLayoutRequested()) return false;
            int position = RecyclerListTestHelper.first(list);
            View first = RecyclerListTestHelper.row(list, position);
            return first != null && id.equals(RecyclerListTestHelper.item(list, position).optString("id"))
                    && ((LinearLayoutManager) list.getLayoutManager()).getDecoratedTop(first) - list.getPaddingTop() == offset;
        }), "刷新、返回或重建后应恢复业务锚点及偏移：" + id);
    }

    private void awaitStaffPage(int page, int total, int count) {
        awaitListPage(StaffActivity.class, R.id.staff_list, R.id.staff_load_more, "staffData", page, total, count);
    }

    private void awaitRecordPage(int page, int total, int count) {
        awaitListPage(RecordsActivity.class, R.id.records_list, R.id.records_load_more, "recordData", page, total, count);
    }

    private <T extends BaseMorningActivity> void awaitListPage(Class<T> type, int listId, int footerId,
                                                              String dataField, int page, int total, int count) {
        await(() -> onMain(() -> {
            T activity = resumed(type);
            if (activity == null || !recyclerIdle(activity)) return false;
            RecyclerView list = activity.findViewById(listId);
            if (list == null || !list.isEnabled() || list.isLayoutRequested()
                    || RecyclerListTestHelper.count(list) != count || count > 0 && list.getChildCount() == 0)
                return false;
            // 页码输入栏已移除，检查页面已发布的真实查询结果和累计列表。
            java.lang.reflect.Field field = type.getDeclaredField(dataField);
            field.setAccessible(true);
            AppStore.DataPage data = (AppStore.DataPage) field.get(activity);
            if (data == null || data.page != page || data.total != total) return false;
            assertEquals(24, data.pageSize);
            assertEquals(Math.max(1, (total + 23) / 24), data.totalPages);
            View footer = activity.findViewById(footerId);
            assertEquals(page < data.totalPages, footer.isShown());
            if (page < data.totalPages) assertTrue(footer.isEnabled());
            boolean staff = activity instanceof StaffActivity;
            int filter = activity.<Spinner>findViewById(staff ? R.id.staff_enabled_filter : R.id.records_filter)
                    .getSelectedItemPosition();
            for (int i = 0; filter > 0 && i < count; i++) {
                JSONObject row = RecyclerListTestHelper.item(list, i);
                if (staff) assertEquals(filter == 1, row.optBoolean("enabled", true));
                else assertEquals(filter == 1 ? 1 : 0, row.optInt("status", -1));
            }
            return true;
        }), type.getSimpleName() + " 未收敛至第 " + page + " 页，已加载 " + count + "，总数 " + total);
    }

    private static JSONObject personAt(StaffActivity page, int position) {
        return (JSONObject) RecyclerListTestHelper.item(((RecyclerView) page.findViewById(R.id.staff_list)), position);
    }

    private void selectRecordFilter(int position) {
        onMain(() -> {
            ((Spinner) resumed(RecordsActivity.class).findViewById(R.id.records_filter)).setSelection(position);
            return null;
        });
    }

    private <T extends BaseMorningActivity> void click(Class<T> type, int id) {
        onMain(() -> {
            assertTrue(resumed(type).findViewById(id).isShown());
            assertTrue(resumed(type).findViewById(id).isEnabled());
            assertTrue(resumed(type).findViewById(id).performClick());
            return null;
        });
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

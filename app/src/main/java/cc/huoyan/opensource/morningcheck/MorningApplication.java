package cc.huoyan.opensource.morningcheck;

import android.app.ActivityManager;
import android.os.Build;
import android.os.Process;
import android.text.TextUtils;

import androidx.core.os.UserManagerCompat;

import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cc.huoyan.opensource.morningcheck.data.AppStore;
import cc.huoyan.opensource.morningcheck.domain.FaceOperations;
import cc.huoyan.opensource.morningcheck.hardware.LightConfig;
import cc.huoyan.opensource.morningcheck.login.ShopLoginCoordinator;
import cc.huoyan.opensource.morningcheck.sdk.MorningSdkSession;
import cc.huoyan.opensource.morningcheck.sdk.MorningSdkSettings;

/**
 * 进程内共用存储队列和页面数据变更通知。
 */
public final class MorningApplication extends android.app.Application {
    AppStore store;
    final ExecutorService io = Executors.newSingleThreadExecutor(r -> new Thread(r, "晨检-业务存储"));
    // 云端慢请求不能占用本地保存队列，否则下一位已完成的晨检迟迟不能落盘。
    final ExecutorService networkIo = Executors.newSingleThreadExecutor(r -> new Thread(r, "晨检-业务网络"));
    final FaceOperations faceOperations = new FaceOperations();
    private final Set<Runnable> staffChangeListeners = new HashSet<>();
    private final Set<Runnable> recordChangeListeners = new HashSet<>();
    private ShopLoginCoordinator shopLogin;
    private MorningSdkSession sdkSession;

    // 主线程通知前台员工页；学习页退出后到达的回执也必须及时刷新列表。
    void addStaffChangeListener(Runnable listener) {
        staffChangeListeners.add(listener);
    }

    void removeStaffChangeListener(Runnable listener) {
        staffChangeListeners.remove(listener);
    }

    void notifyStaffChanged() {
        for (Runnable listener : new ArrayList<>(staffChangeListeners)) listener.run();
    }

    // 写入归进程所有；原结果页退出后，前台列表仍需按自己的筛选条件刷新。
    void addRecordChangeListener(Runnable listener) {
        recordChangeListeners.add(listener);
    }

    void removeRecordChangeListener(Runnable listener) {
        recordChangeListeners.remove(listener);
    }

    void notifyRecordsChanged() {
        for (Runnable listener : new ArrayList<>(recordChangeListeners)) listener.run();
    }

    /**
     * 所有页面与门店登录复用同一通道，切页不重跑 SDK 初始化。
     */
    public synchronized MorningSdkSession sdkSession() {
        if (sdkSession == null) sdkSession = new MorningSdkSession(this);
        return sdkSession;
    }

    /**
     * 已提交的门店绑定随进程收尾，页面退出只解除界面观察。
     */
    public synchronized ShopLoginCoordinator shopLogin() {
        if (shopLogin == null) shopLogin = new ShopLoginCoordinator(this);
        return shopLogin;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // USB 授权由系统按应用 UID 发放。接入进程不读业务数据，也不重复连接 SDK 或恢复上传。
        if (isUsbAttachProcess()) return;

        LightConfig.restoreDefaultCommandsOnce(getSharedPreferences("device", MODE_PRIVATE));
        store = new AppStore(this);
        // 连接与幂等初始化由客户端已有后台队列执行，进程启动后即可复用，不等待首个业务页。
        try {
            sdkSession().connect(MorningSdkSettings.read(getSharedPreferences("device", MODE_PRIVATE)));
        } catch (IllegalArgumentException invalid) {
            sdkSession().configurationError("SDK 连接配置无效");
            android.util.Log.w("晨检SDK", "启动预连接配置无效");
        }
        // 只在进程启动时恢复中断状态，页面切换不能把仍在上传的记录误判为中断。
        io.execute(() -> {
            try {
                store.seedTestStaffIfUnused();
            } catch (Exception error) {
                android.util.Log.e("晨检存储", "初始化测试员工失败", error);
            }
            try {
                store.recoverInterruptedUploads();
            } catch (Exception error) {
                android.util.Log.e("晨检存储", "恢复上传状态失败", error);
            }
        });
    }

    private boolean isUsbAttachProcess() {
        String attachProcess = getPackageName() + ":usb_attach";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return attachProcess.equals(getProcessName());
        }
        // 旧版 Android 没有公开的 getProcessName，解锁前只有 USB 入口可启动。
        if (!UserManagerCompat.isUserUnlocked(this)) return true;
        try {
            ActivityManager manager = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            List<ActivityManager.RunningAppProcessInfo> processes =
                    manager == null ? null : manager.getRunningAppProcesses();
            if (processes != null) {
                int pid = Process.myPid();
                for (ActivityManager.RunningAppProcessInfo process : processes) {
                    if (process.pid == pid && !TextUtils.isEmpty(process.processName)) {
                        return attachProcess.equals(process.processName);
                    }
                }
            }
        } catch (SecurityException ignored) {
            // 部分旧固件限制进程列表，继续核对当前进程。
        }
        // 只读自身进程名及结尾的空字符，避免按进程名前缀误判。
        try (BufferedInputStream input = new BufferedInputStream(
                new FileInputStream("/proc/self/cmdline"), attachProcess.length() + 1)) {
            for (int i = 0; i < attachProcess.length(); i++) {
                if (input.read() != attachProcess.charAt(i)) return false;
            }
            return input.read() == 0;
        } catch (IOException | SecurityException unavailable) {
            // 无法确定进程时仍需保证旧设备上的主应用能正常启动。
            return false;
        }
    }
}

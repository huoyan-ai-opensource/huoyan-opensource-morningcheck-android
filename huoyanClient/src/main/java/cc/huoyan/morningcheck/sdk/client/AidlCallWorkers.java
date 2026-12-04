package cc.huoyan.morningcheck.sdk.client;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 更新查询可能等待网络与翻译，不能与即时状态读取或设备动作共用工作线程。
 */
final class AidlCallWorkers implements AutoCloseable {
    private final ThreadPoolExecutor actions = worker("晨检-AIDL-调用");
    private final ThreadPoolExecutor queries = worker("晨检-AIDL-状态");
    private final ThreadPoolExecutor updates = worker("晨检-AIDL-更新");

    private static ThreadPoolExecutor worker(String name) {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(8), task -> new Thread(task, name));
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    void execute(String command, Runnable action) {
        if ("checkAppUpdate".equals(command)) updates.execute(action);
        else if ("getStatus".equals(command) || "getCapabilities".equals(command)
                || "get_class_table".equals(command) || "getCertInfo".equals(command)
                || "getDownloadProgress".equals(command)) queries.execute(action);
        else actions.execute(action);
    }

    @Override
    public void close() {
        // 调用方已关闭请求提交门和回调。写操作依旧安全收尾，只读更新可撤销排队并中断等待。
        actions.shutdown();
        queries.shutdown();
        updates.shutdownNow();
    }
}

package cc.huoyan.morningcheck.sdk.client;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * 真工作线程验证慢更新的隔离、过载拒绝与销毁，不依赖 Android Binder 或真实网络。
 */
public class AidlCallWorkersTest {
    @Test
    public void stalledUpdatesDoNotDelayStatusCertificateProgressOrActions() throws Exception {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        try (AidlCallWorkers workers = new AidlCallWorkers()) {
            workers.execute("checkAppUpdate", () -> {
                started.countDown();
                await(release);
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));
            for (int i = 0; i < 8; i++) workers.execute("checkAppUpdate", () -> { });
            assertThrows(RejectedExecutionException.class,
                    () -> workers.execute("checkAppUpdate", () -> fail("过载任务不得运行")));
            CountDownLatch reads = new CountDownLatch(3), action = new CountDownLatch(1);
            workers.execute("getStatus", reads::countDown);
            workers.execute("getCertInfo", reads::countDown);
            workers.execute("getDownloadProgress", reads::countDown);
            workers.execute("identify", action::countDown);
            assertTrue("慢更新不能阻塞状态、证书与下载进度", reads.await(2, TimeUnit.SECONDS));
            assertTrue("慢更新不能阻塞设备动作", action.await(2, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
    }

    @Test
    public void destructionInterruptsCurrentReadDropsQueuedReadsAndRejectsNewWork() throws Exception {
        AidlCallWorkers workers = new AidlCallWorkers();
        CountDownLatch started = new CountDownLatch(1), stopped = new CountDownLatch(1);
        AtomicInteger queuedCalls = new AtomicInteger();
        try {
            workers.execute("checkAppUpdate", () -> {
                started.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException stoppedRead) {
                    Thread.currentThread().interrupt();
                    stopped.countDown();
                }
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));
            workers.execute("checkAppUpdate", queuedCalls::incrementAndGet);
            workers.close();
            assertTrue("销毁必须中断正在等待的只读调用", stopped.await(2, TimeUnit.SECONDS));
            assertEquals("排队更新不得在销毁后执行", 0, queuedCalls.get());
            for (String command : new String[]{"checkAppUpdate", "getStatus", "identify"})
                assertThrows(RejectedExecutionException.class,
                        () -> workers.execute(command, () -> fail("销毁后不得接受任务")));
        } finally {
            workers.close();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
        }
    }
}

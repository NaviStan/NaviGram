package navigram.storage;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Dedicated background executors for NaviGram v6.0 so zero network, JSON, crypto, or SQLite
 * work runs on the Android main thread.
 */
public final class NaviExecutors {

    private static ThreadFactory daemonFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger(1);
        return r -> {
            Thread t = new Thread(r, prefix + "-" + counter.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
    }

    public static final ExecutorService IO_EXECUTOR =
            Executors.newFixedThreadPool(4, daemonFactory("navi-io"));

    public static final ExecutorService DB_EXECUTOR =
            Executors.newSingleThreadExecutor(daemonFactory("navi-db"));

    public static final ScheduledExecutorService TIMER_EXECUTOR =
            Executors.newSingleThreadScheduledExecutor(daemonFactory("navi-timer"));

    private static volatile Handler mainHandler;

    private NaviExecutors() {
    }

    public static boolean isMainThread() {
        try {
            Looper main = Looper.getMainLooper();
            return main != null && Looper.myLooper() == main;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void postToMain(Runnable r) {
        if (r == null) {
            return;
        }
        try {
            Looper main = Looper.getMainLooper();
            if (main == null) {
                r.run();
                return;
            }
            if (mainHandler == null) {
                synchronized (NaviExecutors.class) {
                    if (mainHandler == null) {
                        mainHandler = new Handler(main);
                    }
                }
            }
            if (Looper.myLooper() == main) {
                r.run();
            } else {
                mainHandler.post(r);
            }
        } catch (Throwable ignored) {
            r.run();
        }
    }
}

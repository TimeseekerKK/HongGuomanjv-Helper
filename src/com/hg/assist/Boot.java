package com.hg.assist;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Process bootstrap: application context, foreground tracking, worker and scanner loop. */
final class Boot {
    static volatile ClassLoader cl;
    static volatile Context app;
    static volatile boolean lifecycleHooked;
    static volatile boolean fallbackForeground;
    static volatile boolean foreground;
    static Handler mainHandler = new Handler(Looper.getMainLooper());
    static ScheduledExecutorService worker;
    static volatile boolean loopStarted;
    static volatile boolean started;
    static String processName = "";

    private Boot() {
    }

    static synchronized void start(ClassLoader classLoader, String process) {
        if (started) return;
        started = true;
        cl = classLoader;
        processName = process;
        worker = Executors.newScheduledThreadPool(2, new ThreadFactory() {
            private final AtomicInteger n = new AtomicInteger();

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "HgAssist-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            }
        });
        worker.execute(() -> {
            app = currentApplication();
            for (int i = 0; app == null && i < 40; i++) {
                try {
                    Thread.sleep(250, 0);
                } catch (InterruptedException ignored) {
                    break;
                }
                app = currentApplication();
            }
            if (app != null) {
                Log2.setContext(app);
                registerLifecycle(app);
                Log2.i("BOOT app=" + app.getPackageName() + " cl=" + cl
                        + " log=" + (Log2.publicLogEnabled() ? Log2.sharedPath() : "private-only"));
            } else {
                Log2.w("BOOT application context unavailable");
            }
        });
    }

    static Context currentApplication() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object appObj = at.getMethod("currentApplication").invoke(null);
            if (appObj instanceof Context) return (Context) appObj;
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            if (thread != null) {
                Object app2 = at.getMethod("getApplication").invoke(thread);
                if (app2 instanceof Context) return (Context) app2;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void registerLifecycle(Context context) {
        if (lifecycleHooked) return;
        try {
            Class<?> cb = Class.forName("android.app.Application$ActivityLifecycleCallbacks");
            InvocationHandler handler = (proxy, method, args) -> {
                switch (method.getName()) {
                    case "onActivityResumed":
                        foreground = true;
                        ensureLoop();
                        break;
                    case "onActivityPaused":
                        foreground = false;
                        break;
                    default:
                        break;
                }
                return null;
            };
            Object proxy = Proxy.newProxyInstance(context.getClassLoader(), new Class<?>[]{cb}, handler);
            Method reg = context.getClass().getMethod("registerActivityLifecycleCallbacks", cb);
            reg.invoke(context, proxy);
            lifecycleHooked = true;
            Log2.i("BOOT lifecycle registered");
            // The app may already be resumed when the module is injected.
            if (currentResumedActivity() != null) {
                foreground = true;
                ensureLoop();
            }
        } catch (Throwable t) {
            lifecycleHooked = false;
            fallbackForeground = true;
            Log2.e("BOOT lifecycle register failed; use fallback foreground", t);
            ensureLoop();
        }
    }

    private static Object currentResumedActivity() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            if (thread == null) return null;
            Method getTop = null;
            for (Method m : at.getDeclaredMethods()) {
                if (m.getName().equals("currentActivityThread") || m.getParameterCount() != 0) continue;
                if (m.getReturnType().getName().equals("android.app.Activity")) {
                    getTop = m;
                    break;
                }
            }
            if (getTop != null) return getTop.invoke(thread);
        } catch (Throwable ignored) {
        }
        return null;
    }

    static synchronized void ensureLoop() {
        if (loopStarted) return;
        loopStarted = true;
        if (worker == null) return;
        worker.scheduleWithFixedDelay(() -> {
            try {
                if (isForeground()) Scanner.scan("timer");
            } catch (Throwable t) {
                Log2.e("SCAN loop", t);
            }
        }, 12, 65, TimeUnit.SECONDS);
        try {
            ReadingSegments.ensureLoop();
        } catch (Throwable t) {
            Log2.e("SEG loop", t);
        }
        Log2.i("BOOT scan loop scheduled");
    }

    static boolean isForeground() {
        return fallbackForeground || foreground;
    }

    static void post(Runnable r, long delayMs) {
        if (worker == null) return;
        worker.schedule(() -> {
            try {
                r.run();
            } catch (Throwable t) {
                Log2.e("WORKER task", t);
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    static void main(Runnable r, long delayMs) {
        mainHandler.postDelayed(() -> {
            try {
                r.run();
            } catch (Throwable t) {
                Log2.e("MAIN task", t);
            }
        }, delayMs);
    }
}

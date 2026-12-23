package com.hg.assist;

import android.os.Looper;

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;

/**
 * Walks the legacy "听读赚金币" task list one node at a time. The app shows these
 * tasks in the gold-coin dialog and normally waits for the user to tap each node.
 * We only raise the local ReadingCache far enough for the next node, claim that one
 * node through the app's own reward request, then move on after the server accepts.
 */
final class ReadingSegments {
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static final AtomicBoolean LOOP = new AtomicBoolean(false);
    private static final AtomicLong NEXT_AT = new AtomicLong(0L);
    private static final AtomicInteger LIST_FAILS = new AtomicInteger();
    private static final ConcurrentHashMap<String, Long> CLAIMED = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Integer> FAILS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> TASK_LOG = new ConcurrentHashMap<>();
    private static volatile String day = "";
    private static volatile String lastNotice = "";
    private static volatile long lastNoticeAt;

    private static final long DEFAULT_PAUSE_MS = 1500L;
    private static final long DEFAULT_EMPTY_MS = 60_000L;
    private static final long DEFAULT_LIST_ERROR_MS = 15_000L;

    private ReadingSegments() {
    }

    static boolean enabled() {
        return Config.bool("read_segment_claim", true);
    }

    static void ensureLoop() {
        if (Boot.worker == null) return;
        if (!LOOP.compareAndSet(false, true)) return;
        Boot.worker.scheduleWithFixedDelay(() -> {
            try {
                if (Boot.isForeground()) kick("timer");
            } catch (Throwable t) {
                Log2.e("SEG timer", t);
            }
        }, 8, 4, TimeUnit.SECONDS);
        Log2.i("SEG loop scheduled");
    }

    /** Entry point; serializes all work and never overlaps two claims. */
    static void kick(String reason) {
        if (!enabled() || !Boot.isForeground()) return;
        if (System.currentTimeMillis() < NEXT_AT.get()) return;
        if (!BUSY.compareAndSet(false, true)) return;
        runOnMain(() -> start(reason));
    }

    private static void start(String reason) {
        try {
            ClassLoader cl = Boot.cl;
            if (cl == null) {
                release(5_000L);
                return;
            }
            Object manager = ReadingBoost.manager(cl);
            Object cache = ReadingBoost.cache(manager);
            ensureDay();
            Object single = Ref.call(manager, "GQQ6qq", new Class<?>[0]);
            Rx.subscribeSingle(cl, single, "seg-list",
                    list -> runOnMain(() -> handleList(cl, manager, cache, list)),
                    error -> runOnMain(() -> onListError(cl, manager, error)));
        } catch (Throwable t) {
            Log2.e("SEG list request failed", t);
            release(listErrorDelay());
        }
    }

    private static void onListError(ClassLoader cl, Object manager, Throwable error) {
        int code = errorCode(error);
        Log2.w("SEG list error code=" + code + " error=" + error);
        try {
            Ref.call(manager, "updateTaskListAsync", new Class<?>[0]);
        } catch (Throwable ignored) {
        }
        release(listErrorDelay());
    }

    private static void handleList(ClassLoader cl, Object manager, Object cache, Object value) {
        try {
            if (!(value instanceof List)) {
                Log2.w("SEG list is not a List: " + value);
                release(listErrorDelay());
                return;
            }
            List<?> tasks = (List<?>) value;
            LIST_FAILS.set(0);
            if (tasks.isEmpty()) {
                notice("SEG list empty");
                try {
                    Ref.call(manager, "updateTaskListAsync", new Class<?>[0]);
                } catch (Throwable ignored) {
                }
                release(30_000L);
                return;
            }

            Object next = null;
            for (Object task : tasks) {
                if (task == null) continue;
                TaskInfo info = inspect(task);
                String signature = info.signature();
                String old = TASK_LOG.put(info.id, signature);
                if (!signature.equals(old)) {
                    Log2.i("SEG task " + signature);
                }
                if (info.completed || info.notInGoldBox) continue;
                if (isClaimed(info)) continue;
                next = task;
                break;
            }

            if (next == null) {
                notice("SEG all done tasks=" + tasks.size());
                try {
                    Ref.call(manager, "updateTaskListAsync", new Class<?>[0]);
                } catch (Throwable ignored) {
                }
                release(DEFAULT_EMPTY_MS);
                return;
            }

            TaskInfo info = inspect(next);
            long current = effectiveMs(manager, cache, next);
            long target = info.safeSeconds > 0L ? info.safeSeconds * 1000L : 0L;
            long max = Config.lng("read_segment_max_ms", 0L);
            if (max > 0L && target > max && current < target) {
                Log2.i("SEG cap reached key=" + info.key + " target=" + target + " cap=" + max);
                release(DEFAULT_EMPTY_MS);
                return;
            }

            if (current < target) {
                long margin = Config.lng("read_segment_margin_ms", 1000L);
                if (margin < 200L) margin = 200L;
                if (margin > 5_000L) margin = 5_000L;
                long delta = target - current + margin;
                if (delta > 24L * 60L * 60L * 1000L) {
                    Log2.w("SEG invalid delta key=" + info.key + " delta=" + delta);
                    release(DEFAULT_EMPTY_MS);
                    return;
                }
                try {
                    ReadingBoost.addDuration(cache, info.reading, delta);
                    ReadingBoost.save(cl, manager, cache);
                    long after = effectiveMs(manager, cache, next);
                    Log2.i("SEG advance key=" + info.key + " type=" + info.type
                            + " read=" + info.reading + " current=" + current
                            + " target=" + target + " after=" + after);
                    ReadingBoost.refresh(cl, "time_change");
                    release(readPauseDelay());
                } catch (Throwable t) {
                    Log2.e("SEG advance failed key=" + info.key, t);
                    release(listErrorDelay());
                }
                return;
            }

            if (info.mustAdFirst) {
                notice("SEG blocked ad key=" + info.key);
                release(30_000L);
                return;
            }

            claim(cl, manager, cache, next, info);
        } catch (Throwable t) {
            Log2.e("SEG handle list failed", t);
            release(listErrorDelay());
        }
    }

    private static void claim(ClassLoader cl, Object manager, Object cache, Object task, TaskInfo info) {
        try {
            Object single = Ref.call(manager, "qQ6gg9",
                    new Class<?>[]{task.getClass(), Map.class, boolean.class},
                    task, new HashMap<String, Integer>(), false);
            if (single == null) {
                Log2.w("SEG claim single is null key=" + info.key);
                release(listErrorDelay());
                return;
            }
            Log2.i("SEG claim key=" + info.key + " coin=" + info.coin);
            Rx.subscribeSingle(cl, single, "seg-claim",
                    result -> runOnMain(() -> onClaimSuccess(cl, manager, task, info, result)),
                    error -> runOnMain(() -> onClaimError(cl, manager, info, error)));
        } catch (Throwable t) {
            Log2.e("SEG claim failed key=" + info.key, t);
            release(claimBackoff(info));
        }
    }

    private static void onClaimSuccess(ClassLoader cl, Object manager, Object task,
                                       TaskInfo info, Object result) {
        try {
            long amount = resultAmount(result);
            if (amount <= 0L) {
                try {
                    Object data = Ref.get(result, "data");
                    amount = resultAmount(data);
                } catch (Throwable ignored) {
                }
            }
            Log2.i("SEG claim ok key=" + info.key + " amount=" + amount
                    + (Config.bool("log_verbose", false) ? " data=" + shortText(result, 500) : ""));
            markClaimed(info);
            FAILS.remove(info.id);
            try {
                Ref.call(task, "setCompleted", new Class<?>[]{boolean.class}, true);
            } catch (Throwable ignored) {
            }
            try {
                Ref.call(manager, "updateTaskListAsync", new Class<?>[0]);
            } catch (Throwable retired) {
                Log2.w("SEG list refresh failed: " + retired);
            }
            ReadingBoost.refresh(cl, "time_change");
            Scanner.refreshGoldPage("read_claim");
            release(readPauseDelay());
        } catch (Throwable t) {
            Log2.e("SEG claim success handler failed key=" + info.key, t);
            release(listErrorDelay());
        }
    }

    private static void onClaimError(ClassLoader cl, Object manager, TaskInfo info, Throwable error) {
        try {
            int code = errorCode(error);
            Log2.w("SEG claim error key=" + info.key + " code=" + code + " error=" + error);
            try {
                Ref.call(manager, "updateTaskListAsync", new Class<?>[0]);
            } catch (Throwable ignored) {
            }
            if (code == 10006) {
                Log2.i("SEG claim already received key=" + info.key);
                markClaimed(info);
                release(readPauseDelay());
                return;
            }
            release(claimBackoff(info));
        } catch (Throwable t) {
            Log2.e("SEG claim error handler failed key=" + info.key, t);
            release(listErrorDelay());
        }
    }

    private static void markClaimed(TaskInfo info) {
        CLAIMED.put(info.id, System.currentTimeMillis());
    }

    private static boolean isClaimed(TaskInfo info) {
        return CLAIMED.containsKey(info.id);
    }

    private static long claimBackoff(TaskInfo info) {
        int n = FAILS.merge(info.id, 1, Integer::sum);
        long max = Config.lng("read_claim_retry_max_ms", 60_000L);
        if (max < 5_000L) max = 5_000L;
        long delay = 5_000L * Math.min(n, 6);
        return Math.min(max, delay);
    }

    private static long listErrorDelay() {
        int n = LIST_FAILS.incrementAndGet();
        long max = Config.lng("read_claim_retry_max_ms", 60_000L);
        if (max < 5_000L) max = 5_000L;
        return Math.min(max, DEFAULT_LIST_ERROR_MS * Math.min(n, 4));
    }

    private static long readPauseDelay() {
        long pause = Config.lng("read_claim_pause_ms", DEFAULT_PAUSE_MS);
        if (pause < 500L) pause = 500L;
        if (pause > 10_000L) pause = 10_000L;
        return pause;
    }

    private static long effectiveMs(Object manager, Object cache, Object task) {
        try {
            Object value = Ref.call(manager, "qqG",
                    new Class<?>[]{cache.getClass(), task.getClass()}, cache, task);
            if (value instanceof Number) return ((Number) value).longValue();
        } catch (Throwable t) {
            Log2.w("SEG time lookup failed: " + t);
        }
        try {
            Object value = Ref.call(manager, "GQ", new Class<?>[0]);
            if (value instanceof Number) return ((Number) value).longValue();
        } catch (Throwable ignored) {
        }
        return Ref.lng(cache, "readingTime");
    }

    private static TaskInfo inspect(Object task) {
        TaskInfo info = new TaskInfo();
        info.key = callString(task, "getKey");
        info.name = callString(task, "getName");
        info.taskId = callLong(task, "getTaskId");
        info.coin = callLong(task, "getCoinAmount");
        info.safeSeconds = callLong(task, "getSafeSeconds");
        if (info.safeSeconds <= 0L) info.safeSeconds = callLong(task, "getSeconds");
        info.type = (int) callLong(task, "getType");
        info.readType = callString(task, "getReadType");
        info.completed = callBool(task, "isCompleted");
        info.auto = callBool(task, "isAutoGetReward");
        info.mustAdFirst = callBool(task, "isMustAdFirst");
        info.notInGoldBox = callBool(task, "isNotInGoldBox");
        info.reading = info.type == 1
                || (containsIgnoreCase(info.readType, "read") && !containsIgnoreCase(info.readType, "listen"));
        info.id = (info.key.isEmpty() ? "id" : info.key) + "#" + info.taskId;
        return info;
    }

    static final class TaskInfo {
        String id;
        String key;
        String name;
        String readType;
        long taskId;
        long coin;
        long safeSeconds;
        int type;
        boolean completed;
        boolean auto;
        boolean mustAdFirst;
        boolean notInGoldBox;
        boolean reading;

        String signature() {
            return "id=" + id
                    + " name=" + (name == null ? "" : name)
                    + " type=" + type
                    + " readType=" + (readType == null ? "" : readType)
                    + " read=" + reading
                    + " safe=" + safeSeconds
                    + " coin=" + coin
                    + " completed=" + completed
                    + " auto=" + auto
                    + " adFirst=" + mustAdFirst
                    + " notInBox=" + notInGoldBox;
        }
    }

    private static void ensureDay() {
        String nowDay = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
        if (nowDay.equals(day)) return;
        day = nowDay;
        CLAIMED.clear();
        FAILS.clear();
        TASK_LOG.clear();
    }

    private static void notice(String text) {
        long now = System.currentTimeMillis();
        if (text.equals(lastNotice) && now - lastNoticeAt < 240_000L) return;
        lastNotice = text;
        lastNoticeAt = now;
        Log2.i(text);
    }

    private static void release(long delayMs) {
        long delay = Math.max(0L, delayMs);
        NEXT_AT.set(System.currentTimeMillis() + delay);
        BUSY.set(false);
    }

    private static void runOnMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                action.run();
            } catch (Throwable t) {
                Log2.e("SEG main action", t);
            }
        } else {
            Boot.main(action, 0L);
        }
    }

    private static Object call(Object target, String name, Class<?>[] args, Object... values) {
        try {
            return Ref.call(target, name, args, values);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String callString(Object target, String name) {
        Object value = call(target, name, new Class<?>[0]);
        return value == null ? "" : String.valueOf(value);
    }

    private static long callLong(Object target, String name) {
        Object value = call(target, name, new Class<?>[0]);
        return value instanceof Number ? ((Number) value).longValue() : 0L;
    }

    private static boolean callBool(Object target, String name) {
        Object value = call(target, name, new Class<?>[0]);
        return value instanceof Boolean && (Boolean) value;
    }

    static int errorCode(Throwable error) {
        Throwable t = error;
        while (t != null) {
            try {
                Method m = t.getClass().getMethod("getCode");
                Object value = m.invoke(t);
                if (value instanceof Number) return ((Number) value).intValue();
            } catch (Throwable ignored) {
            }
            t = t.getCause();
        }
        return -1;
    }

    private static boolean containsIgnoreCase(String value, String needle) {
        return value != null && value.toLowerCase(Locale.US).contains(needle);
    }

    private static String shortText(Object value, int max) {
        if (value == null) return "null";
        String s = String.valueOf(value);
        return s.length() <= max ? s : s.substring(0, max) + "...(len=" + s.length() + ")";
    }

    private static long resultAmount(Object value) {
        if (value instanceof Number) return ((Number) value).longValue();
        if (value instanceof JSONObject) return ((JSONObject) value).optLong("amount", 0L);
        return 0L;
    }
}

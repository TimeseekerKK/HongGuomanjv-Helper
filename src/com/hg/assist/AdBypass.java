package com.hg.assist;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Lets a manually opened reward ad finish naturally, then closes the ad container only
 * after the app has received its own reward/complete signal. Forcing closeFragment(true)
 * immediately after the first frame makes the ad SDK emit synthetic callbacks, but the
 * server rejects the reward (for example piggy_bank_save_coin returns 10003).
 */
final class AdBypass {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String AD_START_DESC =
            "(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
                    + "ILorg/json/JSONObject;Lg9Q6q6Q/QGQ6Q;)V";
    private static final long RESULT_WINDOW_MS = 30_000L;
    private static final long DEFAULT_SKIP_DELAY_MS = 2_500L;
    private static final AtomicLong AD_SEQ = new AtomicLong();
    private static final AtomicReference<AdState> CURRENT = new AtomicReference<>(null);
    private static final ConcurrentHashMap<String, Boolean> SKIP_SAFE = new ConcurrentHashMap<>();
    private static final AtomicReference<String> PENDING_TASK = new AtomicReference<>("");
    private static final AtomicLong AD_DONE_AT = new AtomicLong(0L);
    private static final AtomicBoolean KMP_RETRY_BUSY = new AtomicBoolean(false);
    private static final ThreadLocal<Boolean> RETRY_GUARD =
            new ThreadLocal<Boolean>() {
                @Override
                protected Boolean initialValue() {
                    return Boolean.FALSE;
                }
            };
    private static volatile boolean pendingNeedReward = true;
    private static volatile boolean lastSkippedNeedReward;
    private static volatile String lastSkippedTask = "";
    private static volatile long lastSkippedAt;

    private AdBypass() {
    }

    static void install(HgModule mod, ClassLoader cl) {
        installBridge(mod, cl);
        installLuckyManager(mod, cl);
        installLegacyService(mod, cl);
        installRewardLogs(mod, cl);
        installAdAutoClose(mod);
    }

    private static void installBridge(HgModule mod, ClassLoader cl) {
        mod.addHook(T.AD_BRIDGE, "q9ggQq6G",
                "(ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;ZLcom/dragon/read/polaris/model/IRewardAdCallback;Ljava/lang/Boolean;)V",
                chain -> {
                    String taskKey = String.valueOf(chain.getArg(1));
                    String adAlias = String.valueOf(chain.getArg(3));
                    String adFrom = String.valueOf(chain.getArg(4));
                    Object blockTaxCut = chain.getArg(5);
                    Object needRewardArg = chain.getArg(7);
                    int amount = chain.getArg(0) instanceof Number
                            ? ((Number) chain.getArg(0)).intValue() : 0;
                    boolean needReward = needRewardArg instanceof Boolean
                            ? (Boolean) needRewardArg
                            : amount != 0;
                    Log2.i("AD bridge q9ggQq6G taskKey=" + taskKey + " alias=" + adAlias
                            + " from=" + adFrom + " amount=" + amount
                            + " blockTaxCut=" + blockTaxCut + " needRewardArg=" + needRewardArg
                            + " needReward=" + needReward);
                    Object callback = chain.getArg(6);
                    if (taskKey.contains("piggy_bank_save_coin") && callback != null) {
                        Log2.i("AD piggy callback captured class="
                                + callback.getClass().getName());
                    }
                    return chain.proceed();
                });
        mod.addHook(T.AD_BRIDGE, "QGGQG",
                "(Ljava/lang/String;Lcom/dragon/read/polaris/model/IRewardAdCallback;)V",
                chain -> {
                    Log2.i("AD bridge QGGQG taskKey=" + chain.getArg(0));
                    return chain.proceed();
                });
        mod.addHook(T.AD_BRIDGE + "$g6Gg9GQ9$Q9G6", "onSuccess",
                "(Lorg/json/JSONObject;)V",
                chain -> {
                    Log2.i("AD reward success"
                            + (Config.bool("log_verbose", false)
                            ? " data=" + shortText(chain.getArg(0), 1500) : ""));
                    return chain.proceed();
                });
        mod.addHook(T.AD_BRIDGE + "$g6Gg9GQ9$Q9G6", "onFailed",
                "(ILjava/lang/String;)V",
                chain -> {
                    Log2.w("AD reward failed code=" + chain.getArg(0) + " msg=" + chain.getArg(1));
                    return chain.proceed();
                });
    }

    private static void installLuckyManager(HgModule mod, ClassLoader cl) {
        mod.addHook(T.LUCKY_AD_MANAGER, "startExcitingVideoAd", AD_START_DESC,
                chain -> {
                    String taskKey = String.valueOf(chain.getArg(3));
                    if ("null".equals(taskKey)) taskKey = "";
                    boolean needReward = true;
                    Object extra = chain.getArg(5);
                    if (extra instanceof JSONObject) {
                        needReward = ((JSONObject) extra).optBoolean("need_reward", true);
                    }
                    PENDING_TASK.set(taskKey);
                    pendingNeedReward = needReward;
                    lastSkippedTask = "";
                    lastSkippedAt = 0L;
                    AdState state = newState(taskKey, needReward);
                    Log2.i("AD manager startExcitingVideoAd taskKey=" + taskKey
                            + " adRit=" + chain.getArg(1) + " needReward=" + needReward
                            + " gen=" + state.gen + " skipSafe=" + skipSafe(taskKey));
                    return chain.proceed();
                });
    }

    private static void installLegacyService(HgModule mod, ClassLoader cl) {
        mod.addHook(T.TASK_SERVICE, "showRewardVideoAd",
                "(Ljava/lang/String;Lcom/dragon/read/polaris/model/IRewardAdCallback;)V",
                chain -> {
                    Log2.i("AD legacy showRewardVideoAd taskKey=" + chain.getArg(0));
                    return chain.proceed();
                });
    }

    private static void installRewardLogs(HgModule mod, ClassLoader cl) {
        // LuckyCat's own task/done reward calls (need_reward=true ads).
        mod.addHook(T.LUCKY_AD_MANAGER, "executePost",
                "(ILjava/lang/String;Lorg/json/JSONObject;)Ljava/lang/String;",
                chain -> {
                    String url = String.valueOf(chain.getArg(1));
                    boolean taskDone = url.contains("/task/done/");
                    if (taskDone) {
                        waitForRewardSettle("lucky", url);
                        Log2.i("AD award request url=" + withoutQuery(url)
                                + (Config.bool("log_verbose", false)
                                ? " body=" + shortText(chain.getArg(2), 800) : ""));
                    }
                    Object result = chain.proceed();
                    if (taskDone) {
                        result = retryBusyAdAward(chain.getThisObject(), url,
                                chain.getArg(2), chain.getArg(0), result);
                        if (Config.bool("log_verbose", false)) {
                            Log2.i("AD award response=" + shortText(result, 1600));
                        }
                        try {
                            JSONObject obj = new JSONObject(String.valueOf(result));
                            int errNo = obj.optInt("err_no", -1);
                            String tips = obj.optString("err_tips", "");
                            Log2.i("AD award parsed err_no=" + errNo + " tips=" + tips);
                            if (lastSkippedNeedReward && recentSkip()) {
                                noteSkipResult(lastSkippedTask, errNo == 0);
                            }
                        } catch (Throwable t) {
                            Log2.w("AD award response parse failed: " + t);
                            if (lastSkippedNeedReward && recentSkip()) {
                                noteSkipResult(lastSkippedTask, false);
                            }
                        }
                    }
                    return result;
                });

        // Raw KMP /task/done response (need_reward=false ads, e.g. piggy bank).
        mod.addHook(T.TASK_DONE_NETWORK_LAMBDA, "invokeSuspend",
                "(Ljava/lang/Object;)Ljava/lang/Object;",
                chain -> {
                    Object thisObj = chain.getThisObject();
                    String url = Ref.str(thisObj, "$url");
                    boolean taskDone = url.contains("/task/done/");
                    if (taskDone) waitForRewardSettle("task", url);
                    Object result = chain.proceed();
                    if (result == null
                            || result.getClass().getName().contains("CoroutineSingletons")) {
                        return result;
                    }
                    if (!taskDone) return result;
                    Object code = Ref.get(result, "Q9G6");
                    String msg = Ref.str(result, "g6Gg9GQ9");
                    Object data = Ref.get(result, "Gq9Gg6Qg");
                    Log2.i("TASK raw url=" + withoutQuery(url) + " code=" + code
                            + " msg=" + msg
                            + (Config.bool("log_verbose", false) ? " data=" + shortText(data, 800) : ""));
                    if (!lastSkippedNeedReward && recentSkip()) {
                        boolean ok = code instanceof Number && ((Number) code).intValue() == 0
                                && data != null;
                        noteSkipResult(lastSkippedTask, ok);
                    }
                    if (url.contains("/task/done/piggy_bank_save_coin")) {
                        int codeInt = code instanceof Number
                                ? ((Number) code).intValue() : -1;
                        if (codeInt == 0) {
                            Log2.i("AD piggy claim ok");
                        } else {
                            Log2.w("AD piggy claim failed code=" + codeInt);
                        }
                    }
                    try {
                        result = retryKmpNetworkRequest(thisObj, result, cl);
                    } catch (Throwable t) {
                        Log2.w("TASK retry error: " + t);
                    }
                    return result;
                });

        // Raw treasure-box response, so a null result is not left unexplained.
        mod.addAfterHook("com.dragon.read.ug.kmp.treasurebox.repository."
                        + "TreasureTaskDoneDataRepository$requestTreasureTaskDone$3$1",
                "invokeSuspend", "(Ljava/lang/Object;)Ljava/lang/Object;",
                (chain, result) -> {
                    if (result == null) {
                        Log2.w("TREASURE raw response=null");
                        return;
                    }
                    if (result.getClass().getName().contains("CoroutineSingletons")) return;
                    int code = Ref.integer(result, "Q9G6");
                    String msg = Ref.str(result, "g6Gg9GQ9");
                    Log2.i("TREASURE raw response code=" + code + " msg=" + msg
                            + (Config.bool("log_verbose", false) ? " data=" + shortText(Ref.get(result, "Gq9Gg6Qg"), 400) : ""));
                });

        if (Config.bool("log_verbose", false)) {
            // Human-readable per-task summary used by the existing piggy-bank path.
            mod.addAfterHook(T.TASK_DONE_DATA_LAMBDA, "invokeSuspend",
                    "(Ljava/lang/Object;)Ljava/lang/Object;",
                    (chain, result) -> {
                        if (result != null
                                && result.getClass().getName().contains("CoroutineSingletons")) return;
                        String key = Ref.str(chain.getThisObject(), "$taskKey");
                        Log2.i("TASK data key=" + key + " => " + shortText(result, 1600));
                    });
        }

        // Piggy-bank callback itself.
        mod.addAfterHook(T.PIGGY_CALLBACK, "onSuccess", "()V",
                (chain, result) -> Log2.i("AD piggy callback success"));
        mod.addAfterHook(T.PIGGY_CALLBACK, "onFailed", "(ILjava/lang/String;)V",
                (chain, result) -> Log2.w("AD piggy callback failed code="
                        + chain.getArg(0) + " msg=" + chain.getArg(1)));
    }

    private static void installAdAutoClose(HgModule mod) {
        // Actual ad-show event from the app's reward display service.
        mod.addAfterHook(T.REWARD_DISPLAY, "onAdShow",
                "(ZILjava/lang/Object;Ljava/lang/Object;)V",
                (chain, result) -> {
                    boolean multi = Boolean.TRUE.equals(chain.getArg(0));
                    AdState state = currentOrCreate("ad-show");
                    state.multi |= multi;
                    state.shown = true;
                    state.shownAt = System.currentTimeMillis();
                    Log2.i("AD shown gen=" + state.gen + " taskKey=" + state.taskKey
                            + " isMoreOne=" + multi + " position=" + chain.getArg(1)
                            + " needReward=" + state.needReward);
                    maybeScheduleForceClose(state);
                });
        mod.addAfterHook(T.REWARD_DISPLAY, "onRewardVerify",
                "(Ljava/lang/Object;Ljava/lang/Object;)V",
                (chain, result) -> {
                    AdState state = CURRENT.get();
                    if (state == null || state.closed) return;
                    if (state.closing.get()) {
                        Log2.i("AD reward-verified caused-by-close gen=" + state.gen);
                        return;
                    }
                    state.naturalVerify = true;
                    state.verifyAt = System.currentTimeMillis();
                    state.rewardOk = rewardOk(chain.getArg(0));
                    AD_DONE_AT.set(System.currentTimeMillis());
                    Log2.i("AD natural reward-verified gen=" + state.gen
                            + " taskKey=" + state.taskKey
                            + " ok=" + state.rewardOk
                            + " " + verifyInfo(chain.getArg(0)));
                    maybeScheduleSafeClose(state);
                });
        mod.addAfterHook(T.REWARD_DISPLAY, "onVideoComplete",
                "(ZLjava/lang/Object;)V",
                (chain, result) -> {
                    boolean multi = Boolean.TRUE.equals(chain.getArg(0));
                    AdState state = CURRENT.get();
                    if (state == null || state.closed) return;
                    if (state.closing.get()) {
                        Log2.i("AD video-complete caused-by-close gen=" + state.gen
                                + " isMoreOne=" + multi);
                        return;
                    }
                    state.multi |= multi;
                    state.naturalComplete = true;
                    state.completeAt = System.currentTimeMillis();
                    AD_DONE_AT.set(System.currentTimeMillis());
                    Log2.i("AD natural video-complete gen=" + state.gen
                            + " taskKey=" + state.taskKey + " isMoreOne=" + multi);
                    maybeScheduleSafeClose(state);
                });
        mod.addAfterHook(T.REWARD_DISPLAY, "onAdClose",
                "(ZLjava/lang/Object;)V",
                (chain, result) -> {
                    AdState state = CURRENT.get();
                    if (state != null) {
                        state.closed = true;
                        AD_DONE_AT.set(System.currentTimeMillis());
                        Log2.i("AD closed gen=" + state.gen + " taskKey=" + state.taskKey
                                + " isMoreOne=" + chain.getArg(0)
                                + " byUs=" + state.closing.get());
                    } else {
                        Log2.i("AD closed without state isMoreOne=" + chain.getArg(0));
                    }
                });

        mod.addAfterHook(T.EXCITING_FRAGMENT, "onResume", "()V", (chain, result) -> {
            Object fragment = chain.getThisObject();
            AdState state = currentOrCreate("fragment-resume");
            state.fragment = new WeakReference<>(fragment);
            Log2.i("AD fragment resumed gen=" + state.gen + " taskKey=" + state.taskKey
                    + " needReward=" + state.needReward
                    + " skipSafe=" + skipSafe(state.taskKey));
            maybeScheduleForceClose(state);
            maybeScheduleSafeClose(state);
        });

        // First-frame callback is a good place to accelerate playback. We never close
        // here; close only after the app's own completion/verification signals arrive.
        mod.addAfterHook(T.VIDEO_CONTROLLER, "qGqQq",
                "(Lcom/ss/ttvideoengine/TTVideoEngine;)V",
                (chain, result) -> {
                    AdState state = CURRENT.get();
                    if (state == null || state.closed) {
                        Log2.i("AD first-frame without state");
                        return;
                    }
                    if (state.speedSet) {
                        Log2.i("AD first-frame repeat gen=" + state.gen);
                        return;
                    }
                    state.speedSet = true;
                    float speed = Config.flt("ad_speed", 1.0f);
                    if (speed < 1.0f) speed = 1.0f;
                    if (speed > 4.0f) speed = 4.0f;
                    Object duration = null;
                    try {
                        duration = Ref.call(chain.getThisObject(), "getDuration", new Class<?>[0]);
                    } catch (Throwable ignored) {
                    }
                    Log2.i("AD first-frame gen=" + state.gen + " taskKey=" + state.taskKey
                            + " duration=" + duration + " speed=" + speed);
                    if (speed > 1.001f) {
                        try {
                            Method setSpeed = Ref.findMethod(chain.getThisObject().getClass(),
                                    "setSpeed", new Class<?>[]{float.class});
                            Ref.call(chain.getThisObject(), setSpeed, speed);
                            Log2.i("AD speed set gen=" + state.gen + " speed=" + speed);
                        } catch (Throwable t) {
                            Log2.w("AD speed failed gen=" + state.gen + ": " + t);
                        }
                    }
                });

        mod.addAfterHook(T.EXCITING_FRAGMENT, "onDestroy", "()V", (chain, result) -> {
            AdState state = CURRENT.get();
            if (state != null) {
                state.multi = false;
                Log2.i("AD fragment destroyed gen=" + state.gen);
            }
        });
    }

    private static AdState newState(String taskKey, boolean needReward) {
        AdState state = new AdState(AD_SEQ.incrementAndGet(), taskKey, needReward);
        CURRENT.set(state);
        return state;
    }

    private static AdState currentOrCreate(String why) {
        AdState state = CURRENT.get();
        if (state != null && !state.closed) return state;
        String taskKey = PENDING_TASK.get();
        if (taskKey == null) taskKey = "";
        state = newState(taskKey, pendingNeedReward);
        Log2.i("AD state created by " + why + " gen=" + state.gen + " taskKey=" + taskKey);
        return state;
    }

    private static void maybeScheduleForceClose(AdState state) {
        if (state == null || state.closed || state.closing.get()) return;
        if (!isForceMode()) return;
        if (!state.shown || state.fragment == null) return;
        if (state.multi) {
            Log2.i("AD force-close skipped multi gen=" + state.gen);
            return;
        }
        if (!skipAllowedEarly(state.taskKey)) {
            Log2.i("AD force-close disabled gen=" + state.gen + " taskKey=" + state.taskKey
                    + " skipSafe=false");
            return;
        }
        if (!state.forceScheduled.compareAndSet(false, true)) return;
        long delay = skipDelayMs();
        long age = state.shownAt > 0L ? System.currentTimeMillis() - state.shownAt : 0L;
        if (age > 0L) delay = Math.max(0L, delay - age);
        Log2.i("AD force-close armed gen=" + state.gen + " taskKey=" + state.taskKey
                + " delay=" + delay);
        MAIN.postDelayed(() -> {
            if (state.closed) return;
            if (!isForceMode()) return;
            closeAdFragment(state, "force");
        }, delay);
    }

    private static void maybeScheduleSafeClose(AdState state) {
        if (state == null || state.closed || state.closing.get()) return;
        if (isOffMode()) return;
        // A task that is proven unsafe for early close must still get the natural
        // verification-then-close behavior even if the global mode is force.
        if (isForceMode() && skipAllowedEarly(state.taskKey)) return;
        if (state.multi) {
            Log2.i("AD safe-close skipped multi gen=" + state.gen);
            return;
        }
        boolean requiresVerify = state.needReward
                || state.taskKey.contains("piggy_bank_save_coin");
        boolean ready = state.naturalVerify
                || (!requiresVerify && state.naturalComplete);
        if (!ready) {
            if (state.naturalComplete) {
                Log2.i("AD wait-verify gen=" + state.gen + " taskKey=" + state.taskKey);
            }
            return;
        }
        if (state.fragment == null) {
            Log2.i("AD verified waiting-for-fragment gen=" + state.gen);
            return;
        }
        if (!state.closeScheduled.compareAndSet(false, true)) return;
        long grace = Config.lng("ad_verify_grace_ms", 500L);
        if (grace < 0L) grace = 0L;
        if (grace > 5_000L) grace = 5_000L;
        Log2.i("AD close-after-verify armed gen=" + state.gen + " taskKey=" + state.taskKey
                + " verify=" + state.naturalVerify + " complete=" + state.naturalComplete
                + " grace=" + grace);
        MAIN.postDelayed(() -> {
            if (!state.closed) closeAdFragment(state, "after-verify");
        }, grace);
    }

    private static void closeAdFragment(AdState state, String reason) {
        if (state == null || state.closed) return;
        if (CURRENT.get() != state) {
            Log2.i("AD close stale gen=" + state.gen + " reason=" + reason);
            return;
        }
        if (!state.closing.compareAndSet(false, true)) return;
        if ("force".equals(reason) && !skipAllowedEarly(state.taskKey)) {
            state.closing.set(false);
            Log2.i("AD force-close disabled at fire gen=" + state.gen);
            return;
        }
        Object fragment = state.fragment == null ? null : state.fragment.get();
        if (fragment == null) {
            state.closing.set(false);
            Log2.w("AD close no fragment gen=" + state.gen + " reason=" + reason);
            return;
        }
        try {
            Method isAdded = Ref.findMethod(fragment.getClass(), "isAdded", new Class<?>[0]);
            if (!Boolean.TRUE.equals(Ref.call(fragment, isAdded))) {
                state.closing.set(false);
                Log2.i("AD close not-added gen=" + state.gen + " reason=" + reason);
                if (state.closeAttempts.incrementAndGet() < 5) {
                    MAIN.postDelayed(() -> {
                        if (!state.closed) closeAdFragment(state, reason);
                    }, 500L);
                } else {
                    Log2.w("AD close give-up gen=" + state.gen + " reason=" + reason);
                }
                return;
            }
            if (Ref.bool(fragment, "mReleased")) {
                state.closing.set(false);
                Log2.i("AD already released gen=" + state.gen);
                return;
            }
            if ("force".equals(reason)) {
                lastSkippedTask = state.taskKey;
                lastSkippedNeedReward = state.needReward;
                lastSkippedAt = System.currentTimeMillis();
            }
            Method close = Ref.findMethod(fragment.getClass(), "closeFragment",
                    new Class<?>[]{boolean.class});
            Ref.call(fragment, close, true);
            state.closed = true;
            AD_DONE_AT.set(System.currentTimeMillis());
            Log2.i("AD auto-closed reason=" + reason + " gen=" + state.gen
                    + " taskKey=" + state.taskKey + " needReward=" + state.needReward);
        } catch (Throwable t) {
            state.closing.set(false);
            if ("force".equals(reason)) lastSkippedAt = 0L;
            Log2.e("AD auto-close failed reason=" + reason + " gen=" + state.gen, t);
        }
    }

    private static boolean isForceMode() {
        String mode = Config.get("ad_skip", "safe");
        return "force".equalsIgnoreCase(mode) || "1".equals(mode)
                || "true".equalsIgnoreCase(mode);
    }

    private static boolean isOffMode() {
        String mode = Config.get("ad_skip", "safe");
        return "off".equalsIgnoreCase(mode) || "0".equals(mode)
                || "false".equalsIgnoreCase(mode);
    }

    private static boolean skipAllowedEarly(String taskKey) {
        if (!isForceMode()) return false;
        return skipSafe(taskKey);
    }

    private static boolean skipSafe(String taskKey) {
        if (taskKey == null || taskKey.isEmpty() || "null".equals(taskKey)) return true;
        // piggy_bank_save_coin was observed returning 10003 after an early close.
        if (taskKey.contains("piggy_bank_save_coin")) return false;
        Boolean value = SKIP_SAFE.get(taskKey);
        if (value == null) {
            SharedPreferences prefs = prefs();
            if (prefs != null) {
                value = prefs.getBoolean("skip_safe_" + taskKey, true);
            }
            if (value != null) SKIP_SAFE.put(taskKey, value);
        }
        return value == null || value;
    }

    private static void noteSkipResult(String taskKey, boolean safe) {
        if (taskKey == null || taskKey.isEmpty() || "null".equals(taskKey)) return;
        Boolean old = SKIP_SAFE.put(taskKey, safe);
        SharedPreferences prefs = prefs();
        if (prefs != null) {
            prefs.edit().putBoolean("skip_safe_" + taskKey, safe).apply();
        }
        if (old == null || old != safe) {
            Log2.i("AD skip-safe taskKey=" + taskKey + " -> " + safe);
        }
    }

    private static SharedPreferences prefs() {
        try {
            if (Boot.app == null) return null;
            return Boot.app.getSharedPreferences("hgassist_ad", Context.MODE_PRIVATE);
        } catch (Throwable t) {
            return null;
        }
    }

    private static long skipDelayMs() {
        long value = Config.lng("ad_skip_delay_ms", DEFAULT_SKIP_DELAY_MS);
        if (value < 300L) value = 300L;
        if (value > 30_000L) value = 30_000L;
        return value;
    }

    private static boolean recentSkip() {
        return lastSkippedAt > 0L
                && System.currentTimeMillis() - lastSkippedAt <= RESULT_WINDOW_MS;
    }

    private static String shortText(Object value, int max) {
        if (value == null) return "null";
        String s = String.valueOf(value);
        return s.length() <= max ? s : s.substring(0, max) + "...(len=" + s.length() + ")";
    }

    private static String withoutQuery(String url) {
        int q = url.indexOf('?');
        return q < 0 ? url : url.substring(0, q);
    }

    private static String verifyInfo(Object value) {
        if (value == null) return "verify=null";
        return "type=" + Ref.integer(value, "Q9G6")
                + " stage=" + Ref.integer(value, "g6Gg9GQ9")
                + " custom=" + Ref.integer(value, "Gq9Gg6Qg")
                + " source=" + Ref.get(value, "QGQ6Q")
                + " moreOne=" + Ref.bool(value, "q9Qgq9Qq")
                + " moreTime=" + Ref.integer(value, "qq");
    }

    private static boolean rewardOk(Object value) {
        if (value == null) return false;
        String source = String.valueOf(Ref.get(value, "QGQ6Q"));
        int custom = Ref.integer(value, "Gq9Gg6Qg");
        if ("CSJ".equals(source)) return custom != 0;
        if ("AT".equals(source)) {
            return custom == 1 || custom == 100 || custom == 101 || custom == 102;
        }
        return custom != 0;
    }

    /**
     * The server sometimes needs a moment to record the ad completion before the
     * app's own /task/done call is accepted. Block the request worker, never the
     * main thread, for the remainder of the settle window.
     */
    private static void waitForRewardSettle(String where, String url) {
        if (!needsSettle(url)) return;
        long settle = Config.lng("ad_reward_settle_ms", 3000L);
        if (settle <= 0L) return;
        if (settle > 15_000L) settle = 15_000L;
        long doneAt = AD_DONE_AT.get();
        long now = System.currentTimeMillis();
        if (doneAt <= 0L || now < doneAt) return;
        long wait = settle - (now - doneAt);
        if (wait <= 0L) return;
        Log2.i("AD settle wait where=" + where + " url=" + withoutQuery(url)
                + " wait=" + wait);
        try {
            Thread.sleep(wait);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean needsSettle(String url) {
        return url.contains("/task/done/excitation_ad_treasure_box")
                || url.contains("/task/done/piggy_bank_save_coin")
                || url.contains("/task/done/excitation_ad_piggy_bank_save_coin");
    }

    private static boolean isAdTaskUrl(String url) {
        return url.contains("/task/done/excitation_ad_")
                || url.contains("/task/done/sleep_ad");
    }

    /**
     * A real rewarded ad can still make the app's own task-award call return
     * 10003/10009. The ad has already been watched and verified at this point,
     * so retry the same signed request a couple of times. Only those two
     * transient errors are retried, never a successful award.
     */
    private static Object retryBusyAdAward(Object manager, String url, Object body,
                                           Object postCode, Object original) {
        if (RETRY_GUARD.get() || !isAdTaskUrl(url)) return original;
        int max = (int) Config.lng("ad_task_retry_max", 2L);
        if (max < 0) max = 0;
        if (max > 4) max = 4;
        if (max == 0) return original;
        Object current = original;
        RETRY_GUARD.set(Boolean.TRUE);
        try {
            for (int n = 1; n <= max; n++) {
                int err = parseErrNo(current);
                if (err != 10003 && err != 10009) break;
                long delay = Config.lng("ad_task_retry_delay_ms", 3000L);
                if (delay < 500L) delay = 500L;
                if (delay > 15_000L) delay = 15_000L;
                Log2.i("AD task retry wait n=" + n + " delay=" + delay
                        + " url=" + withoutQuery(url));
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                try {
                    int code = postCode instanceof Number
                            ? ((Number) postCode).intValue() : 20480;
                    Method m = Ref.findMethod(manager.getClass(), "executePost",
                            new Class<?>[]{int.class, String.class, JSONObject.class});
                    Object retry = Ref.call(manager, m, code, url, body);
                    Log2.i("AD task retry response n=" + n + " "
                            + (Config.bool("log_verbose", false) ? shortText(retry, 1200) : "err_no=" + parseErrNo(retry)));
                    current = retry;
                } catch (Throwable t) {
                    Log2.w("AD task retry failed: " + t);
                    break;
                }
            }
        } finally {
            RETRY_GUARD.set(Boolean.FALSE);
        }
        return current;
    }

    private static int parseErrNo(Object value) {
        if (value == null) return -1;
        try {
            return new JSONObject(String.valueOf(value)).optInt("err_no", -1);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static boolean retryableTaskUrl(String url) {
        return url.contains("/task/done/piggy_bank_save_coin")
                || url.contains("/task/done/excitation_ad_")
                || url.contains("/task/done/sleep_ad");
    }

    private static int responseCode(Object response) {
        if (response == null) return -1;
        Object code = Ref.get(response, "Q9G6");
        return code instanceof Number ? ((Number) code).intValue() : -1;
    }

    /**
     * The KMP task/done request is a SuspendLambda whose fields hold the exact URL,
     * headers, body and KmpNetworkManagerImpl. When the server answers 10003/10009,
     * create another lambda with the same fields and run it to completion here.
     * This sends the app's own request again and only returns a real success (code 0).
     * The original failure is returned if every retry still fails.
     */
    private static Object retryKmpNetworkRequest(Object lambda, Object original,
                                                 ClassLoader cl) {
        int code = responseCode(original);
        if (code != 10003 && code != 10009) return original;
        String url = Ref.str(lambda, "$url");
        if (!retryableTaskUrl(url)) return original;
        if (!KMP_RETRY_BUSY.compareAndSet(false, true)) return original;
        try {
            int max = (int) Config.lng("ad_task_retry_max", 2L);
            if (max < 0) max = 0;
            if (max > 4) max = 4;
            long delay = Config.lng("ad_task_retry_delay_ms", 3000L);
            if (delay < 500L) delay = 500L;
            if (delay > 15_000L) delay = 15_000L;
            for (int n = 1; n <= max; n++) {
                Log2.i("TASK retry wait n=" + n + " delay=" + delay
                        + " url=" + withoutQuery(url) + " code=" + code);
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                Object retry = runKmpLambda(lambda, cl, "TASK retry " + n);
                int retryCode = responseCode(retry);
                Log2.i("TASK retry response n=" + n + " code=" + retryCode
                        + " url=" + withoutQuery(url));
                if (retryCode == 0) return retry;
                code = retryCode;
            }
            return original;
        } finally {
            KMP_RETRY_BUSY.set(false);
        }
    }

    private static Object runKmpLambda(Object original, ClassLoader cl, String label) {
        try {
            Class<?> lambdaClass = original.getClass();
            Object url = Ref.get(original, "$url");
            Object queries = Ref.get(original, "$queries");
            Object headers = Ref.get(original, "$header");
            Object body = Ref.get(original, "$requestBody");
            Object requestContext = Ref.get(original, "$requestContext");
            Object manager = Ref.get(original, "this$0");
            Class<?> contCls = Ref.cls(cl, "kotlin.coroutines.Continuation");
            Constructor<?> ctor = null;
            for (Constructor<?> c : lambdaClass.getDeclaredConstructors()) {
                Class<?>[] p = c.getParameterTypes();
                if (p.length == 7 && p[6] == contCls) {
                    ctor = c;
                    break;
                }
            }
            if (ctor == null) {
                Log2.w("TASK retry constructor not found: " + lambdaClass.getName());
                return null;
            }
            ctor.setAccessible(true);
            final CountDownLatch latch = new CountDownLatch(1);
            final AtomicReference<Object> result = new AtomicReference<>(null);
            Object completion = Kt.continuation(cl, label, value -> {
                result.set(value);
                latch.countDown();
            });
            Object retryLambda = ctor.newInstance(url, queries, headers, body,
                    requestContext, manager, completion);
            Class<?> unitCls = Ref.cls(cl, "kotlin.Unit");
            Object unit = Ref.getStatic(unitCls, "INSTANCE");
            Method invoke = Ref.findMethod(lambdaClass, "invokeSuspend",
                    new Class<?>[]{Object.class});
            Object immediate = Ref.call(retryLambda, invoke, unit);
            if (immediate == null || !Kt.isSuspended(cl, immediate)) {
                return immediate;
            }
            if (!latch.await(12_000L, TimeUnit.MILLISECONDS)) {
                Log2.w("TASK retry timeout label=" + label);
                return null;
            }
            return result.get();
        } catch (Throwable t) {
            Log2.w("TASK retry call failed: " + t);
            return null;
        }
    }

    private static final class AdState {
        final long gen;
        final String taskKey;
        final boolean needReward;
        final AtomicBoolean forceScheduled = new AtomicBoolean(false);
        final AtomicBoolean closeScheduled = new AtomicBoolean(false);
        final AtomicBoolean closing = new AtomicBoolean(false);
        final AtomicInteger closeAttempts = new AtomicInteger();
        volatile WeakReference<Object> fragment = new WeakReference<>(null);
        volatile boolean shown;
        volatile long shownAt;
        volatile boolean naturalVerify;
        volatile long verifyAt;
        volatile boolean naturalComplete;
        volatile long completeAt;
        volatile boolean speedSet;
        volatile boolean multi;
        volatile boolean closed;
        volatile boolean rewardOk;

        AdState(long gen, String taskKey, boolean needReward) {
            this.gen = gen;
            this.taskKey = taskKey == null ? "" : taskKey;
            this.needReward = needReward;
        }
    }
}

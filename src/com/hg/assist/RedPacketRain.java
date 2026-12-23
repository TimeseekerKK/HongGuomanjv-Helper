package com.hg.assist;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Gold-coin red-packet-rain support.
 *
 * The activity page is server-driven. Its "watch an activity ad" button calls
 * luckydogShowActivityRewardVideoAd (or luckycatShowRewardVideoAd) with a
 * short-lived token. The bridge normally shows an ad and only then calls the
 * LuckyDog do_action endpoint. That endpoint is what records the task and
 * grants the reward.
 *
 * For task_key=redpacket_rain we submit that exact do_action request directly
 * and answer the JS bridge with the normal success shape. If the server refuses,
 * the bridge is failed and a cooldown makes the next attempt use the real ad.
 */
final class RedPacketRain {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String XBRIDGE_DESC =
            "(Lcom/bytedance/ies/xbridge/XReadableMap;"
                    + "Lcom/bytedance/ug/sdk/luckycat/impl/xbridge/q9Qgq9Qq;"
                    + "Lcom/bytedance/ies/xbridge/XBridgePlatformType;)V";
    private static final String DO_ACTION_DESC =
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
                    + "Lorg/json/JSONObject;LQ6969gQ/Q9G6;)V";

    private static final AtomicBoolean HOOKS = new AtomicBoolean(false);
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static final AtomicLong BYPASS_UNTIL = new AtomicLong(0L);
    private static final AtomicLong LAST_SCAN = new AtomicLong(0L);
    private static volatile String lastTabs = "";
    private static volatile String lastTask = "";
    private static volatile String lastKeys = "";

    private RedPacketRain() {
    }

    static void install(HgModule mod, ClassLoader cl) {
        if (!HOOKS.compareAndSet(false, true)) return;
        try {
            mod.addHook(T.ACTIVITY_AD_BRIDGE, "Q9G6", XBRIDGE_DESC,
                    chain -> {
                        try {
                            JSONObject map = mapToJson(cl, chain.getArg(0));
                            if (map != null) {
                                String key = map.optString("task_key", "");
                                if (key.contains("redpacket_rain")) {
                                    Log2.i("RP bridge activity " + summary(map));
                                    if (trySilent(cl, map, chain.getArg(1), true)) {
                                        return null;
                                    }
                                }
                            }
                        } catch (Throwable t) {
                            Log2.w("RP activity bridge: " + t);
                        }
                        return chain.proceed();
                    });
        } catch (Throwable t) {
            Log2.e("RP hook activity bridge", t);
        }
        try {
            mod.addHook(T.LUCKY_XBRIDGE_AD, "Q9G6", XBRIDGE_DESC,
                    chain -> {
                        try {
                            JSONObject map = mapToJson(cl, chain.getArg(0));
                            if (map != null) {
                                String key = map.optString("task_key", "");
                                if (key.contains("redpacket_rain")) {
                                    Log2.i("RP bridge reward " + summary(map));
                                    if (trySilent(cl, map, chain.getArg(1), false)) {
                                        return null;
                                    }
                                }
                            }
                        } catch (Throwable t) {
                            Log2.w("RP reward bridge: " + t);
                        }
                        return chain.proceed();
                    });
        } catch (Throwable t) {
            Log2.e("RP hook lucky reward bridge", t);
        }
        // Diagnostic-only hooks: installed only when log_verbose=1.
        if (Config.bool("log_verbose", false)) {
            try {
                mod.addHook(T.WELFARE_FLOOR_NOTIFY_BRIDGE, "Q9G6", XBRIDGE_DESC,
                        chain -> {
                            JSONObject map = mapToJson(cl, chain.getArg(0));
                            if (map != null) {
                                Log2.i("RP notify reward=" + map.optString("amount")
                                        + " type=" + map.optString("amount_type")
                                        + " autoSwipe=" + map.optInt("need_auto_swipe"));
                            }
                            return chain.proceed();
                        });
            } catch (Throwable t) {
                Log2.e("RP hook second floor notify", t);
            }
            try {
                mod.addHook(T.LUCKY_ACTION_MANAGER, "qq", DO_ACTION_DESC,
                        chain -> {
                            try {
                                JSONObject params = chain.getArg(3) instanceof JSONObject
                                        ? (JSONObject) chain.getArg(3) : null;
                                Log2.i("RP do_action tokenLen="
                                        + String.valueOf(chain.getArg(0)).length()
                                        + " extra=" + shortText(chain.getArg(2), 300)
                                        + " params=" + shortText(params, 600));
                            } catch (Throwable t) {
                                Log2.w("RP do_action log: " + t);
                            }
                            return chain.proceed();
                        });
            } catch (Throwable t) {
                Log2.e("RP hook do_action", t);
            }
            try {
                mod.addHook(T.SECOND_FLOOR_MGR + "$g6Gg9GQ9", "onSuccess",
                        "(Lorg/json/JSONObject;)V",
                        chain -> {
                            Object result = chain.proceed();
                            try {
                                String json = String.valueOf(chain.getArg(0));
                                if (json.contains("redpacket") || json.contains("red_packet")
                                        || json.contains("rain")) {
                                    Log2.i("RP secondfloor=" + shortText(json, 8000));
                                }
                            } catch (Throwable t) {
                                Log2.w("RP secondfloor log: " + t);
                            }
                            return result;
                        });
            } catch (Throwable t) {
                Log2.e("RP hook second floor data", t);
            }
        }
        Log2.i("RP hooks installed");
    }

    /** Called from the normal page scan. Reads state only; never clicks or navigates. */
    static void scan(ClassLoader cl) {
        if (!Config.bool("log_verbose", false)) return;
        long now = System.currentTimeMillis();
        if (now - LAST_SCAN.get() < 60_000L) return;
        LAST_SCAN.set(now);
        try {
            Object mgr = Ref.callStatic(Ref.cls(cl, T.READING_MANAGER),
                    "GGQQGQGG", new Class<?>[0]);
            if (mgr == null) return;

            List<?> tabs = (List<?>) Ref.call(mgr, "q969gQg9", new Class<?>[0]);
            if (tabs != null && !tabs.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (Object tab : tabs) {
                    if (tab == null) continue;
                    String id = String.valueOf(Ref.get(tab, "id"));
                    String name = String.valueOf(Ref.get(tab, "name"));
                    String schema = String.valueOf(Ref.get(tab, "schema"));
                    sb.append('[').append(id).append('|').append(name).append('|')
                            .append(shortText(schema, 320)).append(']');
                }
                String sig = sb.toString();
                if (!sig.equals(lastTabs)) {
                    lastTabs = sig;
                    Log2.i("RP tabs=" + shortText(sig, 2500));
                }
            }

            Object task = null;
            try {
                task = Ref.call(mgr, "qgqG", new Class<?>[]{String.class},
                        "redpacket_rain");
            } catch (Throwable t) {
                Log2.w("RP task lookup: " + t);
            }
            if (task != null) {
                String sig = taskSignature(task);
                if (!sig.equals(lastTask)) {
                    lastTask = sig;
                    Log2.i("RP task " + sig);
                }
            } else {
                String keys = taskKeys(mgr);
                if (!keys.equals(lastKeys)) {
                    lastKeys = keys;
                    Log2.i("RP task redpacket_rain not loaded keys="
                            + shortText(keys, 1800));
                }
            }
        } catch (Throwable t) {
            Log2.w("RP scan: " + t);
        }
    }

    private static boolean trySilent(ClassLoader cl, JSONObject map,
                                     Object callback, boolean activityBridge) {
        if (!Config.bool("redpacket_silent", true)) return false;
        if (callback == null) return false;
        long now = System.currentTimeMillis();
        if (now < BYPASS_UNTIL.get()) {
            Log2.i("RP silent cooldown");
            return false;
        }
        final String token = map.optString("token", "");
        final String group = map.optString("group", "");
        final String taskId = map.optString("task_id", "");
        final String key = map.optString("task_key", "");
        if (token.isEmpty() || group.isEmpty() || taskId.isEmpty()) {
            Log2.w("RP silent missing params key=" + key + " tokenLen=" + token.length()
                    + " group=" + group + " taskId=" + taskId);
            return false;
        }
        if (!BUSY.compareAndSet(false, true)) {
            Log2.i("RP silent busy");
            return false;
        }
        final JSONObject params = new JSONObject();
        try {
            params.put("group", group);
            params.put("task_id", taskId);
        } catch (Throwable t) {
            BUSY.set(false);
            return false;
        }
        final String extra;
        if (activityBridge) {
            try {
                JSONObject extraObj = new JSONObject().put("enable_feedback", true);
                if (map.has("first_ad_task_token")) {
                    extraObj.put("first_ad_task_token",
                            map.optString("first_ad_task_token"));
                }
                if (map.has("again_idx")) {
                    extraObj.put("again_idx", map.optInt("again_idx", 0));
                }
                extra = extraObj.toString();
            } catch (Throwable t) {
                BUSY.set(false);
                return false;
            }
        } else {
            extra = null;
        }
        Log2.i("RP silent start key=" + key + " group=" + group
                + " taskId=" + taskId + " tokenLen=" + token.length());
        Thread worker = new Thread(() -> {
            ActionOutcome outcome;
            try {
                outcome = doAction(cl, token, extra, params);
            } catch (Throwable t) {
                outcome = ActionOutcome.fail(-99, String.valueOf(t), null);
            }
            if (!outcome.ok) {
                long cool = Config.lng("redpacket_silent_cooldown_ms", 300_000L);
                if (cool < 30_000L) cool = 30_000L;
                BYPASS_UNTIL.set(System.currentTimeMillis() + cool);
            }
            Log2.i("RP silent " + (outcome.ok ? "ok" : "failed")
                    + " code=" + outcome.code + " msg=" + outcome.msg
                    + (Config.bool("log_verbose", false) ? " data=" + shortText(outcome.data, 900) : ""));
            reply(callback, outcome.ok, outcome.data, activityBridge);
            BUSY.set(false);
        }, "HgAssist-RedPacket");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    private static ActionOutcome doAction(ClassLoader cl, String token,
                                          String extra, JSONObject params) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean success = new AtomicBoolean(false);
        final AtomicInteger failCode = new AtomicInteger(-1);
        final AtomicReference<String> failMsg = new AtomicReference<>("");
        final AtomicReference<JSONObject> data = new AtomicReference<>(null);
        try {
            Class<?> cbCls = Ref.cls(cl, "Q6969gQ.Q9G6");
            InvocationHandler handler = (proxy, method, args) -> {
                String name = method.getName();
                if ("onSuccess".equals(name)) {
                    if (args != null && args.length > 0
                            && args[0] instanceof JSONObject) {
                        data.set((JSONObject) args[0]);
                    }
                    success.set(true);
                    latch.countDown();
                    return null;
                }
                if ("onFailed".equals(name)) {
                    if (args != null) {
                        if (args.length > 0 && args[0] instanceof Number) {
                            failCode.set(((Number) args[0]).intValue());
                        }
                        if (args.length > 1 && args[1] != null) {
                            failMsg.set(String.valueOf(args[1]));
                        }
                    }
                    latch.countDown();
                    return null;
                }
                if ("toString".equals(name)) return "HgAssistDoActionCallback";
                if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                if ("equals".equals(name)) {
                    return args != null && args.length > 0 && proxy == args[0];
                }
                return null;
            };
            Object cb = Proxy.newProxyInstance(cl, new Class<?>[]{cbCls}, handler);
            Object mgr = Ref.callStatic(Ref.cls(cl, T.LUCKY_ACTION_MANAGER),
                    "GQG66Q", new Class<?>[0]);
            if (mgr == null) return ActionOutcome.fail(-1, "manager null", null);
            Method method = Ref.findMethod(mgr.getClass(), "qq",
                    new Class<?>[]{String.class, String.class, String.class,
                            JSONObject.class, cbCls});
            Ref.call(mgr, method, token, String.valueOf(System.currentTimeMillis()),
                    extra, params, cb);
        } catch (Throwable t) {
            return ActionOutcome.fail(-98, String.valueOf(t), null);
        }
        try {
            if (!latch.await(10_000L, TimeUnit.MILLISECONDS)) {
                return ActionOutcome.fail(-2, "timeout", null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ActionOutcome.fail(-3, "interrupted", null);
        }
        if (success.get()) return new ActionOutcome(true, 0, "ok", data.get());
        return ActionOutcome.fail(failCode.get(), failMsg.get(), null);
    }

    private static void reply(Object callback, boolean ok, JSONObject data,
                              boolean activityBridge) {
        try {
            JSONObject out = new JSONObject();
            out.put("error_code", 1);
            out.put("status_code", ok ? 1 : 0);
            if (!activityBridge && data != null) out.put("extraInfo", data);
            final JSONObject payload = out;
            MAIN.post(() -> {
                try {
                    Ref.call(callback, "g6Gg9GQ9",
                            new Class<?>[]{int.class, JSONObject.class, String.class},
                            1, payload, ok ? "success" : "failed");
                } catch (Throwable t) {
                    Log2.w("RP reply: " + t);
                }
            });
        } catch (Throwable t) {
            Log2.w("RP reply build: " + t);
        }
    }

    private static JSONObject mapToJson(ClassLoader cl, Object map) {
        if (map == null) return null;
        try {
            Class<?> util = Ref.cls(cl,
                    "com.bytedance.ies.xbridge.utils.XReadableJSONUtils");
            Class<?> mapCls = Ref.cls(cl, "com.bytedance.ies.xbridge.XReadableMap");
            Method converter = Ref.findMethod(util, "xReadableMapToJSONObject",
                    new Class<?>[]{mapCls});
            Object instance = Ref.getStatic(util, "INSTANCE");
            Object value = instance != null
                    ? Ref.call(instance, converter, map)
                    : Ref.callStatic(util, "xReadableMapToJSONObject",
                    new Class<?>[]{mapCls}, map);
            if (value instanceof JSONObject) return (JSONObject) value;
            if (value != null) return new JSONObject(String.valueOf(value));
        } catch (Throwable t) {
            Log2.w("RP map parse: " + t);
        }
        return null;
    }

    private static String summary(JSONObject map) {
        StringBuilder sb = new StringBuilder();
        sb.append("taskKey=").append(map.optString("task_key", ""));
        sb.append(" group=").append(map.optString("group", ""));
        sb.append(" taskId=").append(map.optString("task_id", ""));
        sb.append(" amount=").append(map.optString("amount", ""));
        sb.append(" rit=").append(map.optString("ad_rit", ""));
        sb.append(" alias=").append(map.optString("ad_alias_position", ""));
        String token = map.optString("token", "");
        sb.append(" tokenLen=").append(token.length());
        sb.append(" needReward=").append(map.optBoolean("need_reward", true));
        return sb.toString();
    }

    private static String taskSignature(Object task) {
        try {
            JSONObject conf = (JSONObject) Ref.call(task, "getConfExtra",
                    new Class<?>[0]);
            JSONObject status = (JSONObject) Ref.call(task, "getStatusExtra",
                    new Class<?>[0]);
            return "key=" + invokeString(task, "getKey")
                    + " name=" + invokeString(task, "getName")
                    + " taskId=" + invokeInt(task, "getTaskId")
                    + " type=" + invokeInt(task, "getType")
                    + " coin=" + invokeLong(task, "getTaskCoinAmount")
                    + " safe=" + invokeLong(task, "getSafeSeconds")
                    + " completed=" + invokeBool(task, "isCompleted")
                    + " auto=" + invokeBool(task, "isAutoGetReward")
                    + " adFirst=" + invokeBool(task, "isMustAdFirst")
                    + " notBox=" + invokeBool(task, "isNotInGoldBox")
                    + " url=" + shortText(invokeString(task, "getTaskUrl"), 350)
                    + " conf=" + shortText(conf, 700)
                    + " status=" + shortText(status, 700);
        } catch (Throwable t) {
            return "inspect failed " + t;
        }
    }

    private static String taskKeys(Object manager) {
        Set<String> keys = new TreeSet<>();
        try {
            Object state = Ref.get(manager, "QqQ");
            if (state != null) {
                Object map = Ref.get(state, "qGqQq");
                if (map instanceof Map) {
                    for (Object entry : ((Map<?, ?>) map).entrySet()) {
                        Object value = ((Map.Entry<?, ?>) entry).getValue();
                        addKeys(keys, value);
                    }
                }
                addKeys(keys, Ref.get(state, "g6Gg9GQ9"));
                addKeys(keys, Ref.get(state, "Gq9Gg6Qg"));
                addKeys(keys, Ref.get(state, "q9Qgq9Qq"));
                addKeys(keys, Ref.get(state, "QGQ6Q"));
            }
        } catch (Throwable t) {
            return "dump failed " + t;
        }
        return String.valueOf(keys);
    }

    private static void addKeys(Set<String> keys, Object value) {
        if (!(value instanceof List)) return;
        for (Object item : (List<?>) value) {
            if (item == null) continue;
            String key = invokeString(item, "getKey");
            if (!key.isEmpty()) keys.add(key);
        }
    }

    private static String invokeString(Object target, String method) {
        try {
            Object value = Ref.call(target, method, new Class<?>[0]);
            return value == null ? "" : String.valueOf(value);
        } catch (Throwable t) {
            return "";
        }
    }

    private static int invokeInt(Object target, String method) {
        try {
            Object value = Ref.call(target, method, new Class<?>[0]);
            return value instanceof Number ? ((Number) value).intValue() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static long invokeLong(Object target, String method) {
        try {
            Object value = Ref.call(target, method, new Class<?>[0]);
            return value instanceof Number ? ((Number) value).longValue() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static boolean invokeBool(Object target, String method) {
        try {
            Object value = Ref.call(target, method, new Class<?>[0]);
            return value instanceof Boolean && (Boolean) value;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String shortText(Object value, int max) {
        if (value == null) return "null";
        String text = String.valueOf(value);
        return text.length() <= max ? text : text.substring(0, max) + "...";
    }

    private static final class ActionOutcome {
        final boolean ok;
        final int code;
        final String msg;
        final JSONObject data;

        ActionOutcome(boolean ok, int code, String msg, JSONObject data) {
            this.ok = ok;
            this.code = code;
            this.msg = msg;
            this.data = data;
        }

        static ActionOutcome fail(int code, String msg, JSONObject data) {
            return new ActionOutcome(false, code, msg == null ? "" : msg, data);
        }
    }
}

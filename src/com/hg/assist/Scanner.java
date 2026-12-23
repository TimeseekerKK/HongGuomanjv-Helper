package com.hg.assist;

import java.lang.reflect.Method;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Reads the gold-box page through the app's own repository and claims every reward
 * that the server already marks as collectable. No views are clicked or navigated.
 */
final class Scanner {
    private static final AtomicBoolean PAGE_BUSY = new AtomicBoolean(false);
    private static final AtomicBoolean REFRESH_QUEUED = new AtomicBoolean(false);
    private static final AtomicInteger SLOT = new AtomicInteger();
    private static final AtomicLong LAST_SIGNIN = new AtomicLong(0L);
    private static final AtomicLong LAST_TREASURE = new AtomicLong(0L);
    private static final ConcurrentHashMap<String, Long> ATTEMPTS = new ConcurrentHashMap<>();
    private static volatile String position = "video";
    private static volatile String subPosition = "";
    private static final ConcurrentHashMap<String, String> OBSERVED_SUB = new ConcurrentHashMap<>();
    private static final String[] POSITIONS = {"reader", "listen_page", "video", "store"};
    private static final AtomicInteger POSITION_INDEX = new AtomicInteger();
    private static final AtomicBoolean TREASURE_BUSY = new AtomicBoolean(false);
    private static final AtomicLong TREASURE_NEXT_AT = new AtomicLong(0L);
    private static final long TREASURE_FALLBACK_MS = 180_000L;
    private static volatile int lastBalance = -1;
    private static volatile WeakReference<Object> GOLD_VM = new WeakReference<>(null);

    private static final long CLAIM_COOLDOWN_MS = 8L * 60L * 1000L;
    private static final long SIGNIN_COOLDOWN_MS = 6L * 60L * 60L * 1000L;

    private Scanner() {
    }

    static void installHint(HgModule mod) {
        // Capture the real position/subPosition when the app itself requests a page.
        mod.addHook(T.GOLD_REPO, "Q6Q",
                "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Lio/reactivex/Observable;",
                chain -> {
                    if (!Thread.currentThread().getName().startsWith("HgAssist")) {
                        String p = String.valueOf(chain.getArg(1));
                        Object s = chain.getArg(2);
                        String sub = s == null ? "" : String.valueOf(s);
                        if (!p.isEmpty() && !"null".equals(p)) {
                            OBSERVED_SUB.put(p, sub);
                            Log2.i("PAGE app request position=" + p + " sub=" + sub);
                        }
                    }
                    return chain.proceed();
                });
        mod.addCtorHook("com.dragon.read.ug.kmp.goldcoinbox.viewmodel.GoldCoinBoxViewModel",
                "(Ljava/lang/String;Ljava/lang/String;Lkotlin/jvm/functions/Function0;Lkotlin/jvm/functions/Function0;Z)V",
                chain -> {
                    String p = String.valueOf(chain.getArg(0));
                    Object s = chain.getArg(1);
                    if (!p.isEmpty() && !"null".equals(p)) position = p;
                    subPosition = s == null ? "" : String.valueOf(s);
                    Log2.i("PAGE hint position=" + position + " subPosition=" + subPosition);
                    Object result = chain.proceed();
                    GOLD_VM = new WeakReference<>(chain.getThisObject());
                    return result;
                });
    }

    static void scan(String reason) {
        ClassLoader cl = Boot.cl;
        if (cl == null || !Boot.isForeground()) return;
        if (!PAGE_BUSY.compareAndSet(false, true)) return;
        if (!isLoggedIn(cl)) {
            Log2.i("SCAN " + reason + " skip: not logged in");
            PAGE_BUSY.set(false);
            return;
        }
        try {
            if (ReadingSegments.enabled()) {
                ReadingSegments.kick(reason);
            } else {
                ReadingBoost.boost(cl);
            }
            // The chest does not depend on the response of the gold-page request.
            maybeClaimTreasure();
            final Object repo = Ref.newInstance(cl, T.GOLD_REPO);
            Class<?>[] types = {String.class, String.class, String.class};
            String pos = nextPosition();
            String sub = OBSERVED_SUB.getOrDefault(pos, "");
            String hinted = position == null ? "" : position;
            if (sub.isEmpty() && pos.equals(hinted) && subPosition != null) {
                sub = subPosition;
            }
            Object observable = Ref.call(repo, "Q6Q", types, "1", pos, sub);
            Log2.i("SCAN " + reason + " page request position=" + pos + " sub=" + sub);
            Rx.subscribe(cl, observable, "page", page -> {
                try {
                    handlePage(cl, repo, page);
                } catch (Throwable t) {
                    Log2.e("PAGE handle failed", t);
                } finally {
                    PAGE_BUSY.set(false);
                }
            }, () -> {
                PAGE_BUSY.set(false);
                Log2.w("PAGE request failed");
            });
        } catch (Throwable t) {
            PAGE_BUSY.set(false);
            Log2.e("SCAN " + reason + " failed", t);
        }
    }

    private static void handlePage(ClassLoader cl, Object repo, Object page) throws Throwable {
        if (page == null) {
            Log2.w("PAGE response is null");
            return;
        }
        Class<?> pageCls = Ref.cls(cl, T.GOLD_MODEL);
        Object model = Ref.call(repo, "qQgGq", new Class<?>[]{pageCls}, page);
        if (model == null) {
            Log2.w("PAGE normalized model is null");
            return;
        }
        Object profit = Ref.get(model, "g6Gg9GQ9");
        int balance = profit == null ? -1 : Ref.integer(profit, "g6Gg9GQ9");
        if (balance >= 0) lastBalance = balance;
        Log2.i("PAGE loaded modules=" + String.valueOf(Ref.get(model, "QGqQq"))
                + " balance=" + balance);
        try {
            RedPacketRain.scan(cl);
        } catch (Throwable t) {
            Log2.w("RP scan from page: " + t);
        }

        // Independently claimable tasks that do not depend on the currently shown tab.
        if (tryCooldown("signin", SIGNIN_COOLDOWN_MS)) {
            schedule(500, () -> claimSignIn(cl, "signin"));
        }

        Object shortVideo = Ref.get(model, "g69Q");
        Object listening = Ref.get(model, "gQ96GqQQ");
        Object reading = Ref.get(model, "GQG66Q");
        Object challenge = Ref.get(model, "QGQ6Q");
        Object mix = Ref.get(model, "q9Qgq9Qq");

        int shortCount = claimShortVideo(cl, shortVideo);
        int readCount = claimReading(cl, reading);
        int listenCount = claimListening(cl, listening);
        int challengeCount = claimChallenge(cl, challenge);
        int mixCount = claimMix(cl, mix);
        Log2.i("PAGE scanned short=" + shortCount + " read=" + readCount
                + " listen=" + listenCount + " challenge=" + challengeCount
                + " mix=" + mixCount);
    }

    private static int claimShortVideo(ClassLoader cl, Object module) {
        if (module == null) return 0;
        try {
            List<?> awards = (List<?>) Ref.get(module, "QGqQq");
            if (awards == null) return 0;
            int n = 0;
            for (Object award : awards) {
                if (award == null) continue;
                int status = Ref.integer(award, "Q9G6");
                long coin = Ref.lng(award, "g6Gg9GQ9");
                if (status == 2 && coin > 0) {
                    String key = "sv:" + coin;
                    if (tryCooldown(key, CLAIM_COOLDOWN_MS)) {
                        n++;
                        schedule(900 + n * 450, () -> claimShortVideoNode(cl, (int) coin, key));
                    }
                }
            }
            return n;
        } catch (Throwable t) {
            Log2.e("SHORT scan failed", t);
            return 0;
        }
    }

    private static String nextPosition() {
        int n = POSITION_INDEX.getAndIncrement();
        return POSITIONS[Math.floorMod(n, POSITIONS.length)];
    }

    private static int claimReading(ClassLoader cl, Object module) {
        return claimDuration(cl, module, true);
    }

    private static int claimListening(ClassLoader cl, Object module) {
        return claimDuration(cl, module, false);
    }

    private static int claimDuration(ClassLoader cl, Object module, boolean reading) {
        if (module == null) return 0;
        try {
            List<?> awards = (List<?>) Ref.get(module, "g69Q");
            if (awards == null) return 0;
            int n = 0;
            for (Object award : awards) {
                if (award == null) continue;
                boolean over = Ref.bool(award, "QGQ6Q");
                boolean completed = Ref.bool(award, "qq");
                boolean isDouble = Ref.bool(award, "gQ96GqQQ");
                String taskKey = Ref.str(award, "g6Gg9GQ9");
                if (!over || completed || taskKey.isEmpty()) continue;
                if (reading && isDouble) continue; // double reward needs a video ad; manual only
                String key = (reading ? "rd:" : "ls:") + taskKey;
                if (tryCooldown(key, CLAIM_COOLDOWN_MS)) {
                    n++;
                    schedule(900 + n * 450, () -> claimMerge(cl, reading, taskKey, key));
                }
            }
            if (n > 0) {
                Log2.i((reading ? "READ" : "LISTEN") + " ready nodes=" + n);
            }
            return n;
        } catch (Throwable t) {
            Log2.e("DURATION scan failed", t);
            return 0;
        }
    }

    private static int claimChallenge(ClassLoader cl, Object module) {
        if (module == null) return 0;
        try {
            List<?> subtasks = (List<?>) Ref.get(module, "gQ96GqQQ");
            if (subtasks == null) return 0;
            int n = 0;
            for (Object sub : subtasks) {
                if (sub == null) continue;
                Object status = Ref.get(sub, "gQ96GqQQ");
                if (!(status instanceof Enum)) continue;
                if (!((Enum<?>) status).name().equals("ToBeReceived")) continue;
                if (Ref.get(sub, "g69Q") != null) continue; // requires excitation ad; leave manual
                String taskKey = Ref.str(sub, "g6Gg9GQ9");
                if (taskKey.isEmpty()) continue;
                String key = "rc:" + taskKey;
                if (tryCooldown(key, CLAIM_COOLDOWN_MS)) {
                    n++;
                    schedule(900 + n * 450, () -> claimChallengeTask(cl, taskKey, key));
                }
            }
            if (n > 0) Log2.i("CHALLENGE ready nodes=" + n);
            return n;
        } catch (Throwable t) {
            Log2.e("CHALLENGE scan failed", t);
            return 0;
        }
    }

    private static int claimMix(ClassLoader cl, Object module) {
        if (module == null) return 0;
        try {
            List<?> awards = (List<?>) Ref.get(module, "gQ96GqQQ");
            if (awards == null) return 0;
            String moduleKey = Ref.str(module, "q9Qgq9Qq");
            int n = 0;
            for (int i = 0; i < awards.size(); i++) {
                Object award = awards.get(i);
                if (award == null) continue;
                int status = Ref.integer(award, "Q9G6");
                if (status != 2) continue;
                String key = "mx:" + moduleKey + ":" + i;
                if (tryCooldown(key, CLAIM_COOLDOWN_MS)) {
                    n++;
                    schedule(900 + n * 450, () -> claimMixNode(cl, key));
                }
            }
            if (n > 0) Log2.i("MIX ready nodes=" + n);
            return n;
        } catch (Throwable t) {
            Log2.e("MIX scan failed", t);
            return 0;
        }
    }

    private static void claimShortVideoNode(ClassLoader cl, int coin, String key) {
        if (!Boot.isForeground()) return;
        try {
            Class<?> reqCls = Ref.cls(cl, T.M_SHORT_VIDEO_REQ);
            Class<?> cbCls = Ref.cls(cl, "GGGQ969.GQG66Q");
            Class<?> svcCls = Ref.cls(cl, T.MAIN_SERVICE);
            Object req = Ref.newInstance(reqCls,
                    new Class<?>[]{Integer.class, Boolean.class, Integer.class, Integer.class, Integer.class},
                    coin, Boolean.FALSE, 0, null, null);
            Object service = Ref.getStatic(svcCls, "Q9G6");
            Method m = Ref.findMethod(svcCls, T.M_SHORT_VIDEO_COLLECT,
                    new Class<?>[]{svcCls, reqCls, cbCls, int.class, Object.class});
            Log2.i("CLAIM short-video coin=" + coin);
            Object observable = Ref.call(null, m, service, req, null, 2, null);
            Rx.subscribe(cl, observable, "short:" + key, value -> {
                Log2.i("CLAIM short-video result coin=" + coin + " => " + fmt(value));
                requestRefresh();
            }, () -> release(key));
        } catch (Throwable t) {
            release(key);
            Log2.e("CLAIM short-video failed coin=" + coin, t);
        }
    }

    private static void claimMerge(ClassLoader cl, boolean reading, String taskKey, String key) {
        if (!Boot.isForeground()) return;
        try {
            String reqName = reading ? T.M_READ_MERGE_REQ : T.M_LISTEN_MERGE_REQ;
            String methodName = reading ? T.M_READ_MERGE : T.M_LISTEN_MERGE;
            Class<?> reqCls = Ref.cls(cl, reqName);
            Class<?> cbCls = Ref.cls(cl, "GGGQ969.GQG66Q");
            Object req = Ref.newInstance(reqCls, new Class<?>[]{List.class},
                    Collections.singletonList(taskKey));
            Object service = Ref.getStatic(Ref.cls(cl, T.MAIN_SERVICE), "Q9G6");
            Method m = Ref.findMethod(service.getClass(), methodName,
                    new Class<?>[]{reqCls, cbCls});
            Log2.i("CLAIM " + (reading ? "read" : "listen") + " key=" + taskKey);
            Object observable = Ref.call(service, m, req, null);
            Rx.subscribe(cl, observable, (reading ? "read:" : "listen:") + taskKey, value -> {
                Log2.i("CLAIM " + (reading ? "read" : "listen") + " result key=" + taskKey
                        + " => " + fmt(value));
                requestRefresh();
            }, () -> release(key));
        } catch (Throwable t) {
            release(key);
            Log2.e("CLAIM merge failed key=" + taskKey, t);
        }
    }

    private static void claimChallengeTask(ClassLoader cl, String taskKey, String key) {
        if (!Boot.isForeground()) return;
        try {
            Object repo = Ref.newInstance(cl, T.TASK_DONE_REPO);
            Class<?> contCls = Ref.cls(cl, "kotlin.coroutines.Continuation");
            Log2.i("CLAIM reading-challenge key=" + taskKey);
            Kt.start(repo, "g69Q", new Class<?>[]{String.class, boolean.class, contCls},
                    new Object[]{taskKey, Boolean.FALSE, null}, cl, "challenge:" + taskKey,
                    result -> {
                        Log2.i("CLAIM reading-challenge result key=" + taskKey + " => " + fmt(result));
                        requestRefresh();
                    });
        } catch (Throwable t) {
            release(key);
            Log2.e("CLAIM reading-challenge failed key=" + taskKey, t);
        }
    }

    private static void claimMixNode(ClassLoader cl, String key) {
        if (!Boot.isForeground()) return;
        try {
            Class<?> reqCls = Ref.cls(cl, "com.dragon.read.kmp.luckycat.rpc.model.qqgG6");
            Class<?> cbCls = Ref.cls(cl, "GGGQ969.GQG66Q");
            Class<?> svcCls = Ref.cls(cl, T.MAIN_SERVICE);
            Object req = Ref.newInstance(reqCls, new Class<?>[]{Integer.class}, 1);
            Object service = Ref.getStatic(svcCls, "Q9G6");
            Method m = Ref.findMethod(svcCls, "gG96G",
                    new Class<?>[]{svcCls, reqCls, cbCls, int.class, Object.class});
            Log2.i("CLAIM mix node key=" + key);
            Object observable = Ref.call(null, m, service, req, null, 2, null);
            Rx.subscribe(cl, observable, "mix:" + key, value -> {
                Log2.i("CLAIM mix result key=" + key + " => " + fmt(value));
                requestRefresh();
            }, () -> release(key));
        } catch (Throwable t) {
            release(key);
            Log2.e("CLAIM mix failed key=" + key, t);
        }
    }

    private static void claimSignIn(ClassLoader cl, String key) {
        if (!Boot.isForeground()) return;
        try {
            Object repo = Ref.newInstance(cl, T.SIGN_IN_REPO);
            Class<?> reqCls = Ref.cls(cl, T.SIGN_IN_REQ);
            Class<?> contCls = Ref.cls(cl, "kotlin.coroutines.Continuation");
            Object req = Ref.newInstance(reqCls, new Class<?>[0]);
            Log2.i("CLAIM sign-in request");
            Kt.start(repo, "g69Q", new Class<?>[]{reqCls, contCls},
                    new Object[]{req, null}, cl, "signin", result -> {
                        Log2.i("CLAIM sign-in result => " + fmt(result));
                        requestRefresh();
                    });
        } catch (Throwable t) {
            Log2.e("CLAIM sign-in failed", t);
        }
    }

    private static void maybeClaimTreasure() {
        if (!Boot.isForeground()) return;
        if (System.currentTimeMillis() < TREASURE_NEXT_AT.get()) return;
        if (!TREASURE_BUSY.compareAndSet(false, true)) return;
        schedule(500, () -> {
            if (!Boot.isForeground()) {
                TREASURE_BUSY.set(false);
                return;
            }
            claimTreasure();
        });
    }

    private static void claimTreasure() {
        ClassLoader cl = Boot.cl;
        AtomicBoolean done = new AtomicBoolean(false);
        try {
            Object repo = Ref.newInstance(cl, T.TREASURE_REPO);
            Class<?> contCls = Ref.cls(cl, "kotlin.coroutines.Continuation");
            Log2.i("CLAIM treasure request");
            Kt.start(repo, "QqQ", new Class<?>[]{String.class, String.class, contCls},
                    new Object[]{null, "task_page", null}, cl, "treasure", result -> {
                        if (!done.compareAndSet(false, true)) return;
                        Log2.i("CLAIM treasure result => " + fmt(result));
                        long now = System.currentTimeMillis();
                        long delay = treasureDelayMs(result);
                        if (delay > 0L) {
                            TREASURE_NEXT_AT.set(now + delay);
                            Log2.i("CLAIM treasure next in " + delay + "ms");
                            Boot.main(() -> {
                                ReadingBoost.refresh(cl, "finish_task");
                                refreshGoldPage("auto_treasure");
                            }, 0L);
                            scheduleTreasureRetry(delay);
                        } else {
                            TREASURE_NEXT_AT.set(now + 60_000L);
                            Log2.w("CLAIM treasure no next time; retry in 60s");
                            scheduleTreasureRetry(60_000L);
                        }
                        TREASURE_BUSY.set(false);
                        requestRefresh();
                    });
            Boot.post(() -> {
                if (!done.compareAndSet(false, true)) return;
                TREASURE_BUSY.set(false);
                TREASURE_NEXT_AT.set(System.currentTimeMillis() + 60_000L);
                Log2.w("CLAIM treasure timeout");
                scheduleTreasureRetry(60_000L);
            }, 20_000L);
        } catch (Throwable t) {
            done.set(true);
            TREASURE_BUSY.set(false);
            TREASURE_NEXT_AT.set(System.currentTimeMillis() + 60_000L);
            Log2.e("CLAIM treasure failed", t);
            scheduleTreasureRetry(60_000L);
        }
    }

    private static void scheduleTreasureRetry(long delayMs) {
        Boot.post(() -> {
            if (Boot.isForeground()) maybeClaimTreasure();
        }, delayMs + 1_000L);
    }

    private static long treasureDelayMs(Object result) {
        if (result == null) return 0L;
        Object detail = Ref.get(result, "QGQ6Q");
        Object extra = detail == null ? null : Ref.get(detail, "g69Q");
        if (extra == null) return 0L;
        long current = Ref.lng(extra, "g6Gg9GQ9");
        long next = Ref.lng(extra, "Gq9Gg6Qg");
        if (next <= current) return 0L;
        return Math.max(60_000L, (next - current) * 1000L + 1_500L);
    }

    static int lastBalance() {
        return lastBalance;
    }

    /** Ask the live gold-coin page to reload its state without opening any window. */
    static void refreshGoldPage(String reason) {
        Boot.main(() -> {
            Object vm = GOLD_VM.get();
            if (vm == null) {
                Log2.i("PAGE ui refresh skipped reason=" + reason + " (no view model)");
                return;
            }
            try {
                Ref.call(vm, "qqqG", new Class<?>[]{String.class}, reason);
                Log2.i("PAGE ui refresh requested reason=" + reason);
            } catch (Throwable t) {
                Log2.w("PAGE ui refresh failed reason=" + reason + ": " + t);
            }
        }, 0L);
    }

    private static void schedule(long delayMs, Runnable action) {
        int slot = SLOT.getAndIncrement();
        Boot.post(action, delayMs + (slot % 6) * 120L);
    }

    private static boolean tryCooldown(String key, long cooldownMs) {
        long now = System.currentTimeMillis();
        final boolean[] allowed = {false};
        ATTEMPTS.compute(key, (k, old) -> {
            if (old == null || now - old >= cooldownMs) {
                allowed[0] = true;
                return now;
            }
            return old;
        });
        return allowed[0];
    }

    private static void release(String key) {
        // Failed requests may be retried on the next page scan instead of waiting the full cooldown.
        ATTEMPTS.remove(key);
    }

    private static void requestRefresh() {
        if (!REFRESH_QUEUED.compareAndSet(false, true)) return;
        Boot.post(() -> {
            REFRESH_QUEUED.set(false);
            scan("after-claim");
        }, 4000);
    }

    private static boolean isLoggedIn(ClassLoader cl) {
        try {
            Class<?> svcCls = Ref.cls(cl, "com.dragon.read.kmp.service.qggG");
            Object svc = Ref.getStatic(svcCls, "qq");
            if (svc == null) return false;
            Object r = Ref.call(svc, "isLogin", new Class<?>[0]);
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            Log2.w("LOGIN check failed " + t);
            return false;
        }
    }

    private static String fmt(Object value) {
        if (value == null) return "null";
        String s = String.valueOf(value);
        return s.length() > 1200 ? s.substring(0, 1200) + "...(len=" + s.length() + ")" : s;
    }
}

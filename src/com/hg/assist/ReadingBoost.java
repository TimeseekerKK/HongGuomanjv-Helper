package com.hg.assist;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * The app decides whether a reading/listening task is ready by comparing server
 * thresholds with its local ReadingCache. Raising the two local duration fields
 * therefore lets the real task pages and real claim requests finish silently.
 */
final class ReadingBoost {
    private static final long DEFAULT_TARGET_MS = 60L * 60L * 1000L;

    private ReadingBoost() {
    }

    static void boost(ClassLoader cl) {
        if (!Config.bool("read_boost", true)) return;
        long target = Config.lng("read_boost_target_ms", DEFAULT_TARGET_MS);
        if (target <= 0L) return;
        try {
            Object manager = manager(cl);
            Object cache = cache(manager);
            long pure = Ref.lng(cache, "pureReadTime");
            long audio = Ref.lng(cache, "audioTime");
            long total = Ref.lng(cache, "readingTime");
            long newPure = Math.max(pure, target);
            long newAudio = Math.max(audio, target);
            long newTotal = Math.max(total, newPure + newAudio);
            if (newPure == pure && newAudio == audio && newTotal == total) {
                Log2.i("READ boost already target pure=" + pure + " audio=" + audio);
                return;
            }
            setLong(cache, "pureReadTime", newPure);
            setLong(cache, "audioTime", newAudio);
            setLong(cache, "readingTime", newTotal);
            save(cl, manager, cache);
            Log2.i("READ boost pure=" + pure + "->" + newPure
                    + " audio=" + audio + "->" + newAudio
                    + " total=" + total + "->" + newTotal);
            refresh(cl, "time_change");
        } catch (Throwable t) {
            Log2.e("READ boost failed", t);
        }
    }

    static Object manager(ClassLoader cl) throws Throwable {
        Class<?> managerClass = Ref.cls(cl, T.READING_MANAGER);
        Object manager = Ref.callStatic(managerClass, "GGQQGQGG", new Class<?>[0]);
        if (manager == null) throw new IllegalStateException("reading manager is null");
        return manager;
    }

    static Object cache(Object manager) throws Throwable {
        if (manager == null) throw new IllegalStateException("reading manager is null");
        Object cache = Ref.call(manager, "GQ6gq", new Class<?>[0]);
        if (cache == null) throw new IllegalStateException("reading cache is null");
        return cache;
    }

    static void save(ClassLoader cl, Object manager, Object cache) throws Throwable {
        if (manager == null || cache == null) throw new IllegalStateException("reading cache is null");
        String uid = userId(cl);
        if (uid == null || uid.isEmpty() || "null".equals(uid)) {
            throw new IllegalStateException("no user id");
        }
        Method save = Ref.findMethod(manager.getClass(), "Q9g99gG",
                new Class<?>[]{String.class, cache.getClass()});
        Ref.call(manager, save, uid, cache);
    }

    /** Add time to the total reading counter and to the reading/listening bucket. */
    static void addDuration(Object cache, boolean reading, long delta) throws Throwable {
        if (cache == null || delta <= 0L) return;
        addLong(cache, "readingTime", delta);
        addLong(cache, reading ? "pureReadTime" : "audioTime", delta);
    }

    static void refresh(ClassLoader cl, String scene) {
        try {
            Class<?> api = Ref.cls(cl, "com.dragon.read.component.biz.api.NsUgApi");
            Object impl = Ref.getStatic(api, "IMPL");
            if (impl == null) return;
            Object gold = Ref.call(impl, "getGoldBoxService", new Class<?>[0]);
            if (gold != null) {
                Ref.call(gold, "refreshBoxView", new Class<?>[]{String.class}, scene);
                Log2.i("PAGE refresh requested scene=" + scene);
            }
        } catch (Throwable t) {
            Log2.w("PAGE refresh failed: " + t);
        }
    }

    static String userId(ClassLoader cl) throws Throwable {
        Class<?> ns = Ref.cls(cl, "com.dragon.read.NsCommonDepend");
        Object impl = Ref.getStatic(ns, "IMPL");
        if (impl == null) return null;
        Object acct = Ref.call(impl, "acctManager", new Class<?>[0]);
        if (acct == null) return null;
        Object uid = Ref.call(acct, "getUserId", new Class<?>[0]);
        return uid == null ? null : String.valueOf(uid);
    }

    private static void setLong(Object target, String name, long value) throws Throwable {
        Field field = Ref.field(target.getClass(), name);
        field.setLong(target, value);
    }

    private static void addLong(Object target, String name, long delta) throws Throwable {
        Field field = Ref.field(target.getClass(), name);
        field.setLong(target, field.getLong(target) + delta);
    }
}

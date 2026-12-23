package com.hg.assist;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Calls app Kotlin suspend methods with our own Continuation. */
final class Kt {
    interface OnResult {
        void accept(Object value);
    }

    private Kt() {
    }

    static Object emptyContext(ClassLoader cl) {
        try {
            Class<?> c = Ref.cls(cl, "kotlin.coroutines.EmptyCoroutineContext");
            return Ref.getStatic(c, "INSTANCE");
        } catch (Throwable t) {
            Log2.e("KT emptyContext", t);
            return null;
        }
    }

    static Object continuation(ClassLoader cl, String label, OnResult onResult) {
        try {
            Class<?> cont = Ref.cls(cl, "kotlin.coroutines.Continuation");
            Object empty = emptyContext(cl);
            InvocationHandler h = (proxy, method, args) -> {
                String n = method.getName();
                if ("getContext".equals(n)) return empty;
                if ("resumeWith".equals(n)) {
                    Object result = args != null && args.length > 0 ? args[0] : null;
                    Log2.i("KT " + label + " resumed => " + result);
                    try {
                        if (onResult != null) onResult.accept(result);
                    } catch (Throwable t) {
                        Log2.e("KT " + label + " result callback", t);
                    }
                    return null;
                }
                if ("toString".equals(n)) return "HgAssistContinuation(" + label + ")";
                if ("hashCode".equals(n)) return System.identityHashCode(proxy);
                if ("equals".equals(n)) {
                    return proxy == (args != null && args.length > 0 ? args[0] : null);
                }
                return null;
            };
            return Proxy.newProxyInstance(cl, new Class<?>[]{cont}, h);
        } catch (Throwable t) {
            Log2.e("KT continuation", t);
            return null;
        }
    }

    static boolean isSuspended(ClassLoader cl, Object value) {
        try {
            Class<?> c = Ref.cls(cl, "kotlin.coroutines.intrinsics.IntrinsicsKt");
            Method m;
            try {
                m = c.getMethod("getCOROUTINE_SUSPENDED");
            } catch (NoSuchMethodException e) {
                c = Ref.cls(cl, "kotlin.coroutines.intrinsics.IntrinsicsKt__IntrinsicsKt");
                m = c.getMethod("getCOROUTINE_SUSPENDED");
            }
            return value == m.invoke(null);
        } catch (Throwable t) {
            return false;
        }
    }

    static void start(Object target, String methodName, Class<?>[] types, Object[] args,
                      ClassLoader cl, String label, OnResult onResult) {
        try {
            Class<?> cont = Ref.cls(cl, "kotlin.coroutines.Continuation");
            Object proxy = continuation(cl, label, onResult);
            Method m = Ref.findMethod(target.getClass(), methodName, types);
            Object[] real = args;
            if (real == null) real = new Object[types.length];
            if (real.length > 0) real[real.length - 1] = proxy;
            Object r = Ref.call(target, m, real);
            if (r == null) {
                Log2.i("KT " + label + " returned null");
            } else if (!isSuspended(cl, r)) {
                Log2.i("KT " + label + " returned => " + r);
                if (onResult != null) onResult.accept(r);
            } else {
                Log2.i("KT " + label + " suspended");
            }
        } catch (Throwable t) {
            Log2.e("KT " + label + " start failed", t);
        }
    }
}

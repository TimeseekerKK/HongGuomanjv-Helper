package com.hg.assist;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Subscribe to app RxJava observables without a compile-time RxJava dependency. */
final class Rx {
    interface OnNext {
        void accept(Object value);
    }

    interface OnError {
        void accept(Throwable error);
    }

    private Rx() {
    }

    static void subscribe(ClassLoader cl, Object observable, String label, OnNext onNext) {
        subscribe(cl, observable, label, onNext, null);
    }

    static void subscribe(ClassLoader cl, Object observable, String label, OnNext onNext, Runnable onError) {
        if (observable == null) {
            Log2.w("RX " + label + " observable is null");
            if (onError != null) onError.run();
            return;
        }
        try {
            Class<?> consumer = Ref.cls(cl, "io.reactivex.functions.Consumer");
            InvocationHandler ok = (proxy, method, args) -> {
                if ("accept".equals(method.getName())) {
                    Object value = args != null && args.length > 0 ? args[0] : null;
                    try {
                        if (onNext != null) onNext.accept(value);
                        else Log2.i("RX " + label + " => " + value);
                    } catch (Throwable t) {
                        Log2.e("RX " + label + " callback error", t);
                    }
                    return null;
                }
                return defaultMethod(proxy, method, args);
            };
            InvocationHandler err = (proxy, method, args) -> {
                if ("accept".equals(method.getName())) {
                    Object value = args != null && args.length > 0 ? args[0] : null;
                    Log2.w("RX " + label + " error: " + value);
                    if (value instanceof Throwable) {
                        Log2.e("RX " + label + " stack", (Throwable) value);
                    }
                    if (onError != null) {
                        try {
                            onError.run();
                        } catch (Throwable t) {
                            Log2.e("RX " + label + " error callback", t);
                        }
                    }
                    return null;
                }
                return defaultMethod(proxy, method, args);
            };
            Object nextProxy = Proxy.newProxyInstance(cl, new Class<?>[]{consumer}, ok);
            Object errProxy = Proxy.newProxyInstance(cl, new Class<?>[]{consumer}, err);
            Class<?> observableType = Ref.cls(cl, "io.reactivex.Observable");
            Method subscribe = observableType.getMethod("subscribe", consumer, consumer);
            Object result = subscribe.invoke(observable, nextProxy, errProxy);
            Log2.i("RX " + label + " subscribed");
            if (result != null) {
                // Keep the returned Disposable reachable only for diagnostics; the app owns the stream.
            }
        } catch (Throwable t) {
            Log2.e("RX " + label + " subscribe failed", t);
            if (onError != null) {
                try {
                    onError.run();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** Subscribe to an io.reactivex.Single without depending on RxJava at compile time. */
    static void subscribeSingle(ClassLoader cl, Object single, String label, OnNext onNext, OnError onError) {
        if (single == null) {
            Log2.w("RX " + label + " single is null");
            if (onError != null) onError.accept(new NullPointerException("single is null"));
            return;
        }
        try {
            Class<?> consumer = Ref.cls(cl, "io.reactivex.functions.Consumer");
            InvocationHandler ok = (proxy, method, args) -> {
                if ("accept".equals(method.getName())) {
                    Object value = args != null && args.length > 0 ? args[0] : null;
                    try {
                        if (onNext != null) onNext.accept(value);
                        else Log2.i("RX " + label + " => " + value);
                    } catch (Throwable t) {
                        Log2.e("RX " + label + " callback error", t);
                    }
                    return null;
                }
                return defaultMethod(proxy, method, args);
            };
            InvocationHandler err = (proxy, method, args) -> {
                if ("accept".equals(method.getName())) {
                    Object value = args != null && args.length > 0 ? args[0] : null;
                    Throwable error = value instanceof Throwable
                            ? (Throwable) value : new RuntimeException(String.valueOf(value));
                    Log2.w("RX " + label + " error: " + error);
                    if (onError != null) {
                        try {
                            onError.accept(error);
                        } catch (Throwable t) {
                            Log2.e("RX " + label + " error callback", t);
                        }
                    }
                    return null;
                }
                return defaultMethod(proxy, method, args);
            };
            Object nextProxy = Proxy.newProxyInstance(cl, new Class<?>[]{consumer}, ok);
            Object errProxy = Proxy.newProxyInstance(cl, new Class<?>[]{consumer}, err);
            Class<?> singleType = Ref.cls(cl, "io.reactivex.Single");
            Method subscribe = singleType.getMethod("subscribe", consumer, consumer);
            subscribe.invoke(single, nextProxy, errProxy);
            Log2.i("RX " + label + " subscribed");
        } catch (Throwable t) {
            Log2.e("RX " + label + " single subscribe failed", t);
            if (onError != null) {
                try {
                    onError.accept(t);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Object defaultMethod(Object proxy, Method method, Object[] args) {
        switch (method.getName()) {
            case "toString":
                return "HgAssist-Rx";
            case "hashCode":
                return System.identityHashCode(proxy);
            case "equals":
                return proxy == (args != null && args.length > 0 ? args[0] : null);
            default:
                return null;
        }
    }
}

package com.hg.assist;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/** Small reflection helpers used to talk to the app's internal classes. */
final class Ref {
    private Ref() {
    }

    static Class<?> cls(ClassLoader cl, String name) throws ClassNotFoundException {
        return Class.forName(name, false, cl);
    }

    static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Class<?> c = type;
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    static Object get(Object o, String name) {
        if (o == null) return null;
        try {
            return field(o.getClass(), name).get(o);
        } catch (Throwable t) {
            return null;
        }
    }

    static Object getStatic(Class<?> type, String name) {
        try {
            return field(type, name).get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean bool(Object o, String name) {
        Object v = get(o, name);
        return v instanceof Boolean && (Boolean) v;
    }

    static int integer(Object o, String name) {
        Object v = get(o, name);
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    static long lng(Object o, String name) {
        Object v = get(o, name);
        return v instanceof Number ? ((Number) v).longValue() : 0L;
    }

    static String str(Object o, String name) {
        Object v = get(o, name);
        return v == null ? "" : String.valueOf(v);
    }

    static Object newInstance(ClassLoader cl, String className) throws Throwable {
        Class<?> c = cls(cl, className);
        Constructor<?> ctor = c.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    static Object newInstance(Class<?> c, Class<?>[] signature, Object... args) throws Throwable {
        Constructor<?> ctor = c.getDeclaredConstructor(signature);
        ctor.setAccessible(true);
        try {
            return ctor.newInstance(args);
        } catch (InvocationTargetException e) {
            throw e.getCause() == null ? e : e.getCause();
        }
    }

    static Method findMethod(Class<?> type, String name, Class<?>[] signature) throws NoSuchMethodException {
        Class<?> c = type;
        while (c != null) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && compatible(m.getParameterTypes(), signature)) {
                    m.setAccessible(true);
                    return m;
                }
            }
            c = c.getSuperclass();
        }
        for (Class<?> itf : collectInterfaces(type)) {
            for (Method m : itf.getDeclaredMethods()) {
                if (m.getName().equals(name) && compatible(m.getParameterTypes(), signature)) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        throw new NoSuchMethodException(type.getName() + "." + name + " " + java.util.Arrays.toString(signature));
    }

    private static List<Class<?>> collectInterfaces(Class<?> type) {
        List<Class<?>> out = new ArrayList<>();
        Class<?> c = type;
        while (c != null) {
            for (Class<?> itf : c.getInterfaces()) {
                out.add(itf);
                out.addAll(collectInterfaces(itf));
            }
            c = c.getSuperclass();
        }
        return out;
    }

    private static boolean compatible(Class<?>[] actual, Class<?>[] wanted) {
        if (actual.length != wanted.length) return false;
        for (int i = 0; i < actual.length; i++) {
            Class<?> a = actual[i];
            Class<?> w = wanted[i];
            if (w == null) continue;
            if (w == Object.class) continue;
            if (a == w) continue;
            if (wrap(a).isAssignableFrom(wrap(w))) continue;
            if (a.isAssignableFrom(w)) continue;
            return false;
        }
        return true;
    }

    private static Class<?> wrap(Class<?> c) {
        if (!c.isPrimitive()) return c;
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        if (c == boolean.class) return Boolean.class;
        if (c == double.class) return Double.class;
        if (c == float.class) return Float.class;
        if (c == short.class) return Short.class;
        if (c == byte.class) return Byte.class;
        if (c == char.class) return Character.class;
        return c;
    }

    static Object call(Object target, Method m, Object... args) throws Throwable {
        boolean stat = Modifier.isStatic(m.getModifiers());
        Object receiver = stat ? null : target;
        m.setAccessible(true);
        try {
            return m.invoke(receiver, args);
        } catch (InvocationTargetException e) {
            throw e.getCause() == null ? e : e.getCause();
        }
    }

    static Object call(Object target, String name, Class<?>[] signature, Object... args) throws Throwable {
        return call(target, findMethod(target.getClass(), name, signature), args);
    }

    static Object callStatic(Class<?> c, String name, Class<?>[] signature, Object... args) throws Throwable {
        return call(null, findMethod(c, name, signature), args);
    }
}

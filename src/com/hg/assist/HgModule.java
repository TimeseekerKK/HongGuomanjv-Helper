package com.hg.assist;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/** LibXposed API 102 entry point. */
public final class HgModule extends XposedModule {
    private String processName = "";
    private volatile boolean installed;

    interface HookBody {
        Object handle(XposedInterface.Chain chain) throws Throwable;
    }

    interface AfterHook {
        void handle(XposedInterface.Chain chain, Object result) throws Throwable;
    }

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        Log2.setXposed(this);
        processName = param.getProcessName();
        Log2.i("MODULE loaded process=" + processName + " system=" + param.isSystemServer());
    }

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        if (!T.PKG.equals(param.getPackageName())) return;
        Log2.i("PACKAGE loaded pkg=" + param.getPackageName() + " process=" + processName
                + " first=" + param.isFirstPackage());
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        if (!T.PKG.equals(param.getPackageName())) return;
        if (!T.PKG.equals(processName)) return;
        if (installed) return;
        installed = true;
        ClassLoader cl = param.getClassLoader();
        Log2.i("PACKAGE ready pkg=" + param.getPackageName() + " cl=" + cl);
        Boot.start(cl, processName);
        try {
            AdBypass.install(this, cl);
        } catch (Throwable t) {
            Log2.e("INSTALL ads failed", t);
        }
        try {
            RedPacketRain.install(this, cl);
        } catch (Throwable t) {
            Log2.e("INSTALL red packet rain failed", t);
        }
        try {
            Scanner.installHint(this);
        } catch (Throwable t) {
            Log2.e("INSTALL page hint failed", t);
        }
    }

    void addHook(String className, String methodName, String descriptor, HookBody body) {
        try {
            Class<?> c = Class.forName(className, false, Boot.cl);
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(methodName) && descriptor.equals(desc(m))) {
                    hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                try {
                                    return body.handle(chain);
                                } catch (Throwable t) {
                                    Log2.e("HOOK " + className + "." + methodName + " body error", t);
                                    return chain.proceed();
                                }
                            });
                    Log2.i("HOOKED " + className + "." + methodName + descriptor);
                    return;
                }
            }
            Log2.w("HOOK not found " + className + "." + methodName + descriptor);
        } catch (Throwable t) {
            Log2.e("HOOK fail " + className + "." + methodName, t);
        }
    }

    void addCtorHook(String className, String descriptor, HookBody body) {
        try {
            Class<?> c = Class.forName(className, false, Boot.cl);
            for (Constructor<?> ctor : c.getDeclaredConstructors()) {
                if (descriptor.equals(ctorDesc(ctor))) {
                    hook(ctor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                try {
                                    return body.handle(chain);
                                } catch (Throwable t) {
                                    Log2.e("HOOK ctor " + className + " body error", t);
                                    return chain.proceed();
                                }
                            });
                    Log2.i("HOOKED ctor " + className + descriptor);
                    return;
                }
            }
            Log2.w("HOOK ctor not found " + className + descriptor);
        } catch (Throwable t) {
            Log2.e("HOOK ctor fail " + className, t);
        }
    }

    /**
     * Runs after the original method returned normally. The original call is made exactly
     * once and target exceptions are propagated unchanged, so this is safe for logging
     * network calls and suspend lambdas.
     */
    void addAfterHook(String className, String methodName, String descriptor, AfterHook body) {
        try {
            Class<?> c = Class.forName(className, false, Boot.cl);
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(methodName) && descriptor.equals(desc(m))) {
                    hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                Object result = chain.proceed();
                                try {
                                    body.handle(chain, result);
                                } catch (Throwable t) {
                                    Log2.e("HOOK after " + className + "." + methodName, t);
                                }
                                return result;
                            });
                    Log2.i("HOOKED after " + className + "." + methodName + descriptor);
                    return;
                }
            }
            Log2.w("HOOK after not found " + className + "." + methodName + descriptor);
        } catch (Throwable t) {
            Log2.e("HOOK after fail " + className + "." + methodName, t);
        }
    }

    private static String desc(Method m) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> p : m.getParameterTypes()) sb.append(typeDesc(p));
        return sb.append(')').append(typeDesc(m.getReturnType())).toString();
    }

    private static String ctorDesc(Constructor<?> c) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> p : c.getParameterTypes()) sb.append(typeDesc(p));
        return sb.append(")V").toString();
    }

    private static String typeDesc(Class<?> c) {
        if (c.isPrimitive()) {
            if (c == void.class) return "V";
            if (c == boolean.class) return "Z";
            if (c == byte.class) return "B";
            if (c == char.class) return "C";
            if (c == short.class) return "S";
            if (c == int.class) return "I";
            if (c == long.class) return "J";
            if (c == float.class) return "F";
            if (c == double.class) return "D";
        }
        if (c.isArray()) return "[" + typeDesc(c.getComponentType());
        return "L" + c.getName().replace('.', '/') + ";";
    }
}

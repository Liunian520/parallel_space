package com.parallelspace.parallel_space;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 兼容 Android 8–17（含澎湃 OS 4.0 / API 37）的 {@code IServiceConnection.connected} 转发层。
 *
 * <p>Android 17 在 {@code android.app.IServiceConnection.connected} 新增了第 3 个参数
 * {@code android.app.IBinderSession}（4 参），旧版 Bcore 的 {@code ServiceConnectionDelegate}
 * 只实现了 2/3 参，系统进程回调时会抛 {@code AbstractMethodError} 导致分身闪退。
 * 本类不依赖任何 {@code android.*} 类型，由 ASM 补丁直接调用，按接收端实际签名转发到
 * 4 参、3 参或 2 参实现。
 *
 * <p>方法名与签名不能修改（bcore 字节码补丁和 ProGuard 规则按此调用）。
 */
public final class ServiceConnectionCompat {
    private static final ConcurrentHashMap<Class<?>, TargetMethods> CACHE =
            new ConcurrentHashMap<Class<?>, TargetMethods>();

    private ServiceConnectionCompat() {}

    /**
     * Bcore {@code ServiceConnectionDelegate} 补丁入口。
     *
     * @param conn              原始 {@code IServiceConnection} 接收对象
     * @param targetComponent   代理记录里的真实目标组件（优先使用）
     * @param fallbackComponent 系统回调传入的组件名（{@code targetComponent} 为空时兜底）
     * @param service           服务 Binder
     * @param session           Android 17 {@code IBinderSession}（旧系统或 3 参入口为 null）
     * @param dead              连接是否已断开
     */
    public static void connected(
            Object conn,
            Object targetComponent,
            Object fallbackComponent,
            Object service,
            Object session,
            boolean dead) {
        dispatch(conn, targetComponent, fallbackComponent, service, session, dead);
    }

    /** 供单元测试核对实际命中的签名阶数（4 / 3 / 2；未命中或异常返回 0）。 */
    static int dispatch(
            Object conn,
            Object targetComponent,
            Object fallbackComponent,
            Object service,
            Object session,
            boolean dead) {
        if (conn == null) return 0;
        Object comp = targetComponent != null ? targetComponent : fallbackComponent;
        TargetMethods targets = resolve(conn.getClass());
        try {
            if (targets.m4 != null && compatible(targets.m4.getParameterTypes(), comp, service, session)) {
                targets.m4.invoke(conn, comp, service, session, Boolean.valueOf(dead));
                return 4;
            }
            if (targets.m3 != null && compatible(targets.m3.getParameterTypes(), comp, service)) {
                targets.m3.invoke(conn, comp, service, Boolean.valueOf(dead));
                return 3;
            }
            if (targets.m2 != null && compatible(targets.m2.getParameterTypes(), comp, service)) {
                targets.m2.invoke(conn, comp, service);
                return 2;
            }
        } catch (Throwable t) {
            t.printStackTrace();
        }
        return 0;
    }

    private static boolean compatible(Class<?>[] paramTypes, Object... args) {
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            if (arg != null && !paramTypes[i].isInstance(arg)) {
                return false;
            }
        }
        return true;
    }

    private static TargetMethods resolve(Class<?> cls) {
        TargetMethods cached = CACHE.get(cls);
        if (cached != null) return cached;

        TargetMethods built = new TargetMethods();
        Set<Class<?>> interfaces = new LinkedHashSet<Class<?>>();
        collectInterfaces(cls, interfaces);
        // 优先从公开接口查找，避免在私有实现类（如 LoadedApk$ServiceDispatcher$InnerConnection）上触发 IllegalAccessException
        for (Class<?> iface : interfaces) {
            scanMethods(iface.getMethods(), built);
        }
        scanMethods(cls.getMethods(), built);
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            scanMethods(c.getDeclaredMethods(), built);
        }
        TargetMethods prev = CACHE.putIfAbsent(cls, built);
        return prev != null ? prev : built;
    }

    private static void collectInterfaces(Class<?> type, Set<Class<?>> out) {
        for (Class<?> cur = type; cur != null; cur = cur.getSuperclass()) {
            for (Class<?> iface : cur.getInterfaces()) {
                if (out.add(iface)) {
                    collectInterfaces(iface, out);
                }
            }
        }
    }

    private static void scanMethods(Method[] methods, TargetMethods out) {
        for (Method m : methods) {
            if (Modifier.isStatic(m.getModifiers())) continue;
            if (!"connected".equals(m.getName())) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 4
                    && !p[0].isPrimitive()
                    && !p[1].isPrimitive()
                    && !p[2].isPrimitive()
                    && p[3] == boolean.class) {
                if (shouldReplace(out.m4, m)) {
                    out.m4 = prepare(m);
                }
            } else if (p.length == 3
                    && !p[0].isPrimitive()
                    && !p[1].isPrimitive()
                    && p[2] == boolean.class) {
                if (shouldReplace(out.m3, m)) {
                    out.m3 = prepare(m);
                }
            } else if (p.length == 2
                    && !p[0].isPrimitive()
                    && !p[1].isPrimitive()) {
                if (shouldReplace(out.m2, m)) {
                    out.m2 = prepare(m);
                }
            }
        }
    }

    private static boolean shouldReplace(Method current, Method candidate) {
        if (current == null) return true;
        boolean curSynth = current.isBridge() || current.isSynthetic();
        boolean candSynth = candidate.isBridge() || candidate.isSynthetic();
        return curSynth && !candSynth;
    }

    private static Method prepare(Method m) {
        if (!Modifier.isPublic(m.getModifiers()) || !Modifier.isPublic(m.getDeclaringClass().getModifiers())) {
            try {
                m.setAccessible(true);
            } catch (Throwable ignored) {
            }
        }
        return m;
    }

    private static final class TargetMethods {
        Method m4;
        Method m3;
        Method m2;
    }
}

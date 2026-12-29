package com.parallelspace.parallel_space;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 兼容 Android 9–17（含 OriginOS 7 / 澎湃 OS 4.0 / API 37）的 {@code ClientTransaction}
 * 与 {@code ProxyActivity} 诊断转发层。
 *
 * <p>Android 15–17（API 35–37）逐步将 {@code ClientTransaction.mActivityCallbacks} 与
 * {@code mLifecycleStateRequest} 合并进 {@code mTransactionItems}，并将活动令牌从
 * {@code ClientTransaction.mActivityToken} 移入事务项（如 {@code ActivityTransactionItem.mActivityToken} /
 * {@code getActivityToken()}）。旧版 Bcore {@code HCallbackProxy} 仅读取旧字段时，可能漏拦
 * {@code LaunchActivityItem} 导致直接拉起即销毁的 {@code ProxyActivity}（表现为点击分身即闪退），
 * 或在解析 token / {@code getTaskForActivity} 时抛出空指针异常。
 *
 * <p>本类不依赖任何 {@code android.*} 编译期类型，供 ASM 补丁直接调用，保持方法和类名稳定。
 */
public final class ClientTransactionCompat {
    static final String LAUNCH_ACTIVITY_ITEM_CLASS = "android.app.servertransaction.LaunchActivityItem";
    private static final int MAX_EMPTY_LIST_WARNS = 3;
    private static final int MAX_PROXY_FALLBACK_WARNS = 8;

    public interface DiagnosticSink {
        void log(String level, String msg);
    }

    private static volatile DiagnosticSink sSink;

    private static final ConcurrentHashMap<Class<?>, TxAccessors> TX_CACHE =
            new ConcurrentHashMap<Class<?>, TxAccessors>();
    private static final ConcurrentHashMap<Class<?>, ItemAccessors> ITEM_CACHE =
            new ConcurrentHashMap<Class<?>, ItemAccessors>();

    private static final AtomicBoolean LOGGED_TX_ITEMS_HIT = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_TOKEN_FROM_ITEM = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_TOKEN_NULL = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_TASK_ID_NULL = new AtomicBoolean(false);
    private static final AtomicInteger EMPTY_LIST_WARN_COUNT = new AtomicInteger(0);
    private static final AtomicInteger PROXY_FALLBACK_WARN_COUNT = new AtomicInteger(0);

    private ClientTransactionCompat() {}

    public static void setDiagnosticSink(DiagnosticSink sink) {
        sSink = sink;
    }

    /** 仅用于单元测试重置限频状态与诊断回调。 */
    static void resetForTest() {
        sSink = null;
        TX_CACHE.clear();
        ITEM_CACHE.clear();
        LOGGED_TX_ITEMS_HIT.set(false);
        LOGGED_TOKEN_FROM_ITEM.set(false);
        LOGGED_TOKEN_NULL.set(false);
        LOGGED_TASK_ID_NULL.set(false);
        EMPTY_LIST_WARN_COUNT.set(0);
        PROXY_FALLBACK_WARN_COUNT.set(0);
    }

    /**
     * Bcore {@code HCallbackProxy.getLaunchActivityItem} 补丁入口。
     * 先检查 {@code mTransactionItems} / {@code getTransactionItems()}，再回退旧版
     * {@code mActivityCallbacks} / {@code getCallbacks()}。
     */
    public static Object findLaunchActivityItem(Object clientTransaction) {
        return findLaunchActivityItem(clientTransaction, LAUNCH_ACTIVITY_ITEM_CLASS);
    }

    static Object findLaunchActivityItem(Object clientTransaction, String targetClassName) {
        if (clientTransaction == null || targetClassName == null || targetClassName.isEmpty()) {
            return null;
        }
        TxAccessors acc = resolveTx(clientTransaction.getClass());

        String txItemsSource = null;
        List<?> txItems = null;
        Object rawTxItemsField = readField(acc.mTransactionItems, clientTransaction);
        if (rawTxItemsField instanceof List<?>) {
            txItems = (List<?>) rawTxItemsField;
            txItemsSource = "field";
        } else {
            Object rawTxItemsGetter = invokeNoArg(acc.getTransactionItems, clientTransaction);
            if (rawTxItemsGetter instanceof List<?>) {
                txItems = (List<?>) rawTxItemsGetter;
                txItemsSource = "getter";
            }
        }

        List<?> callbacks = null;
        Object rawCallbacksField = readField(acc.mActivityCallbacks, clientTransaction);
        if (rawCallbacksField instanceof List<?>) {
            callbacks = (List<?>) rawCallbacksField;
        } else {
            Object rawCallbacksGetter = invokeNoArg(acc.getCallbacks, clientTransaction);
            if (rawCallbacksGetter instanceof List<?>) {
                callbacks = (List<?>) rawCallbacksGetter;
            }
        }

        if (txItems != null) {
            Object hit = scanForLaunchItem(txItems, targetClassName);
            if (hit != null) {
                boolean callbacksMissingOrWithoutHit = (callbacks == null || callbacks.isEmpty()
                        || scanForLaunchItem(callbacks, targetClassName) == null);
                if (callbacksMissingOrWithoutHit && LOGGED_TX_ITEMS_HIT.compareAndSet(false, true)) {
                    emit(
                            "INFO",
                            "hcb_tx_items_hit cls=" + hit.getClass().getName() + " source=" + txItemsSource);
                }
                return hit;
            }
        }

        if (callbacks != null) {
            Object hit = scanForLaunchItem(callbacks, targetClassName);
            if (hit != null) {
                return hit;
            }
        }

        if (txItems == null && callbacks == null) {
            if (EMPTY_LIST_WARN_COUNT.getAndIncrement() < MAX_EMPTY_LIST_WARNS) {
                emit(
                        "WARN",
                        "hcb_tx_empty_lists cls=" + clientTransaction.getClass().getName()
                                + " fields=" + acc.fieldSummary);
            }
        }
        return null;
    }

    /**
     * Bcore {@code HCallbackProxy.handleLaunchActivity} activity token 补丁入口。
     * Android 15–17 中 {@code LaunchActivityItem} 继承自 {@code ActivityTransactionItem}，
     * 自带 {@code mActivityToken} / {@code getActivityToken()}，优先于已废弃的
     * {@code ClientTransaction.mActivityToken}。
     */
    public static Object resolveActivityToken(Object clientTransaction, Object launchActivityItem) {
        Object itemToken = null;
        if (launchActivityItem != null) {
            ItemAccessors itemAcc = resolveItem(launchActivityItem.getClass());
            itemToken = invokeNoArg(itemAcc.getActivityToken, launchActivityItem);
            if (itemToken == null) {
                itemToken = readField(itemAcc.mActivityToken, launchActivityItem);
            }
        }

        Object txToken = null;
        if (clientTransaction != null) {
            TxAccessors txAcc = resolveTx(clientTransaction.getClass());
            txToken = readField(txAcc.mActivityToken, clientTransaction);
            if (txToken == null) {
                txToken = invokeNoArg(txAcc.getActivityToken, clientTransaction);
            }
        }

        if (itemToken != null) {
            if (txToken == null && LOGGED_TOKEN_FROM_ITEM.compareAndSet(false, true)) {
                emit("INFO", "hcb_token_from_item cls=" + launchActivityItem.getClass().getName());
            }
            return itemToken;
        }
        if (txToken != null) {
            return txToken;
        }

        if (LOGGED_TOKEN_NULL.compareAndSet(false, true)) {
            String txCls = clientTransaction != null ? clientTransaction.getClass().getName() : "null";
            String itemCls = launchActivityItem != null ? launchActivityItem.getClass().getName() : "null";
            emit("WARN", "hcb_token_null tx=" + txCls + " item=" + itemCls);
        }
        return null;
    }

    /**
     * 防止 {@code IActivityManager.getTaskForActivity} 返回 {@code null} 时自动拆箱抛出 {@code NullPointerException}。
     */
    public static int unboxTaskId(Integer taskId) {
        if (taskId != null) {
            return taskId.intValue();
        }
        if (LOGGED_TASK_ID_NULL.compareAndSet(false, true)) {
            emit("WARN", "hcb_task_id_null fallback=-1");
        }
        return -1;
    }

    /**
     * {@code ProxyActivity.onCreate} 兜底诊断入口：仅记录并绝对吞掉内部反射异常，不影响原生命周期。
     */
    public static void onProxyActivityFallback(Object activity) {
        try {
            if (PROXY_FALLBACK_WARN_COUNT.getAndIncrement() >= MAX_PROXY_FALLBACK_WARNS) {
                return;
            }
            String actCls = activity != null ? activity.getClass().getName() : "null";
            String hCb = readHCallbackClassName();
            emit("WARN", "hcb_proxy_fallback act=" + actCls + " hCallback=" + hCb);
        } catch (Throwable ignored) {
        }
    }

    private static String readHCallbackClassName() {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Method currentAt = atCls.getMethod("currentActivityThread");
            Object at = currentAt.invoke(null);
            if (at == null) return "unavailable";
            Field mHField = findField(at.getClass(), "mH");
            Object mH = readField(mHField, at);
            if (mH == null) return "unavailable";
            Field mCbField = findField(mH.getClass(), "mCallback");
            if (mCbField == null) return "unavailable";
            Object cb = mCbField.get(mH);
            return cb != null ? cb.getClass().getName() : "null";
        } catch (Throwable ignored) {
            return "unavailable";
        }
    }

    private static Object scanForLaunchItem(List<?> list, String targetClassName) {
        int size = list.size();
        for (int i = 0; i < size; i++) {
            Object item = list.get(i);
            if (isMatchingClassHierarchy(item, targetClassName)) {
                return item;
            }
        }
        return null;
    }

    private static boolean isMatchingClassHierarchy(Object obj, String targetClassName) {
        if (obj == null) return false;
        for (Class<?> cur = obj.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            if (targetClassName.equals(cur.getName())) {
                return true;
            }
        }
        return false;
    }

    private static void emit(String level, String msg) {
        DiagnosticSink sink = sSink;
        if (sink != null) {
            try {
                sink.log(level, msg);
            } catch (Throwable ignored) {
            }
        }
    }

    private static TxAccessors resolveTx(Class<?> cls) {
        TxAccessors cached = TX_CACHE.get(cls);
        if (cached != null) return cached;

        TxAccessors built = new TxAccessors();
        built.mTransactionItems = findField(cls, "mTransactionItems");
        built.getTransactionItems = findNoArgMethod(cls, "getTransactionItems");
        built.mActivityCallbacks = findField(cls, "mActivityCallbacks");
        built.getCallbacks = findNoArgMethod(cls, "getCallbacks");
        built.mActivityToken = findField(cls, "mActivityToken");
        built.getActivityToken = findNoArgMethod(cls, "getActivityToken");
        built.fieldSummary = collectFieldSummary(cls, 12);

        TxAccessors prev = TX_CACHE.putIfAbsent(cls, built);
        return prev != null ? prev : built;
    }

    private static ItemAccessors resolveItem(Class<?> cls) {
        ItemAccessors cached = ITEM_CACHE.get(cls);
        if (cached != null) return cached;

        ItemAccessors built = new ItemAccessors();
        built.getActivityToken = findNoArgMethod(cls, "getActivityToken");
        built.mActivityToken = findField(cls, "mActivityToken");

        ItemAccessors prev = ITEM_CACHE.putIfAbsent(cls, built);
        return prev != null ? prev : built;
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Method findNoArgMethod(Class<?> cls, String name) {
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Method m = cur.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Object readField(Field f, Object target) {
        if (f == null || target == null) return null;
        try {
            return f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeNoArg(Method m, Object target) {
        if (m == null || target == null) return null;
        try {
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String collectFieldSummary(Class<?> cls, int limit) {
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (Class<?> cur = cls; cur != null && cur != Object.class && count < limit; cur = cur.getSuperclass()) {
            try {
                Field[] fields = cur.getDeclaredFields();
                for (Field f : fields) {
                    if (count >= limit) break;
                    if (sb.length() > 0) sb.append(',');
                    sb.append(f.getName());
                    count++;
                }
            } catch (Throwable ignored) {
            }
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    private static final class TxAccessors {
        Field mTransactionItems;
        Method getTransactionItems;
        Field mActivityCallbacks;
        Method getCallbacks;
        Field mActivityToken;
        Method getActivityToken;
        String fieldSummary;
    }

    private static final class ItemAccessors {
        Method getActivityToken;
        Field mActivityToken;
    }
}

package com.parallelspace.parallel_space;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * ClientTransactionCompat 纯 Java 单元测试（不依赖 Android SDK）。
 */
public final class ClientTransactionCompatTest {
    private static int failed;

    private static class FakeActivityTransactionItem {
        private final Object mActivityToken;

        FakeActivityTransactionItem(Object token) {
            this.mActivityToken = token;
        }
    }

    private static class FakeLaunchActivityItem extends FakeActivityTransactionItem {
        FakeLaunchActivityItem(Object token) {
            super(token);
        }
    }

    private static final class FakeOemLaunchActivityItem extends FakeLaunchActivityItem {
        FakeOemLaunchActivityItem(Object token) {
            super(token);
        }
    }

    private static final class FakeGetterTokenLaunchItem {
        private final Object token;

        FakeGetterTokenLaunchItem(Object token) {
            this.token = token;
        }

        @SuppressWarnings("unused")
        public Object getActivityToken() {
            return token;
        }
    }

    private static final class FakeResumeActivityItem {
    }

    private static final class TxWithTransactionItemsField {
        @SuppressWarnings("unused")
        private final List<Object> mTransactionItems;
        @SuppressWarnings("unused")
        private final List<Object> mActivityCallbacks;
        @SuppressWarnings("unused")
        private final Object mActivityToken;

        TxWithTransactionItemsField(
                List<Object> transactionItems,
                List<Object> activityCallbacks,
                Object activityToken) {
            this.mTransactionItems = transactionItems;
            this.mActivityCallbacks = activityCallbacks;
            this.mActivityToken = activityToken;
        }
    }

    private static final class TxWithTransactionItemsGetter {
        private final List<Object> items;

        TxWithTransactionItemsGetter(List<Object> items) {
            this.items = items;
        }

        @SuppressWarnings("unused")
        public List<Object> getTransactionItems() {
            return items;
        }
    }

    private static final class TxLegacyCallbacksOnly {
        @SuppressWarnings("unused")
        private final List<Object> mActivityCallbacks;
        @SuppressWarnings("unused")
        private final Object mActivityToken;

        TxLegacyCallbacksOnly(List<Object> callbacks, Object token) {
            this.mActivityCallbacks = callbacks;
            this.mActivityToken = token;
        }
    }

    private static final class TxUnknownShape {
        @SuppressWarnings("unused")
        private final String mCustomPayload = "oem";
    }

    private static final class RecordingSink implements ClientTransactionCompat.DiagnosticSink {
        final List<String> entries = new ArrayList<String>();

        @Override
        public void log(String level, String msg) {
            entries.add(level + ":" + msg);
        }

        int countWithPrefix(String prefix) {
            int n = 0;
            for (String e : entries) {
                if (e.startsWith(prefix)) n++;
            }
            return n;
        }
    }

    public static void main(String[] args) {
        testTransactionItemsFieldAndSubclass();
        testTransactionItemsGetter();
        testLegacyCallbacksOnly();
        testNonLaunchTransactionSilent();
        testEmptyListsWarnRateLimited();
        testResolveActivityTokenPrecedenceAndFallback();
        testUnboxTaskId();
        testProxyActivityFallbackAndPublicNulls();

        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("ClientTransactionCompatTest ok");
    }

    private static void testTransactionItemsFieldAndSubclass() {
        ClientTransactionCompat.resetForTest();
        RecordingSink sink = new RecordingSink();
        ClientTransactionCompat.setDiagnosticSink(sink);

        String target = FakeLaunchActivityItem.class.getName();
        FakeLaunchActivityItem exact = new FakeLaunchActivityItem("tok-1");
        TxWithTransactionItemsField tx1 = new TxWithTransactionItemsField(
                Arrays.asList(new FakeResumeActivityItem(), exact), null, null);
        Object found1 = ClientTransactionCompat.findLaunchActivityItem(tx1, target);
        check(found1 == exact, "finds LaunchActivityItem in mTransactionItems when mActivityCallbacks is null");
        check(sink.countWithPrefix("INFO:hcb_tx_items_hit ") == 1, "logs hcb_tx_items_hit once");
        check(sink.entries.get(0).contains("source=field"), "logs source=field");

        FakeOemLaunchActivityItem sub = new FakeOemLaunchActivityItem("tok-2");
        TxWithTransactionItemsField tx2 = new TxWithTransactionItemsField(
                Collections.singletonList(sub), Collections.emptyList(), null);
        Object found2 = ClientTransactionCompat.findLaunchActivityItem(tx2, target);
        check(found2 == sub, "finds OEM subclass of LaunchActivityItem in mTransactionItems");
        check(sink.countWithPrefix("INFO:hcb_tx_items_hit ") == 1, "does not repeat hcb_tx_items_hit");
    }

    private static void testTransactionItemsGetter() {
        ClientTransactionCompat.resetForTest();
        RecordingSink sink = new RecordingSink();
        ClientTransactionCompat.setDiagnosticSink(sink);

        String target = FakeLaunchActivityItem.class.getName();
        FakeLaunchActivityItem item = new FakeLaunchActivityItem("tok-g");
        TxWithTransactionItemsGetter tx = new TxWithTransactionItemsGetter(Collections.singletonList(item));
        Object found = ClientTransactionCompat.findLaunchActivityItem(tx, target);
        check(found == item, "finds LaunchActivityItem via getTransactionItems()");
        check(sink.countWithPrefix("INFO:hcb_tx_items_hit ") == 1, "logs hcb_tx_items_hit via getter");
        check(sink.entries.get(0).contains("source=getter"), "logs source=getter");
    }

    private static void testLegacyCallbacksOnly() {
        ClientTransactionCompat.resetForTest();
        RecordingSink sink = new RecordingSink();
        ClientTransactionCompat.setDiagnosticSink(sink);

        String target = FakeLaunchActivityItem.class.getName();
        FakeLaunchActivityItem item = new FakeLaunchActivityItem(null);
        TxLegacyCallbacksOnly tx = new TxLegacyCallbacksOnly(Collections.singletonList(item), "legacy-tok");
        Object found = ClientTransactionCompat.findLaunchActivityItem(tx, target);
        check(found == item, "finds LaunchActivityItem in legacy mActivityCallbacks");
        check(sink.entries.isEmpty(), "legacy path emits no diagnostic noise");
    }

    private static void testNonLaunchTransactionSilent() {
        ClientTransactionCompat.resetForTest();
        RecordingSink sink = new RecordingSink();
        ClientTransactionCompat.setDiagnosticSink(sink);

        String target = FakeLaunchActivityItem.class.getName();
        TxWithTransactionItemsField tx = new TxWithTransactionItemsField(
                Collections.singletonList(new FakeResumeActivityItem()), null, null);
        Object found = ClientTransactionCompat.findLaunchActivityItem(tx, target);
        check(found == null, "returns null for non-launch transaction");
        check(sink.entries.isEmpty(), "does not log empty-list warning for normal non-launch transaction");
    }

    private static void testEmptyListsWarnRateLimited() {
        ClientTransactionCompat.resetForTest();
        RecordingSink sink = new RecordingSink();
        ClientTransactionCompat.setDiagnosticSink(sink);

        String target = FakeLaunchActivityItem.class.getName();
        TxUnknownShape unknown = new TxUnknownShape();
        for (int i = 0; i < 6; i++) {
            Object found = ClientTransactionCompat.findLaunchActivityItem(unknown, target);
            check(found == null, "unknown tx returns null");
        }
        check(sink.countWithPrefix("WARN:hcb_tx_empty_lists ") == 3, "rate-limits empty list warnings to 3");
        check(sink.entries.get(0).contains("mCustomPayload"), "includes field summary in empty list warn");
    }

    private static void testResolveActivityTokenPrecedenceAndFallback() {
        ClientTransactionCompat.resetForTest();
        RecordingSink sink = new RecordingSink();
        ClientTransactionCompat.setDiagnosticSink(sink);

        FakeOemLaunchActivityItem itemWithFieldToken = new FakeOemLaunchActivityItem("item-tok-field");
        TxWithTransactionItemsField txNullToken = new TxWithTransactionItemsField(null, null, null);
        Object tok1 = ClientTransactionCompat.resolveActivityToken(txNullToken, itemWithFieldToken);
        check("item-tok-field".equals(tok1), "resolves mActivityToken from LaunchActivityItem superclass");
        check(sink.countWithPrefix("INFO:hcb_token_from_item ") == 1, "logs hcb_token_from_item once");

        FakeGetterTokenLaunchItem itemWithGetter = new FakeGetterTokenLaunchItem("item-tok-getter");
        TxLegacyCallbacksOnly txLegacy = new TxLegacyCallbacksOnly(null, "tx-tok");
        Object tok2 = ClientTransactionCompat.resolveActivityToken(txLegacy, itemWithGetter);
        check("item-tok-getter".equals(tok2), "prefers item getActivityToken() over ClientTransaction token");

        FakeLaunchActivityItem itemNoToken = new FakeLaunchActivityItem(null);
        Object tok3 = ClientTransactionCompat.resolveActivityToken(txLegacy, itemNoToken);
        check("tx-tok".equals(tok3), "falls back to ClientTransaction.mActivityToken");

        Object tokNull = ClientTransactionCompat.resolveActivityToken(txNullToken, itemNoToken);
        check(tokNull == null, "returns null when both item and tx tokens are null");
        check(sink.countWithPrefix("WARN:hcb_token_null ") == 1, "logs hcb_token_null once");

        ClientTransactionCompat.resolveActivityToken(txNullToken, itemNoToken);
        check(sink.countWithPrefix("WARN:hcb_token_null ") == 1, "does not repeat hcb_token_null");
    }

    private static void testUnboxTaskId() {
        ClientTransactionCompat.resetForTest();
        RecordingSink sink = new RecordingSink();
        ClientTransactionCompat.setDiagnosticSink(sink);

        check(ClientTransactionCompat.unboxTaskId(Integer.valueOf(42)) == 42, "unboxes non-null task id");
        check(ClientTransactionCompat.unboxTaskId(null) == -1, "returns -1 for null task id");
        check(ClientTransactionCompat.unboxTaskId(null) == -1, "returns -1 repeatedly");
        check(sink.countWithPrefix("WARN:hcb_task_id_null ") == 1, "logs hcb_task_id_null once");
    }

    private static void testProxyActivityFallbackAndPublicNulls() {
        ClientTransactionCompat.resetForTest();
        RecordingSink sink = new RecordingSink();
        ClientTransactionCompat.setDiagnosticSink(sink);

        check(ClientTransactionCompat.findLaunchActivityItem(null) == null, "public entry handles null");
        check(ClientTransactionCompat.findLaunchActivityItem(new TxUnknownShape()) == null,
                "public entry handles unknown object");

        for (int i = 0; i < 12; i++) {
            ClientTransactionCompat.onProxyActivityFallback(new Object());
        }
        check(sink.countWithPrefix("WARN:hcb_proxy_fallback ") == 8,
                "records and rate-limits proxy fallback logs");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}

package com.parallelspace.parallel_space;

/**
 * 校验 ServiceConnectionCompat 对 Android 17 (4 参 IBinderSession)、Android 8–16 (3 参)
 * 与旧版 (2 参) 接收端的转发、组件回退和异常安全。不依赖 Android SDK。
 */
public final class ServiceConnectionCompatTest {
    public interface PublicApi37Conn {
        void connected(String comp, String binder, FakeSession session, boolean dead);
    }

    private interface PrivateApi37Conn {
        void connected(String comp, String binder, FakeSession session, boolean dead);
    }

    public static final class FakeSession {
        final String id;

        FakeSession(String id) {
            this.id = id;
        }
    }

    private static final class PrivateInnerApi37Conn implements PrivateApi37Conn {
        int calls;
        String lastComp;
        String lastBinder;
        FakeSession lastSession;
        boolean lastDead;

        @Override
        public void connected(String comp, String binder, FakeSession session, boolean dead) {
            calls++;
            lastComp = comp;
            lastBinder = binder;
            lastSession = session;
            lastDead = dead;
        }
    }

    private static final class PublicImplApi37Conn implements PublicApi37Conn {
        int calls;
        String lastComp;
        String lastBinder;
        FakeSession lastSession;
        boolean lastDead;

        @Override
        public void connected(String comp, String binder, FakeSession session, boolean dead) {
            calls++;
            lastComp = comp;
            lastBinder = binder;
            lastSession = session;
            lastDead = dead;
        }
    }

    public static final class Legacy3Conn {
        int calls;
        String lastComp;
        String lastBinder;
        boolean lastDead;

        public void connected(String comp, String binder, boolean dead) {
            calls++;
            lastComp = comp;
            lastBinder = binder;
            lastDead = dead;
        }
    }

    public static final class Legacy2Conn {
        int calls;
        String lastComp;
        String lastBinder;

        public void connected(String comp, String binder) {
            calls++;
            lastComp = comp;
            lastBinder = binder;
        }
    }

    public static final class ThrowingConn {
        int calls;

        public void connected(String comp, String binder, FakeSession session, boolean dead) {
            calls++;
            throw new IllegalStateException("remote dead");
        }

        public void connected(String comp, String binder, boolean dead) {
            calls++;
        }
    }

    public static void main(String[] args) {
        PublicImplApi37Conn pub37 = new PublicImplApi37Conn();
        FakeSession sess = new FakeSession("s1");
        int r1 = ServiceConnectionCompat.dispatch(pub37, "targetComp", "fallbackComp", "binder1", sess, true);
        check(r1 == 4, "public 4-arg arity");
        check(pub37.calls == 1, "public 4-arg calls");
        check("targetComp".equals(pub37.lastComp), "targetComp overrides fallback");
        check("binder1".equals(pub37.lastBinder), "binder forwarded");
        check(pub37.lastSession == sess, "session forwarded");
        check(pub37.lastDead, "dead forwarded");

        int rNullSession = ServiceConnectionCompat.dispatch(pub37, null, "fallbackComp", "binder2", null, false);
        check(rNullSession == 4, "null session still hits 4-arg");
        check(pub37.calls == 2, "public 4-arg second call");
        check("fallbackComp".equals(pub37.lastComp), "fallback used when target null");
        check(pub37.lastSession == null && !pub37.lastDead, "null session and dead=false");

        PrivateInnerApi37Conn priv37 = new PrivateInnerApi37Conn();
        int rPriv = ServiceConnectionCompat.dispatch(priv37, "targetPriv", "fb", "bPriv", sess, false);
        check(rPriv == 4, "private inner class 4-arg arity");
        check(priv37.calls == 1 && "targetPriv".equals(priv37.lastComp) && priv37.lastSession == sess,
                "private inner class invoked");

        Legacy3Conn conn3 = new Legacy3Conn();
        int r3 = ServiceConnectionCompat.dispatch(conn3, null, "fb3", "b3", sess, true);
        check(r3 == 3, "3-arg fallback arity");
        check(conn3.calls == 1 && "fb3".equals(conn3.lastComp) && "b3".equals(conn3.lastBinder) && conn3.lastDead,
                "3-arg values");

        Legacy2Conn conn2 = new Legacy2Conn();
        int r2 = ServiceConnectionCompat.dispatch(conn2, "t2", "fb2", "b2", null, false);
        check(r2 == 2, "2-arg fallback arity");
        check(conn2.calls == 1 && "t2".equals(conn2.lastComp) && "b2".equals(conn2.lastBinder),
                "2-arg values");

        int rNull = ServiceConnectionCompat.dispatch(null, "t", "fb", "b", sess, false);
        check(rNull == 0, "null receiver returns 0");

        ThrowingConn throwing = new ThrowingConn();
        int rErr = ServiceConnectionCompat.dispatch(throwing, "t", "fb", "b", sess, false);
        check(rErr == 0 && throwing.calls == 1, "exception caught without fallback double-invoke");

        ServiceConnectionCompat.connected(pub37, "pubEntry", null, "bEntry", sess, false);
        check(pub37.calls == 3 && "pubEntry".equals(pub37.lastComp), "public connected entry works");

        System.out.println("ServiceConnectionCompatTest ok");
    }

    private static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
    }
}

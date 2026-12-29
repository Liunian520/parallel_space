package com.parallelspace.parallel_space;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * API 24+ 兼容的纯 Java 文件原子写入、跨进程文件锁、inode 缓存戳与 Base64 工具。
 * 不使用 {@code java.nio.file.*} 与 {@code java.util.Base64}（均需 API 26+），不依赖 Android SDK 编译期类型。
 */
public final class FileIoCompat {
    private static final AtomicLong TEMP_SEQ = new AtomicLong(0L);
    private static final ConcurrentHashMap<String, Object> JVM_LOCKS = new ConcurrentHashMap<String, Object>();
    private static final char[] B64 =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    private static volatile boolean osInitDone;
    private static Method osStatMethod;
    private static Method osLstatMethod;
    private static Field stInoField;
    private static Field stModeField;
    private static Field stMtimField;
    private static Field tsSecField;
    private static Field tsNsecField;
    private static Method osIsLnkMethod;

    public interface LockAction<T> {
        T run();
    }

    private FileIoCompat() {}

    public static byte[] readAllBytes(File file) throws IOException {
        if (file == null) throw new IOException("null file");
        FileInputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(Math.max(file.length(), 256L), 65536L));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    public static void writeAtomic(File dest, byte[] bytes) throws IOException {
        if (dest == null || bytes == null) throw new IOException("invalid args");
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("mkdir failed: " + parent);
        }
        String name = dest.getName();
        File tmp = new File(parent, name + "." + TEMP_SEQ.incrementAndGet() + "." + System.nanoTime() + ".tmp");
        boolean committed = false;
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(bytes);
                out.flush();
                out.getFD().sync();
            } finally {
                out.close();
            }
            if (!tmp.renameTo(dest)) {
                if (!tmp.isFile() || tmp.length() != bytes.length) {
                    throw new IOException("staging file missing");
                }
                if (dest.exists() && !dest.delete()) {
                    throw new IOException("replace failed: " + dest);
                }
                if (!tmp.renameTo(dest)) {
                    throw new IOException("rename failed: " + dest);
                }
            }
            committed = true;
        } finally {
            if (!committed && tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    public static <T> T withFileLock(File lockFile, LockAction<T> action) {
        if (action == null) return null;
        if (lockFile == null) return action.run();
        File parent = lockFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            return action.run();
        }
        String key;
        try {
            key = lockFile.getCanonicalPath();
        } catch (IOException e) {
            key = lockFile.getAbsolutePath();
        }
        Object monitor = JVM_LOCKS.get(key);
        if (monitor == null) {
            Object fresh = new Object();
            Object prev = JVM_LOCKS.putIfAbsent(key, fresh);
            monitor = prev != null ? prev : fresh;
        }
        synchronized (monitor) {
            RandomAccessFile raf = null;
            FileChannel ch = null;
            FileLock lock = null;
            try {
                raf = new RandomAccessFile(lockFile, "rw");
                ch = raf.getChannel();
                lock = ch.lock();
                return action.run();
            } catch (IOException e) {
                return action.run();
            } finally {
                if (lock != null) {
                    try {
                        lock.release();
                    } catch (IOException ignored) {
                    }
                }
                if (ch != null) {
                    try {
                        ch.close();
                    } catch (IOException ignored) {
                    }
                }
                if (raf != null) {
                    try {
                        raf.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    public static String fileStamp(File f) {
        if (f == null || !f.isFile()) return "";
        long mtime = f.lastModified();
        long len = f.length();
        return mtime + ":" + len + ":" + statStamp(f);
    }

    public static boolean isSymlink(File f) {
        if (f == null) return false;
        Boolean osRes = lstatIsSymlink(f);
        if (osRes != null) return osRes.booleanValue();
        try {
            File parent = f.getParentFile();
            File canon = parent == null ? f : new File(parent.getCanonicalFile(), f.getName());
            return !canon.getCanonicalFile().equals(canon.getAbsoluteFile());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String encodeBase64(byte[] data) {
        if (data == null || data.length == 0) return "";
        StringBuilder sb = new StringBuilder(((data.length + 2) / 3) * 4);
        int i = 0;
        while (i < data.length) {
            int b0 = data[i++] & 0xFF;
            int hasB1 = i < data.length ? 1 : 0;
            int b1 = hasB1 != 0 ? (data[i++] & 0xFF) : 0;
            int hasB2 = i < data.length ? 1 : 0;
            int b2 = hasB2 != 0 ? (data[i++] & 0xFF) : 0;

            int triple = (b0 << 16) | (b1 << 8) | b2;
            sb.append(B64[(triple >>> 18) & 0x3F]);
            sb.append(B64[(triple >>> 12) & 0x3F]);
            sb.append(hasB1 != 0 ? B64[(triple >>> 6) & 0x3F] : '=');
            sb.append(hasB2 != 0 ? B64[triple & 0x3F] : '=');
        }
        return sb.toString();
    }

    private static void ensureOsInit() {
        if (osInitDone) return;
        synchronized (FileIoCompat.class) {
            if (osInitDone) return;
            try {
                Class<?> osClass = Class.forName("android.system.Os");
                Class<?> structStat = Class.forName("android.system.StructStat");
                Class<?> osConstants = Class.forName("android.system.OsConstants");
                osStatMethod = osClass.getMethod("stat", String.class);
                osLstatMethod = osClass.getMethod("lstat", String.class);
                stInoField = structStat.getField("st_ino");
                stModeField = structStat.getField("st_mode");
                osIsLnkMethod = osConstants.getMethod("S_ISLNK", int.class);
                try {
                    stMtimField = structStat.getField("st_mtim");
                    Class<?> timespec = Class.forName("android.system.StructTimespec");
                    tsSecField = timespec.getField("tv_sec");
                    tsNsecField = timespec.getField("tv_nsec");
                } catch (Throwable ignored) {
                    stMtimField = null;
                    tsSecField = null;
                    tsNsecField = null;
                }
            } catch (Throwable ignored) {
                osStatMethod = null;
                osLstatMethod = null;
                stInoField = null;
                stModeField = null;
                stMtimField = null;
                tsSecField = null;
                tsNsecField = null;
                osIsLnkMethod = null;
            }
            osInitDone = true;
        }
    }

    private static String statStamp(File f) {
        ensureOsInit();
        Method m = osStatMethod;
        Field inoF = stInoField;
        if (m == null || inoF == null) return "0";
        try {
            Object st = m.invoke(null, f.getAbsolutePath());
            if (st != null) {
                long ino = inoF.getLong(st);
                Field mtimF = stMtimField;
                Field secF = tsSecField;
                Field nsecF = tsNsecField;
                if (mtimF != null && secF != null && nsecF != null) {
                    Object ts = mtimF.get(st);
                    if (ts != null) {
                        return ino + ":" + secF.getLong(ts) + ":" + nsecF.getLong(ts);
                    }
                }
                return Long.toString(ino);
            }
        } catch (Throwable ignored) {
        }
        return "0";
    }

    private static Boolean lstatIsSymlink(File f) {
        ensureOsInit();
        Method m = osLstatMethod;
        Field modeF = stModeField;
        Method isLnk = osIsLnkMethod;
        if (m == null || modeF == null || isLnk == null) return null;
        try {
            Object st = m.invoke(null, f.getAbsolutePath());
            if (st != null) {
                int mode = modeF.getInt(st);
                Object res = isLnk.invoke(null, Integer.valueOf(mode));
                if (res instanceof Boolean) return (Boolean) res;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}

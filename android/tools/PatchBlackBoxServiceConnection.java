import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;

/**
 * 给 Bcore {@code ServiceConnectionDelegate} 补上 Android 17 (API 37 / 澎湃 OS 4.0)
 * 新增的 {@code connected(ComponentName, IBinder, IBinderSession, boolean)} 实现，
 * 并把 3 参/4 参统一转发到 {@code ServiceConnectionCompat.connected}。
 *
 * <p>可重复执行。用法：{@code java -cp asm-9.x.jar:asm-tree-9.x.jar:asm-analysis-9.x.jar:. PatchBlackBoxServiceConnection classes.jar}
 */
public final class PatchBlackBoxServiceConnection implements Opcodes {
    private static final String ENTRY = "top/niunaijun/blackbox/fake/delegate/ServiceConnectionDelegate.class";
    private static final String OWNER = "top/niunaijun/blackbox/fake/delegate/ServiceConnectionDelegate";
    private static final String COMPAT = "com/parallelspace/parallel_space/ServiceConnectionCompat";
    private static final String COMPAT_DESC =
            "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Z)V";
    private static final String METHOD = "connected";
    private static final String DESC3 = "(Landroid/content/ComponentName;Landroid/os/IBinder;Z)V";
    private static final String DESC4 =
            "(Landroid/content/ComponentName;Landroid/os/IBinder;Landroid/app/IBinderSession;Z)V";

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("usage: PatchBlackBoxServiceConnection <classes.jar>");
            System.exit(2);
        }
        Path jar = Path.of(args[0]);
        Path tmp = jar.resolveSibling(jar.getFileName() + ".svc.dir");
        deleteTree(tmp);
        Files.createDirectories(tmp);
        try {
            run(List.of("jar", "xf", jar.toAbsolutePath().toString(), ENTRY), tmp);
            Path classFile = tmp.resolve(ENTRY);
            byte[] in = Files.readAllBytes(classFile);
            byte[] out = patch(in);
            verify(out);
            Files.write(classFile, out);
            run(List.of("jar", "uf", jar.toAbsolutePath().toString(), ENTRY), tmp);
            System.out.println("patched " + ENTRY + " (" + in.length + " -> " + out.length + ")");
        } finally {
            deleteTree(tmp);
        }
    }

    static byte[] patch(byte[] in) {
        ClassReader cr = new ClassReader(in);
        ClassWriter cw = new ClassWriter(cr, 0);
        final int[] count3 = {0};
        final int[] count4 = {0};
        cr.accept(new ClassVisitor(ASM9, cw) {
            @Override
            public MethodVisitor visitMethod(
                    int access, String name, String desc, String signature, String[] exceptions) {
                if (METHOD.equals(name) && DESC3.equals(desc)) {
                    count3[0]++;
                    emitBody(super.visitMethod(access, name, desc, signature, exceptions), false);
                    return new MethodVisitor(ASM9) {};
                }
                if (METHOD.equals(name) && DESC4.equals(desc)) {
                    count4[0]++;
                    emitBody(super.visitMethod(access, name, desc, signature, exceptions), true);
                    return new MethodVisitor(ASM9) {};
                }
                return super.visitMethod(access, name, desc, signature, exceptions);
            }

            @Override
            public void visitEnd() {
                if (count4[0] == 0) {
                    emitBody(super.visitMethod(ACC_PUBLIC, METHOD, DESC4, null, null), true);
                }
                super.visitEnd();
            }
        }, 0);
        if (count3[0] != 1) {
            throw new IllegalStateException("expected 1 3-arg connected, got " + count3[0]);
        }
        if (count4[0] > 1) {
            throw new IllegalStateException("unexpected 4-arg connected count: " + count4[0]);
        }
        return cw.toByteArray();
    }

    private static void emitBody(MethodVisitor mv, boolean hasSession) {
        mv.visitCode();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitFieldInsn(GETFIELD, OWNER, "mConn", "Landroid/app/IServiceConnection;");
        mv.visitVarInsn(ALOAD, 0);
        mv.visitFieldInsn(GETFIELD, OWNER, "mComponentName", "Landroid/content/ComponentName;");
        mv.visitVarInsn(ALOAD, 1);
        mv.visitVarInsn(ALOAD, 2);
        if (hasSession) {
            mv.visitVarInsn(ALOAD, 3);
            mv.visitVarInsn(ILOAD, 4);
        } else {
            mv.visitInsn(ACONST_NULL);
            mv.visitVarInsn(ILOAD, 3);
        }
        mv.visitMethodInsn(INVOKESTATIC, COMPAT, METHOD, COMPAT_DESC, false);
        mv.visitInsn(RETURN);
        mv.visitMaxs(6, hasSession ? 5 : 4);
        mv.visitEnd();
    }

    private static void verify(byte[] bytes) throws Exception {
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, ClassReader.EXPAND_FRAMES);
        Analyzer<BasicValue> analyzer = new Analyzer<BasicValue>(new BasicInterpreter());
        for (MethodNode mn : cn.methods) {
            analyzer.analyze(cn.name, mn);
        }
    }

    private static void run(List<String> cmd, Path dir) throws Exception {
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).inheritIO().start();
        if (p.waitFor() != 0) throw new IllegalStateException(cmd.toString());
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (var walk = Files.walk(root)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
        }
    }
}

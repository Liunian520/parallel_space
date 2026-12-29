import java.nio.charset.StandardCharsets;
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
 * 给 Bcore {@code HCallbackProxy} 与 {@code ProxyActivity} 补上 Android 15–17（含 OriginOS 7）
 * 的 {@code ClientTransaction.mTransactionItems}、{@code LaunchActivityItem.mActivityToken}、
 * {@code getTaskForActivity} 空拆箱保护与 {@code ProxyActivity} 兜底诊断。
 *
 * <p>可重复执行。用法：{@code java -cp asm-9.x.jar:asm-tree-9.x.jar:asm-analysis-9.x.jar:. PatchBlackBoxHCallback classes.jar}
 */
public final class PatchBlackBoxHCallback implements Opcodes {
    private static final String HCALLBACK_ENTRY =
            "top/niunaijun/blackbox/fake/service/HCallbackProxy.class";
    private static final String PROXY_ACT_ENTRY =
            "top/niunaijun/blackbox/proxy/ProxyActivity.class";
    private static final String COMPAT =
            "com/parallelspace/parallel_space/ClientTransactionCompat";

    private static final String GET_LAUNCH_ITEM_NAME = "getLaunchActivityItem";
    private static final String GET_LAUNCH_ITEM_DESC = "(Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String HANDLE_LAUNCH_NAME = "handleLaunchActivity";
    private static final String HANDLE_LAUNCH_DESC = "(Ljava/lang/Object;)Z";
    private static final String PROXY_ON_CREATE_NAME = "onCreate";
    private static final String PROXY_ON_CREATE_DESC = "(Landroid/os/Bundle;)V";

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("usage: PatchBlackBoxHCallback <classes.jar>");
            System.exit(2);
        }
        Path jar = Path.of(args[0]);
        Path tmp = jar.resolveSibling(jar.getFileName() + ".hcb.dir");
        deleteTree(tmp);
        Files.createDirectories(tmp);
        try {
            run(List.of("jar", "xf", jar.toAbsolutePath().toString(), HCALLBACK_ENTRY, PROXY_ACT_ENTRY), tmp);

            Path hcbFile = tmp.resolve(HCALLBACK_ENTRY);
            byte[] hcbIn = Files.readAllBytes(hcbFile);
            byte[] hcbOut = patchHCallback(hcbIn);
            verify(hcbOut);
            Files.write(hcbFile, hcbOut);

            Path proxyFile = tmp.resolve(PROXY_ACT_ENTRY);
            byte[] proxyIn = Files.readAllBytes(proxyFile);
            byte[] proxyOut = patchProxyActivity(proxyIn);
            verify(proxyOut);
            Files.write(proxyFile, proxyOut);

            run(List.of("jar", "uf", jar.toAbsolutePath().toString(), HCALLBACK_ENTRY, PROXY_ACT_ENTRY), tmp);
            System.out.println("patched " + HCALLBACK_ENTRY + " (" + hcbIn.length + " -> " + hcbOut.length + ") and "
                    + PROXY_ACT_ENTRY + " (" + proxyIn.length + " -> " + proxyOut.length + ")");
        } finally {
            deleteTree(tmp);
        }
    }

    static byte[] patchHCallback(byte[] in) {
        if (contains(in, COMPAT)) {
            System.out.println("skip already patched " + HCALLBACK_ENTRY);
            return in;
        }
        ClassReader cr = new ClassReader(in);
        ClassWriter cw = new ClassWriter(cr, 0);
        final int[] getLaunchItemCount = {0};
        final int[] tokenPatchCount = {0};
        final int[] taskIdPatchCount = {0};

        cr.accept(new ClassVisitor(ASM9, cw) {
            @Override
            public MethodVisitor visitMethod(
                    int access, String name, String desc, String signature, String[] exceptions) {
                MethodVisitor baseMv = super.visitMethod(access, name, desc, signature, exceptions);
                if (GET_LAUNCH_ITEM_NAME.equals(name) && GET_LAUNCH_ITEM_DESC.equals(desc)) {
                    getLaunchItemCount[0]++;
                    baseMv.visitCode();
                    baseMv.visitVarInsn(ALOAD, 1);
                    baseMv.visitMethodInsn(
                            INVOKESTATIC,
                            COMPAT,
                            "findLaunchActivityItem",
                            "(Ljava/lang/Object;)Ljava/lang/Object;",
                            false);
                    baseMv.visitInsn(ARETURN);
                    baseMv.visitMaxs(1, 2);
                    baseMv.visitEnd();
                    return new MethodVisitor(ASM9) {};
                }
                if (HANDLE_LAUNCH_NAME.equals(name) && HANDLE_LAUNCH_DESC.equals(desc)) {
                    return new MethodVisitor(ASM9, baseMv) {
                        private boolean expectTaskIdUnbox = false;

                        @Override
                        public void visitMethodInsn(
                                int opcode, String owner, String mName, String mDesc, boolean isInterface) {
                            if (expectTaskIdUnbox) {
                                expectTaskIdUnbox = false;
                                if (opcode == INVOKEVIRTUAL
                                        && "java/lang/Integer".equals(owner)
                                        && "intValue".equals(mName)
                                        && "()I".equals(mDesc)) {
                                    taskIdPatchCount[0]++;
                                    super.visitMethodInsn(
                                            INVOKESTATIC,
                                            COMPAT,
                                            "unboxTaskId",
                                            "(Ljava/lang/Integer;)I",
                                            false);
                                    return;
                                }
                            }
                            if (opcode == INVOKEINTERFACE
                                    && "black/android/app/servertransaction/ClientTransactionContext".equals(owner)
                                    && "mActivityToken".equals(mName)
                                    && "()Landroid/os/IBinder;".equals(mDesc)) {
                                tokenPatchCount[0]++;
                                super.visitInsn(POP);
                                super.visitVarInsn(ALOAD, 1);
                                super.visitVarInsn(ALOAD, 2);
                                super.visitMethodInsn(
                                        INVOKESTATIC,
                                        COMPAT,
                                        "resolveActivityToken",
                                        "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                                        false);
                                super.visitTypeInsn(CHECKCAST, "android/os/IBinder");
                                return;
                            }
                            super.visitMethodInsn(opcode, owner, mName, mDesc, isInterface);
                            if (opcode == INVOKEINTERFACE
                                    && "black/android/app/IActivityManagerContext".equals(owner)
                                    && "getTaskForActivity".equals(mName)
                                    && "(Landroid/os/IBinder;Z)Ljava/lang/Integer;".equals(mDesc)) {
                                expectTaskIdUnbox = true;
                            }
                        }

                        @Override
                        public void visitInsn(int opcode) {
                            expectTaskIdUnbox = false;
                            super.visitInsn(opcode);
                        }

                        @Override
                        public void visitIntInsn(int opcode, int operand) {
                            expectTaskIdUnbox = false;
                            super.visitIntInsn(opcode, operand);
                        }

                        @Override
                        public void visitVarInsn(int opcode, int varIndex) {
                            expectTaskIdUnbox = false;
                            super.visitVarInsn(opcode, varIndex);
                        }

                        @Override
                        public void visitTypeInsn(int opcode, String type) {
                            expectTaskIdUnbox = false;
                            super.visitTypeInsn(opcode, type);
                        }

                        @Override
                        public void visitFieldInsn(int opcode, String owner, String fName, String fDesc) {
                            expectTaskIdUnbox = false;
                            super.visitFieldInsn(opcode, owner, fName, fDesc);
                        }

                        @Override
                        public void visitJumpInsn(int opcode, org.objectweb.asm.Label label) {
                            expectTaskIdUnbox = false;
                            super.visitJumpInsn(opcode, label);
                        }

                        @Override
                        public void visitLdcInsn(Object value) {
                            expectTaskIdUnbox = false;
                            super.visitLdcInsn(value);
                        }

                        @Override
                        public void visitMaxs(int maxStack, int maxLocals) {
                            super.visitMaxs(Math.max(maxStack, 4) + 2, maxLocals);
                        }
                    };
                }
                return baseMv;
            }
        }, 0);

        if (getLaunchItemCount[0] != 1) {
            throw new IllegalStateException("expected 1 getLaunchActivityItem, got " + getLaunchItemCount[0]);
        }
        if (tokenPatchCount[0] != 1) {
            throw new IllegalStateException("expected 1 mActivityToken patch, got " + tokenPatchCount[0]);
        }
        if (taskIdPatchCount[0] != 1) {
            throw new IllegalStateException("expected 1 unboxTaskId patch, got " + taskIdPatchCount[0]);
        }
        return cw.toByteArray();
    }

    static byte[] patchProxyActivity(byte[] in) {
        if (contains(in, COMPAT)) {
            System.out.println("skip already patched " + PROXY_ACT_ENTRY);
            return in;
        }
        ClassReader cr = new ClassReader(in);
        ClassWriter cw = new ClassWriter(cr, 0);
        final int[] proxyPatchCount = {0};

        cr.accept(new ClassVisitor(ASM9, cw) {
            @Override
            public MethodVisitor visitMethod(
                    int access, String name, String desc, String signature, String[] exceptions) {
                MethodVisitor baseMv = super.visitMethod(access, name, desc, signature, exceptions);
                if (PROXY_ON_CREATE_NAME.equals(name) && PROXY_ON_CREATE_DESC.equals(desc)) {
                    return new MethodVisitor(ASM9, baseMv) {
                        @Override
                        public void visitMethodInsn(
                                int opcode, String owner, String mName, String mDesc, boolean isInterface) {
                            super.visitMethodInsn(opcode, owner, mName, mDesc, isInterface);
                            if (opcode == INVOKESPECIAL
                                    && "android/app/Activity".equals(owner)
                                    && "onCreate".equals(mName)
                                    && "(Landroid/os/Bundle;)V".equals(mDesc)) {
                                proxyPatchCount[0]++;
                                super.visitVarInsn(ALOAD, 0);
                                super.visitMethodInsn(
                                        INVOKESTATIC,
                                        COMPAT,
                                        "onProxyActivityFallback",
                                        "(Ljava/lang/Object;)V",
                                        false);
                            }
                        }

                        @Override
                        public void visitMaxs(int maxStack, int maxLocals) {
                            super.visitMaxs(Math.max(maxStack + 1, 4), maxLocals);
                        }
                    };
                }
                return baseMv;
            }
        }, 0);

        if (proxyPatchCount[0] != 1) {
            throw new IllegalStateException("expected 1 ProxyActivity.onCreate patch, got " + proxyPatchCount[0]);
        }
        return cw.toByteArray();
    }

    private static void verify(byte[] bytes) throws Exception {
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, ClassReader.EXPAND_FRAMES);
        Analyzer<BasicValue> analyzer = new Analyzer<BasicValue>(new BasicInterpreter());
        for (MethodNode mn : cn.methods) {
            analyzer.analyze(cn.name, mn);
        }
    }

    private static boolean contains(byte[] data, String utf) {
        byte[] needle = utf.getBytes(StandardCharsets.UTF_8);
        outer:
        for (int i = 0; i + needle.length <= data.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) continue outer;
            }
            return true;
        }
        return false;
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

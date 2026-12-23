import com.android.build.api.instrumentation.AsmClassVisitorFactory;
import com.android.build.api.instrumentation.ClassContext;
import com.android.build.api.instrumentation.ClassData;
import com.android.build.api.instrumentation.InstrumentationParameters;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.HashSet;
import java.util.Set;

/**
 * Redirects the few JDK calls used by jadx that are missing on Android
 * (InputStream.readAllBytes is API 33+, Path.of is API 34+, java.awt never) to io.jadxdroid.Compat.
 * Also lets io.jadxdroid.Skip end the work on a class that takes too long.
 */
public abstract class JadxAndroidPatch implements AsmClassVisitorFactory<InstrumentationParameters.None> {
    static final String COMPAT = "io/jadxdroid/Compat";

    @Override
    public boolean isInstrumentable(ClassData data) {
        String n = data.getClassName();
        return n.startsWith("jadx.") && !n.startsWith("jadx.core.utils.android.Res9patch");
    }

    @Override
    public ClassVisitor createClassVisitor(ClassContext ctx, ClassVisitor next) {
        return new ClassVisitor(Opcodes.ASM9, next) {
            @Override
            public MethodVisitor visitMethod(int acc, String name, String desc, String sig, String[] ex) {
                MethodVisitor mv = super.visitMethod(acc, name, desc, sig, ex);
                String cls = ctx.getCurrentClassData().getClassName();
                if ((cls.equals("jadx.api.JadxDecompiler") && name.equals("load") && desc.equals("()V"))
                        || (cls.equals("jadx.core.dex.nodes.RootNode") && name.equals("runPreDecompileStage"))) {
                    mv = new Phases(mv);
                }
                mv = new Patch(mv);
                if (cls.equals("jadx.core.ProcessClass")) {
                    mv = new Process(mv);
                }
                return cls.startsWith("jadx.core.") ? new Loops(mv) : mv;
            }
        };
    }

    private static final String SKIP = "io/jadxdroid/Skip";

    /** Calls Skip.check() before every jump back, so each loop can be left. */
    static class Loops extends MethodVisitor {
        private final Set<Label> seen = new HashSet<>();

        Loops(MethodVisitor mv) {
            super(Opcodes.ASM9, mv);
        }

        @Override
        public void visitLabel(Label label) {
            seen.add(label);
            super.visitLabel(label);
        }

        @Override
        public void visitJumpInsn(int op, Label label) {
            if (seen.contains(label)) {
                super.visitMethodInsn(Opcodes.INVOKESTATIC, SKIP, "check", "()V", false);
            }
            super.visitJumpInsn(op, label);
        }
    }

    /** Sends the calls of the private ProcessClass.process through Skip, which keeps track of them. */
    static class Process extends MethodVisitor {
        Process(MethodVisitor mv) {
            super(Opcodes.ASM9, mv);
        }

        @Override
        public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
            if (owner.equals("jadx/core/ProcessClass") && name.equals("process") && desc.equals("(Ljadx/core/dex/nodes/ClassNode;Z)Ljadx/api/ICodeInfo;")) {
                super.visitMethodInsn(Opcodes.INVOKESTATIC, SKIP, name, "(Ljadx/core/ProcessClass;Ljadx/core/dex/nodes/ClassNode;Z)Ljadx/api/ICodeInfo;", false);
                return;
            }
            super.visitMethodInsn(op, owner, name, desc, itf);
        }
    }

    /** Reports the stages of JadxDecompiler.load() to io.jadxdroid.LoadLog. */
    static class Phases extends MethodVisitor {
        private static final String LOG = "io/jadxdroid/LoadLog";
        private static final Set<String> STAGES = Set.of("loadPlugins", "loadInputFiles", "loadClasses", "getResources", "loadResources",
                "finishClassLoad", "initClassPath", "runPreDecompileStage", "initPasses", "loadFinished");

        Phases(MethodVisitor mv) {
            super(Opcodes.ASM9, mv);
        }

        @Override
        public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
            boolean root = owner.equals("jadx/core/dex/nodes/RootNode");
            if (root && name.equals("<init>")) {
                phase("root");
            } else if ((root || owner.equals("jadx/api/JadxDecompiler")) && STAGES.contains(name)) {
                phase(name);
            } else if (owner.equals("jadx/core/dex/visitors/IDexTreeVisitor") && name.equals("init")) {
                super.visitInsn(Opcodes.DUP2); // visitor, root
                super.visitMethodInsn(Opcodes.INVOKESTATIC, LOG, "pass", "(Ljadx/core/dex/visitors/IDexTreeVisitor;Ljadx/core/dex/nodes/RootNode;)V", false);
            }
            super.visitMethodInsn(op, owner, name, desc, itf);
        }

        private void phase(String id) {
            super.visitVarInsn(Opcodes.ALOAD, 0);
            super.visitLdcInsn(id);
            super.visitMethodInsn(Opcodes.INVOKESTATIC, LOG, "phase", "(Ljadx/api/JadxDecompiler;Ljava/lang/String;)V", false);
        }

        @Override
        public void visitMaxs(int stack, int locals) {
            super.visitMaxs(stack + 2, locals);
        }
    }

    static class Patch extends MethodVisitor {
        Patch(MethodVisitor mv) {
            super(Opcodes.ASM9, mv);
        }

        private void redirect(String name, String desc) {
            super.visitMethodInsn(Opcodes.INVOKESTATIC, COMPAT, name, desc, false);
        }

        @Override
        public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
            if (op == Opcodes.INVOKEVIRTUAL && owner.startsWith("java/")) {
                String key = name + desc;
                if (key.equals("readAllBytes()[B")) {
                    redirect(name, "(Ljava/io/InputStream;)[B");
                    return;
                }
                if (key.equals("readNBytes(I)[B")) {
                    redirect(name, "(Ljava/io/InputStream;I)[B");
                    return;
                }
                if (key.equals("transferTo(Ljava/io/OutputStream;)J")) {
                    redirect(name, "(Ljava/io/InputStream;Ljava/io/OutputStream;)J");
                    return;
                }
            }
            String full = owner + "." + name + desc;
            switch (full) {
                case "java/util/zip/Inflater.setInput(Ljava/nio/ByteBuffer;)V":
                    redirect("setInput", "(Ljava/util/zip/Inflater;Ljava/nio/ByteBuffer;)V");
                    return;
                // Charset overloads are API 33+, the charset name overloads always existed
                case "java/io/ByteArrayOutputStream.toString(Ljava/nio/charset/Charset;)Ljava/lang/String;":
                case "java/io/PrintWriter.<init>(Ljava/io/File;Ljava/nio/charset/Charset;)V":
                    super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/nio/charset/Charset", "name", "()Ljava/lang/String;", false);
                    super.visitMethodInsn(op, owner, name, desc.replace("Ljava/nio/charset/Charset;", "Ljava/lang/String;"), itf);
                    return;
                case "java/io/PrintWriter.<init>(Ljava/io/OutputStream;ZLjava/nio/charset/Charset;)V":
                    super.visitInsn(Opcodes.POP); // the default charset is always UTF-8 on Android
                    super.visitMethodInsn(op, owner, name, "(Ljava/io/OutputStream;Z)V", itf);
                    return;
                default:
                    break;
            }
            if (name.equals("toArray") && desc.equals("(Ljava/util/function/IntFunction;)[Ljava/lang/Object;") && owner.startsWith("java/util/")
                    && !owner.startsWith("java/util/stream/")) {
                redirect("toArray", "(Ljava/util/Collection;Ljava/util/function/IntFunction;)[Ljava/lang/Object;");
                return;
            }
            if (owner.equals("java/nio/ByteBuffer") && desc.equals("(I)Ljava/nio/ByteBuffer;") && (name.equals("limit") || name.equals("position"))) {
                // return type was java.nio.Buffer before Android 9
                super.visitMethodInsn(op, owner, name, "(I)Ljava/nio/Buffer;", false);
                super.visitTypeInsn(Opcodes.CHECKCAST, "java/nio/ByteBuffer");
                return;
            }
            if (op == Opcodes.INVOKESTATIC && owner.equals("java/nio/file/Path") && name.equals("of")) {
                super.visitMethodInsn(op, desc.startsWith("(Ljava/net/URI") || desc.startsWith("(Ljava/lang/String") ? "java/nio/file/Paths" : owner,
                        "get", desc, false);
                return;
            }
            if (op == Opcodes.INVOKESTATIC && owner.equals("java/nio/file/Files")
                    && (name.equals("readString") || name.equals("writeString"))) {
                redirect(name, desc);
                return;
            }
            if (owner.equals("jadx/core/utils/android/Res9patchStreamDecoder") && name.equals("decode")) {
                redirect("decode9patch", "(Ljava/lang/Object;Ljava/io/InputStream;Ljava/io/OutputStream;)Z");
                return;
            }
            super.visitMethodInsn(op, owner, name, desc, itf);
        }
    }
}

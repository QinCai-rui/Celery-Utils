package xyz.qincai.celerycollision;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.MessageDigest;
import java.security.ProtectionDomain;
import java.util.HexFormat;
import java.util.jar.JarFile;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.nio.file.Files;

/** Patches only the exact Purpur 26.3 build 2662 class inspected for this change. */
public final class CollisionAgent {
    private static final String TARGET = "net/minecraft/world/entity/LivingEntity";
    private static final String SHA256 = "a01ccdcaa677ea84ba39940ce0956d720aec65b749f97679fb5e2bbd14a996d2";

    public static void premain(String args, Instrumentation instrumentation) throws Exception {
        // Paper loads server classes in a separate class loader that cannot see the
        // agent's system-loader classes. Both sides must resolve the same bridge.
        var bridgeJar = Files.createTempFile("celery-collision-bridge-", ".jar");
        bridgeJar.toFile().deleteOnExit();
        try (var output = new JarOutputStream(Files.newOutputStream(bridgeJar))) {
            for (String name : new String[] {"xyz/qincai/celerycollision/CollisionBridge.class", "xyz/qincai/celerycollision/CollisionBridge$1.class"}) {
                output.putNextEntry(new JarEntry(name));
                try (var input = CollisionAgent.class.getClassLoader().getResourceAsStream(name)) {
                    if (input == null) throw new IllegalStateException("Missing " + name);
                    input.transferTo(output);
                }
                output.closeEntry();
            }
        }
        instrumentation.appendToBootstrapClassLoaderSearch(new JarFile(bridgeJar.toFile()));
        instrumentation.addTransformer(new ClassFileTransformer() {
            @Override public byte[] transform(ClassLoader loader, String name, Class<?> type,
                                               ProtectionDomain domain, byte[] bytes) {
                if (!TARGET.equals(name)) return null;
                try {
                    byte[] result = patchSupported(bytes);
                    CollisionBridge.setActive();
                    System.out.println("[Celery collision agent] Patched Purpur 26.3 build 2662 pushing.");
                    return result;
                } catch (Exception e) {
                    System.err.println("[Celery collision agent] No patch applied: " + e);
                    return null;
                }
            }
        });
    }

    static byte[] patchSupported(byte[] bytes) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        if (!SHA256.equals(hash)) throw new IllegalStateException("Unsupported LivingEntity SHA-256: " + hash);
        return patch(bytes);
    }

    static byte[] patch(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] matches = {0};
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                MethodVisitor original = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (!name.equals("doPush") || !descriptor.equals("(Lnet/minecraft/world/entity/Entity;)V")) return original;
                matches[0]++;
                return new MethodVisitor(Opcodes.ASM9, original) {
                    @Override public void visitCode() {
                        super.visitCode();
                        Label normal = new Label();
                        super.visitVarInsn(Opcodes.ALOAD, 0);
                        super.visitVarInsn(Opcodes.ALOAD, 1);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, "xyz/qincai/celerycollision/CollisionBridge", "skip", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false);
                        super.visitJumpInsn(Opcodes.IFEQ, normal);
                        super.visitInsn(Opcodes.RETURN);
                        super.visitLabel(normal);
                        super.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
                    }
                };
            }
        }, 0);
        if (matches[0] != 1) throw new IllegalStateException("Expected exactly one doPush method");
        return writer.toByteArray();
    }
}

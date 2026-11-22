import org.objectweb.asm.*;
import java.io.*;
import java.util.zip.*;

public class PatchQuickJs {
    public static void main(String[] args) throws Exception {
        File jvmSrc = new File("D:/tools/.gradle/caches/modules-2/files-2.1/io.github.dokar3/quickjs-kt-jvm/1.0.18/b141244dfb8a389d62dec3ffba631fd9801571a0/quickjs-jvm.jar");
        File jvmDst = new File("D:/android_app/KaivoFlow/libs/quickjs-jvm-1.0.18.jar");
        patchJar(jvmSrc, jvmDst);
        System.out.println("Patched JVM JAR: " + jvmDst.length() + " bytes");

        File aarSrc = new File("D:/tools/.gradle/caches/modules-2/files-2.1/io.github.dokar3/quickjs-kt-android/1.0.18/903c0dbe36d52dec9b872fd873d6d5e0439a97a1/quickjs-release.aar");
        File aarDst = new File("D:/android_app/KaivoFlow/libs/quickjs-android-1.0.18.aar");
        patchAar(aarSrc, aarDst);
        System.out.println("Patched Android AAR: " + aarDst.length() + " bytes");
    }

    static void patchJar(File src, File dst) throws Exception {
        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(src));
             ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(dst))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                zos.putNextEntry(new ZipEntry(entry.getName()));
                byte[] bytes = zis.readAllBytes();
                if (entry.getName().endsWith(".class")) {
                    bytes = patchClassBytes(bytes);
                }
                zos.write(bytes);
                zos.closeEntry();
            }
            // Add SpillingKt.class
            zos.putNextEntry(new ZipEntry("kotlin/coroutines/jvm/internal/SpillingKt.class"));
            zos.write(generateSpillingKtClass());
            zos.closeEntry();
        }
    }

    static void patchAar(File src, File dst) throws Exception {
        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(src));
             ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(dst))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                zos.putNextEntry(new ZipEntry(entry.getName()));
                byte[] bytes = zis.readAllBytes();
                if (entry.getName().equals("classes.jar")) {
                    ByteArrayOutputStream innerOut = new ByteArrayOutputStream();
                    try (ZipInputStream innerZis = new ZipInputStream(new ByteArrayInputStream(bytes));
                         ZipOutputStream innerZos = new ZipOutputStream(innerOut)) {
                        ZipEntry innerEntry;
                        while ((innerEntry = innerZis.getNextEntry()) != null) {
                            innerZos.putNextEntry(new ZipEntry(innerEntry.getName()));
                            byte[] classBytes = innerZis.readAllBytes();
                            if (innerEntry.getName().endsWith(".class")) {
                                classBytes = patchClassBytes(classBytes);
                            }
                            innerZos.write(classBytes);
                            innerZos.closeEntry();
                        }
                        // Add SpillingKt.class
                        innerZos.putNextEntry(new ZipEntry("kotlin/coroutines/jvm/internal/SpillingKt.class"));
                        innerZos.write(generateSpillingKtClass());
                        innerZos.closeEntry();
                    }
                    bytes = innerOut.toByteArray();
                }
                zos.write(bytes);
                zos.closeEntry();
            }
        }
    }

    static byte[] generateSpillingKtClass() {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, "kotlin/coroutines/jvm/internal/SpillingKt", null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "nullOutSpilledVariable", "(Ljava/lang/Object;)Ljava/lang/Object;", null, null);
        mv.visitCode();
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(1, 1);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    static byte[] patchClassBytes(byte[] orig) {
        try {
            ClassReader cr = new ClassReader(orig);
            ClassWriter cw = new ClassWriter(0);
            ClassVisitor cv = new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                    AnnotationVisitor av = super.visitAnnotation(descriptor, visible);
                    if ("Lkotlin/Metadata;".equals(descriptor)) {
                        return new AnnotationVisitor(Opcodes.ASM9, av) {
                            @Override
                            public void visit(String name, Object value) {
                                if ("mv".equals(name) && value instanceof int[]) {
                                    super.visit(name, new int[]{2, 0, 0});
                                } else {
                                    super.visit(name, value);
                                }
                            }
                        };
                    }
                    return av;
                }

                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
                    return new MethodVisitor(Opcodes.ASM9, mv) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String mName, String mDesc, boolean isInterface) {
                            if (opcode == Opcodes.INVOKESTATIC && "kotlin/coroutines/jvm/internal/SpillingKt".equals(owner) && "nullOutSpilledVariable".equals(mName)) {
                                super.visitInsn(Opcodes.POP);
                                super.visitInsn(Opcodes.ACONST_NULL);
                                return;
                            }
                            if (opcode == Opcodes.INVOKESTATIC && isInterface) {
                                if ("kotlinx/coroutines/sync/Mutex".equals(owner)) {
                                    owner = "kotlinx/coroutines/sync/Mutex$DefaultImpls";
                                    isInterface = false;
                                } else if ("kotlinx/coroutines/Job".equals(owner)) {
                                    owner = "kotlinx/coroutines/Job$DefaultImpls";
                                    isInterface = false;
                                }
                            }
                            super.visitMethodInsn(opcode, owner, mName, mDesc, isInterface);
                        }
                    };
                }
            };
            cr.accept(cv, 0);
            return cw.toByteArray();
        } catch (Exception e) {
            e.printStackTrace();
            return orig;
        }
    }
}

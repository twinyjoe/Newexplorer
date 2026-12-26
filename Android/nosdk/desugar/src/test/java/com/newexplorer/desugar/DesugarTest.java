package com.newexplorer.desugar;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

public class DesugarTest {
    private static byte[] bytes(String name) throws Exception {
        try (InputStream in = DesugarTest.class.getResourceAsStream("/" + name + ".class")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (int b = in.read(); b >= 0; b = in.read()) out.write(b);
            return out.toByteArray();
        }
    }

    @Test
    public void aRewrittenClassGivesTheSameAnswers() throws Exception {
        Map<String, byte[]> all = new HashMap<>();
        String own = "com/newexplorer/desugar/Sample";
        for (String name : new String[] {own, own + "$Says", own + "$Copies", own + "$CopiesWhole"}) all.putAll(Desugar.classes(bytes(name)));
        assertTrue(all.size() > 18);
        for (byte[] made : all.values()) {
            new ClassReader(made).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    assertNotEquals("$deserializeLambda$", name);
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitInvokeDynamicInsn(String n, String d, Handle h, Object... args) {
                            throw new AssertionError(name + " still needs " + h);
                        }
                    };
                }
            }, 0);
        }
        ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                byte[] made = all.get(name.replace('.', '/') + ".class");
                if (made == null) return super.loadClass(name, resolve);
                Class<?> known = findLoadedClass(name);
                return known != null ? known : defineClass(name, made, 0, made.length);
            }
        };
        Supplier<?> sample = (Supplier<?>) loader.loadClass("com.newexplorer.desugar.Sample").getDeclaredConstructor().newInstance();
        List<Object> expected = new Sample().get();
        assertEquals(16, expected.size());
        assertEquals(expected, sample.get());
    }

    @Test(expected = IllegalStateException.class)
    public void aClassForANewerJavaStopsTheBuild() throws Exception {
        byte[] made = bytes("com/newexplorer/desugar/Sample");
        made[7] = 55;
        Desugar.classes(made);
    }
}

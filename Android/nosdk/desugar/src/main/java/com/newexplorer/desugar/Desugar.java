package com.newexplorer.desugar;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;

/**
 * Rewrites a JAR so that nothing in it needs {@code invokedynamic}.
 *
 * <p>Each lambda becomes two things. The class it is in gets a static method that does what the lambda does, so private
 * and inherited methods stay within reach. A small class beside it holds the captured values, has the interface, and
 * calls that method. Anything else that needs {@code invokedynamic} stops the build.
 */
public final class Desugar implements Opcodes {
    private static final String LAMBDAS = "java/lang/invoke/LambdaMetafactory";
    private static final int SERIALIZABLE = 1;
    private static final int MARKERS = 2;
    private static final int BRIDGES = 4;

    /** Classes that Android lacks, and the app's own ones that take their place. */
    private static final Map<String, String> REPLACED = new LinkedHashMap<>();

    static {
        REPLACED.put("java/rmi/MarshalException", "com/newexplorer/core/MarshalException");
        REPLACED.put("java/rmi/UnmarshalException", "com/newexplorer/core/UnmarshalException");
    }

    private Desugar() {
    }

    public static void main(String[] args) throws IOException {
        Path from = Paths.get(args[0]);
        Path to = Paths.get(args[1]);
        int count = 0;
        try (ZipFile in = new ZipFile(from.toFile());
             ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(to)))) {
            for (ZipEntry entry : Collections.list(in.entries())) {
                if (entry.isDirectory()) continue;
                byte[] bytes = read(in.getInputStream(entry));
                Map<String, byte[]> made = new LinkedHashMap<>();
                if (entry.getName().endsWith(".class")) made = classes(bytes);
                else made.put(entry.getName(), bytes);
                count += made.size() - 1;
                for (Map.Entry<String, byte[]> file : made.entrySet()) {
                    ZipEntry next = new ZipEntry(file.getKey());
                    // Without the time of day, the same input gives the same file.
                    next.setTime(315_532_800_000L);
                    out.putNextEntry(next);
                    out.write(file.getValue());
                    out.closeEntry();
                }
            }
        }
        System.out.println(count + " lambdas are plain classes now");
    }

    static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] part = new byte[1 << 16];
        for (int n = in.read(part); n >= 0; n = in.read(part)) out.write(part, 0, n);
        in.close();
        return out.toByteArray();
    }

    /** The class itself and one more for each of its lambdas, by their names in the JAR. */
    static Map<String, byte[]> classes(byte[] bytes) {
        Map<String, byte[]> made = new LinkedHashMap<>();
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassRemapper(new Owner(writer, made), new SimpleRemapper(REPLACED)), 0);
        Map<String, byte[]> all = new LinkedHashMap<>();
        all.put(reader.getClassName() + ".class", writer.toByteArray());
        all.putAll(made);
        return all;
    }

    private static final class Owner extends ClassVisitor {
        private final Map<String, byte[]> made;
        private final List<Lambda> lambdas = new ArrayList<>();
        private String name;
        private int version;
        private boolean isInterface;

        Owner(ClassVisitor next, Map<String, byte[]> made) {
            super(ASM9, next);
            this.made = made;
        }

        @Override
        public void visit(int version, int access, String name, String signature, String parent, String[] interfaces) {
            // Java 11's classes may use each other's private members with no method in between. Android can't.
            if ((version & 0xffff) > V1_8) throw new IllegalStateException(name + " is made for a Java newer than 8");
            this.version = version;
            this.name = name;
            isInterface = (access & ACC_INTERFACE) != 0;
            super.visit(version, access, name, signature, parent, interfaces);
        }

        @Override
        public MethodVisitor visitMethod(int access, String method, String descriptor, String signature, String[] exceptions) {
            // Only for lambdas that are written to a file. Android has no class for them, and nothing here writes one.
            if (method.equals("$deserializeLambda$")) return null;
            return new MethodVisitor(ASM9, super.visitMethod(access, method, descriptor, signature, exceptions)) {
                @Override
                public void visitInvokeDynamicInsn(String sam, String factory, Handle bootstrap, Object... args) {
                    if (!bootstrap.getOwner().equals(LAMBDAS)) {
                        throw new IllegalStateException(name + "." + method + " needs " + bootstrap.getOwner() + "." + bootstrap.getName());
                    }
                    Lambda lambda = new Lambda(name, isInterface, version, lambdas.size(), sam, factory, args);
                    lambdas.add(lambda);
                    super.visitMethodInsn(INVOKESTATIC, lambda.type, "create", factory, false);
                }

                @Override
                public void visitLdcInsn(Object value) {
                    if (value instanceof Handle || value instanceof org.objectweb.asm.ConstantDynamic) {
                        throw new IllegalStateException(name + "." + method + " loads a method handle");
                    }
                    super.visitLdcInsn(value);
                }
            };
        }

        @Override
        public void visitEnd() {
            for (Lambda lambda : lambdas) {
                lambda.body(cv);
                made.put(lambda.type + ".class", lambda.bytes());
            }
            super.visitEnd();
        }
    }

    private static final class Lambda {
        final String type;
        private final String owner;
        private final boolean ownerIsInterface;
        private final int version;
        private final String body;
        private final String sam;
        private final Type made;
        private final Type[] captured;
        private final Type samType;
        private final Handle target;
        private final Type real;
        private final Set<String> interfaces = new LinkedHashSet<>();
        private final Set<Type> bridges = new LinkedHashSet<>();

        Lambda(String owner, boolean ownerIsInterface, int version, int number, String sam, String factory, Object[] args) {
            this.owner = owner;
            this.ownerIsInterface = ownerIsInterface;
            this.version = version;
            this.sam = sam;
            type = owner + "$$Lambda$" + number;
            body = "nx$lambda$" + number;
            made = Type.getReturnType(factory);
            captured = Type.getArgumentTypes(factory);
            samType = (Type) args[0];
            target = (Handle) args[1];
            real = (Type) args[2];
            interfaces.add(made.getInternalName());
            if (args.length == 3) return;
            int flags = (Integer) args[3];
            int at = 4;
            // The code casts to it, though nothing here is ever written to a file.
            if ((flags & SERIALIZABLE) != 0) interfaces.add("java/io/Serializable");
            if ((flags & MARKERS) != 0) {
                int count = (Integer) args[at++];
                for (int i = 0; i < count; i++) interfaces.add(((Type) args[at++]).getInternalName());
            }
            if ((flags & BRIDGES) != 0) {
                int count = (Integer) args[at++];
                for (int i = 0; i < count; i++) bridges.add((Type) args[at++]);
            }
            bridges.remove(samType);
        }

        private String bodyType() {
            List<Type> all = new ArrayList<>(Arrays.asList(captured));
            all.addAll(Arrays.asList(real.getArgumentTypes()));
            return Type.getMethodDescriptor(real.getReturnType(), all.toArray(new Type[0]));
        }

        /** The method in the class of the lambda. It may call whatever that class may call. */
        void body(ClassVisitor out) {
            int access = ACC_STATIC | ACC_SYNTHETIC | (ownerIsInterface ? ACC_PUBLIC : 0);
            MethodVisitor m = out.visitMethod(access, body, bodyType(), null, null);
            m.visitCode();
            List<Type> wanted = new ArrayList<>();
            int tag = target.getTag();
            boolean creates = tag == H_NEWINVOKESPECIAL;
            Type result = Type.getReturnType(target.getDesc());
            if (creates) {
                result = Type.getObjectType(target.getOwner());
                m.visitTypeInsn(NEW, target.getOwner());
                m.visitInsn(DUP);
            } else if (tag == H_INVOKESPECIAL) {
                // Only the class itself may call its private methods and its parent's.
                wanted.add(Type.getObjectType(owner));
            } else if (tag != H_INVOKESTATIC) {
                wanted.add(Type.getObjectType(target.getOwner()));
            }
            wanted.addAll(Arrays.asList(Type.getArgumentTypes(target.getDesc())));
            Type[] given = Type.getArgumentTypes(bodyType());
            if (given.length != wanted.size()) throw new IllegalStateException(owner + "." + body + " has other arguments than " + target);
            int slot = 0;
            for (int i = 0; i < given.length; i++) {
                m.visitVarInsn(given[i].getOpcode(ILOAD), slot);
                slot += given[i].getSize();
                // A captured object already fits. A cast to a parent would even close the way to its protected methods.
                boolean fits = i < captured.length && !plain(given[i]) && !plain(wanted.get(i));
                if (!fits) convert(m, given[i], wanted.get(i));
            }
            int call;
            switch (tag) {
                case H_INVOKESTATIC: call = INVOKESTATIC; break;
                case H_INVOKEVIRTUAL: call = INVOKEVIRTUAL; break;
                case H_INVOKEINTERFACE: call = INVOKEINTERFACE; break;
                case H_INVOKESPECIAL: case H_NEWINVOKESPECIAL: call = INVOKESPECIAL; break;
                default: throw new IllegalStateException("A lambda of " + owner + " is a field");
            }
            m.visitMethodInsn(call, target.getOwner(), target.getName(), target.getDesc(), target.isInterface());
            finish(m, result, real.getReturnType());
        }

        /** The class with the interface. */
        byte[] bytes() {
            ClassWriter out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            out.visit(version, ACC_FINAL | ACC_SUPER | ACC_SYNTHETIC, type, null, "java/lang/Object", interfaces.toArray(new String[0]));
            for (int i = 0; i < captured.length; i++) out.visitField(ACC_PRIVATE | ACC_FINAL, "v" + i, captured[i].getDescriptor(), null, null);

            String start = Type.getMethodDescriptor(Type.VOID_TYPE, captured);
            MethodVisitor m = out.visitMethod(ACC_PRIVATE, "<init>", start, null, null);
            m.visitCode();
            m.visitVarInsn(ALOAD, 0);
            m.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
            int slot = 1;
            for (int i = 0; i < captured.length; i++) {
                m.visitVarInsn(ALOAD, 0);
                m.visitVarInsn(captured[i].getOpcode(ILOAD), slot);
                m.visitFieldInsn(PUTFIELD, type, "v" + i, captured[i].getDescriptor());
                slot += captured[i].getSize();
            }
            end(m, RETURN);

            m = out.visitMethod(ACC_STATIC, "create", Type.getMethodDescriptor(made, captured), null, null);
            m.visitCode();
            m.visitTypeInsn(NEW, type);
            m.visitInsn(DUP);
            slot = 0;
            for (Type value : captured) {
                m.visitVarInsn(value.getOpcode(ILOAD), slot);
                slot += value.getSize();
            }
            m.visitMethodInsn(INVOKESPECIAL, type, "<init>", start, false);
            end(m, ARETURN);

            method(out, samType, ACC_PUBLIC);
            for (Type bridge : bridges) method(out, bridge, ACC_PUBLIC | ACC_BRIDGE | ACC_SYNTHETIC);
            out.visitEnd();
            return out.toByteArray();
        }

        private void method(ClassVisitor out, Type shape, int access) {
            MethodVisitor m = out.visitMethod(access, sam, shape.getDescriptor(), null, null);
            m.visitCode();
            for (int i = 0; i < captured.length; i++) {
                m.visitVarInsn(ALOAD, 0);
                m.visitFieldInsn(GETFIELD, type, "v" + i, captured[i].getDescriptor());
            }
            Type[] given = shape.getArgumentTypes();
            Type[] wanted = real.getArgumentTypes();
            int slot = 1;
            for (int i = 0; i < given.length; i++) {
                m.visitVarInsn(given[i].getOpcode(ILOAD), slot);
                slot += given[i].getSize();
                convert(m, given[i], wanted[i]);
            }
            m.visitMethodInsn(INVOKESTATIC, owner, body, bodyType(), ownerIsInterface);
            finish(m, real.getReturnType(), shape.getReturnType());
        }

        private static void finish(MethodVisitor m, Type has, Type wants) {
            if (wants.getSort() == Type.VOID) {
                if (has.getSize() > 0) m.visitInsn(has.getSize() == 2 ? POP2 : POP);
            } else {
                convert(m, has, wants);
            }
            end(m, wants.getOpcode(IRETURN));
        }

        private static void end(MethodVisitor m, int last) {
            m.visitInsn(last);
            m.visitMaxs(0, 0);
            m.visitEnd();
        }
    }

    // MARK: From one type to another, as LambdaMetafactory does it

    private static boolean plain(Type type) {
        return type.getSort() < Type.ARRAY;
    }

    static void convert(MethodVisitor m, Type has, Type wants) {
        if (has.equals(wants)) return;
        if (plain(has) && plain(wants)) {
            widen(m, has, wants);
        } else if (plain(has)) {
            String box = box(has);
            m.visitMethodInsn(INVOKESTATIC, box, "valueOf", "(" + has.getDescriptor() + ")L" + box + ";", false);
        } else if (plain(wants)) {
            Type inside = unboxed(has);
            if (inside == null) {
                // The type says only "a number" or "an object", so the value itself has to be the right one.
                inside = wants;
                m.visitTypeInsn(CHECKCAST, box(wants));
            }
            m.visitMethodInsn(INVOKEVIRTUAL, box(inside), inside.getClassName() + "Value", "()" + inside.getDescriptor(), false);
            widen(m, inside, wants);
        } else if (!wants.getInternalName().equals("java/lang/Object")) {
            m.visitTypeInsn(CHECKCAST, wants.getInternalName());
        }
    }

    private static final Type[] PLAIN = {
        Type.BOOLEAN_TYPE, Type.CHAR_TYPE, Type.BYTE_TYPE, Type.SHORT_TYPE, Type.INT_TYPE, Type.FLOAT_TYPE, Type.LONG_TYPE, Type.DOUBLE_TYPE,
    };
    private static final String[] BOXES = {"Boolean", "Character", "Byte", "Short", "Integer", "Float", "Long", "Double"};

    private static String box(Type plain) {
        return "java/lang/" + BOXES[Arrays.asList(PLAIN).indexOf(plain)];
    }

    private static Type unboxed(Type box) {
        for (int i = 0; i < BOXES.length; i++) if (box.getInternalName().equals("java/lang/" + BOXES[i])) return PLAIN[i];
        return null;
    }

    private static void widen(MethodVisitor m, Type has, Type wants) {
        if (has.equals(wants)) return;
        int from = has.getSort();
        switch (wants.getSort()) {
            case Type.SHORT: case Type.INT:
                if (from < Type.INT && from != Type.BOOLEAN) return;
                break;
            case Type.LONG:
                if (from == Type.FLOAT || from == Type.DOUBLE) break;
                m.visitInsn(I2L);
                return;
            case Type.FLOAT:
                if (from == Type.DOUBLE) break;
                m.visitInsn(from == Type.LONG ? L2F : I2F);
                return;
            case Type.DOUBLE:
                m.visitInsn(from == Type.LONG ? L2D : from == Type.FLOAT ? F2D : I2D);
                return;
            default:
        }
        throw new IllegalStateException("A lambda turns " + has + " into " + wants);
    }
}

package com.yuan.intercept.weave;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.io.InputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;








public final class AllSuper {

    private AllSuper() {
    }

    public static byte[] apply(String className, byte[] bytes, ClassLoader loader) {
        return apply(className, bytes, loader, null);
    }

    public static byte[] apply(String className, byte[] bytes, ClassLoader loader, java.security.ProtectionDomain domain) {
        ClassNode node = new ClassNode(Opcodes.ASM9);
        new ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES);
        if (node.superName == null) {
            return null;
        }
        Map<String, ClassNode> hierarchy = new HashMap<>();
        boolean changed = false;
        for (var methods = node.methods.iterator(); methods.hasNext();) {
            MethodNode method = methods.next();
            if ("<init>".equals(method.name) || "<clinit>".equals(method.name)) {
                continue;
            }
            if ((method.access & Opcodes.ACC_ABSTRACT) != 0) {
                continue;
            }
            java.util.Set<String> creative = Registration.creative(node.name, method, domain);
            if ((method.access & Opcodes.ACC_NATIVE) != 0) {
                if (!creative.isEmpty()) {


                    method.access &= ~Opcodes.ACC_NATIVE;
                    method.instructions = emptyReturn(method);
                    method.maxStack = 2;
                    changed = true;
                }
                continue;
            }
            int parent = (method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) == 0
                    && (node.access & Opcodes.ACC_INTERFACE) == 0 ? callableSuper(node, method, loader, hierarchy) : 0;
            if (parent == 2) {


                methods.remove();
                changed = true;
                continue;
            }
            if (!creative.isEmpty()) {
                CreativeActions.restrict(node.name, method, creative);
                changed = true;
                continue;
            }
            if (Registration.keep(node.name, method, domain)
                    || Registration.forwardingEventAdapter(node, method)) continue;
            boolean forward = parent == 1;
            method.instructions = forward ? forward(node.superName, method) : emptyReturn(method);
            method.tryCatchBlocks = new java.util.ArrayList<>();
            method.localVariables = null;
            method.visibleLocalVariableAnnotations = null;
            method.invisibleLocalVariableAnnotations = null;
            method.maxStack = 8;
            changed = true;
        }
        if (!changed) {
            return null;
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static InsnList emptyReturn(MethodNode method) {
        InsnList body = new InsnList();
        Type result = Type.getReturnType(method.desc);
        switch (result.getSort()) {
            case Type.VOID -> { }
            case Type.LONG -> body.add(new InsnNode(Opcodes.LCONST_0));
            case Type.DOUBLE -> body.add(new InsnNode(Opcodes.DCONST_0));
            case Type.FLOAT -> body.add(new InsnNode(Opcodes.FCONST_0));
            case Type.ARRAY, Type.OBJECT -> body.add(new InsnNode(Opcodes.ACONST_NULL));
            default -> body.add(new InsnNode(Opcodes.ICONST_0));
        }
        body.add(new InsnNode(result.getOpcode(Opcodes.IRETURN)));
        return body;
    }


    private static InsnList forward(String superName, MethodNode method) {
        InsnList list = new InsnList();
        list.add(new VarInsnNode(Opcodes.ALOAD, 0));
        int slot = 1;
        for (Type argument : Type.getArgumentTypes(method.desc)) {
            switch (argument.getSort()) {
                case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT ->
                        list.add(new VarInsnNode(Opcodes.ILOAD, slot));
                case Type.FLOAT -> list.add(new VarInsnNode(Opcodes.FLOAD, slot));
                case Type.LONG -> list.add(new VarInsnNode(Opcodes.LLOAD, slot));
                case Type.DOUBLE -> list.add(new VarInsnNode(Opcodes.DLOAD, slot));
                default -> list.add(new VarInsnNode(Opcodes.ALOAD, slot));
            }
            slot += argument.getSize();
        }
        list.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, superName, method.name, method.desc, false));
        list.add(new InsnNode(Type.getReturnType(method.desc).getOpcode(Opcodes.IRETURN)));
        return list;
    }

    private static int callableSuper(ClassNode child, MethodNode candidate,
                                            ClassLoader loader, Map<String, ClassNode> hierarchy) {
        String cursor = child.superName;
        for (int depth = 0; cursor != null && depth < 256; depth++) {
            ClassNode parent = hierarchy.computeIfAbsent(cursor, name -> read(name, loader));
            for (MethodNode method : parent.methods) {
                if (!candidate.name.equals(method.name) || !candidate.desc.equals(method.desc)) {
                    continue;
                }


                if ((method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) != 0) {
                    return 0;
                }
                if ((method.access & Opcodes.ACC_ABSTRACT) != 0) return 3;
                if ((method.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0) {
                    return (method.access & Opcodes.ACC_FINAL) != 0 ? 2 : 1;
                }
                if (!packageName(child.name).equals(packageName(parent.name))) {
                    return 0;
                }
                try {

                    return Class.forName(parent.name.replace('/', '.'), false, loader).getClassLoader() == loader
                            ? ((method.access & Opcodes.ACC_FINAL) != 0 ? 2 : 1) : 0;
                } catch (ClassNotFoundException failure) {
                    throw new IllegalStateException("Cannot resolve superclass " + parent.name, failure);
                }
            }
            cursor = parent.superName;
        }
        return 0;
    }

    private static String packageName(String name) {
        int slash = name.lastIndexOf('/');
        return slash < 0 ? "" : name.substring(0, slash);
    }

    private static ClassNode read(String owner, ClassLoader loader) {
        try {
            String resource = owner + ".class";
            InputStream in = loader == null
                    ? ClassLoader.getSystemResourceAsStream(resource)
                    : loader.getResourceAsStream(resource);
            if (in == null) {
                throw new IllegalStateException("Missing superclass metadata: " + owner);
            }
            try (InputStream stream = in) {
                ClassNode node = new ClassNode(Opcodes.ASM9);
                new ClassReader(stream).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
                return node;
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot read superclass metadata: " + owner, failure);
        }
    }
}

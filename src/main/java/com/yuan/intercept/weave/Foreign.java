package com.yuan.intercept.weave;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.FieldInsnNode;
















public final class Foreign {

    private static final String SUN_UNSAFE = "sun/misc/Unsafe";
    private static final String JDK_UNSAFE = "jdk/internal/misc/Unsafe";
    private static final String LOOKUP = "java/lang/invoke/MethodHandles$Lookup";
    private static final String METHOD_HANDLES = "java/lang/invoke/MethodHandles";
    private static final String CLASS = "java/lang/Class";


    private static String withReceiver(String desc) {
        return desc.startsWith("(") ? "(Ljava/lang/Class;" + desc.substring(1) : desc;
    }
    private Foreign() {
    }

    public static byte[] apply(String className, byte[] bytes, ClassLoader loader) {
        ClassNode node = new ClassNode(Opcodes.ASM9);
        new ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES);
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if (method.instructions == null) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (insn instanceof FieldInsnNode field) {
                    if (field.getOpcode() == Opcodes.GETSTATIC
                            && (SUN_UNSAFE.equals(field.owner) || JDK_UNSAFE.equals(field.owner))) {
                        method.instructions.set(field, new InsnNode(Opcodes.ACONST_NULL));
                        changed = true;
                    } else if (field.getOpcode() == Opcodes.GETSTATIC
                            && LOOKUP.equals(field.owner) && "IMPL_LOOKUP".equals(field.name)) {
                        method.instructions.set(field, new InsnNode(Opcodes.ACONST_NULL));
                        changed = true;
                    }
                } else if (insn instanceof MethodInsnNode call) {
                    if (call.getOpcode() == Opcodes.INVOKESTATIC
                            && (SUN_UNSAFE.equals(call.owner) || JDK_UNSAFE.equals(call.owner))
                            && "getUnsafe".equals(call.name)) {
                        method.instructions.set(call, new InsnNode(Opcodes.ACONST_NULL));
                        changed = true;
                    } else if (call.getOpcode() == Opcodes.INVOKESTATIC
                            && METHOD_HANDLES.equals(call.owner) && "privateLookupIn".equals(call.name)) {
                        method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC,
                                "com/yuan/intercept/boot/BootBridge", "privateLookup",
                                call.desc, false));
                        changed = true;
                    } else if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                            && CLASS.equals(call.owner)
                            && ("getDeclaredField".equals(call.name) || "getField".equals(call.name))) {
                        String name = "getDeclaredField".equals(call.name) ? "declaredField" : "field";
                        method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC,
                                "com/yuan/intercept/boot/BootBridge", name, withReceiver(call.desc), false));
                        changed = true;
                    } else if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                            && CLASS.equals(call.owner)
                            && ("getDeclaredFields".equals(call.name) || "getFields".equals(call.name))) {
                        String name = "getDeclaredFields".equals(call.name) ? "declaredFields" : "fields";
                        method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC,
                                "com/yuan/intercept/boot/BootBridge", name, withReceiver(call.desc), false));
                        changed = true;
                    } else if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                            && CLASS.equals(call.owner)
                            && ("getDeclaredMethod".equals(call.name) || "getMethod".equals(call.name))) {
                        String name = "getDeclaredMethod".equals(call.name) ? "declaredMethod" : "method";
                        method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC,
                                "com/yuan/intercept/boot/BootBridge", name, withReceiver(call.desc), false));
                        changed = true;
                    } else if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                            && CLASS.equals(call.owner)
                            && ("getDeclaredConstructor".equals(call.name) || "getConstructor".equals(call.name))) {
                        String name = "getDeclaredConstructor".equals(call.name)
                                ? "declaredConstructor" : "constructor";
                        method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC,
                                "com/yuan/intercept/boot/BootBridge", name, withReceiver(call.desc), false));
                        changed = true;
                    } else if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                            && CLASS.equals(call.owner)
                            && ("getDeclaredConstructors".equals(call.name) || "getConstructors".equals(call.name))) {
                        String name = "getDeclaredConstructors".equals(call.name)
                                ? "declaredConstructors" : "constructors";
                        method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC,
                                "com/yuan/intercept/boot/BootBridge", name, withReceiver(call.desc), false));
                        changed = true;
                    } else if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                            && ("jdk/internal/reflect/ReflectionFactory".equals(call.owner)
                                || "sun/reflect/ReflectionFactory".equals(call.owner))
                            && "newConstructorForSerialization".equals(call.name)
                            && "(Ljava/lang/Class;Ljava/lang/reflect/Constructor;)Ljava/lang/reflect/Constructor;".equals(call.desc)) {
                        method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC,
                                "com/yuan/intercept/boot/BootBridge", "newSerializationConstructor",
                                "(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/reflect/Constructor;)Ljava/lang/reflect/Constructor;", false));
                        changed = true;
                    }
                }
            }
        }
        if (!changed) {
            return null;
        }
        ClassWriter writer = new ClassWriter(new ClassReader(bytes), ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }
}

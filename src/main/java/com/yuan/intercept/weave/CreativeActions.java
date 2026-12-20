package com.yuan.intercept.weave;

import java.util.Set;
import java.util.HashSet;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.AnalyzerAdapter;
import org.objectweb.asm.tree.*;


final class CreativeActions {
    private static final String TAB = "net/minecraft/world/item/CreativeModeTab";
    private static final String EVENT = "net/minecraftforge/event/BuildCreativeModeTabContentsEvent";
    private CreativeActions() { }

    static void restrict(String owner, MethodNode method, Set<String> actions) {


        for (AbstractInsnNode instruction : method.instructions) {
            if (instruction instanceof TypeInsnNode type && type.getOpcode() == Opcodes.NEW
                    && !constructible(type.desc)
                    || instruction.getOpcode() == Opcodes.MONITORENTER || instruction.getOpcode() == Opcodes.MONITOREXIT
                    || instruction.getOpcode() == Opcodes.JSR || instruction.getOpcode() == Opcodes.RET) {
                method.instructions = new InsnList();
                defaultValue(method.instructions, Type.getReturnType(method.desc));
                method.instructions.add(new InsnNode(Type.getReturnType(method.desc).getOpcode(Opcodes.IRETURN)));
                method.tryCatchBlocks.clear();
                method.localVariables = null;
                method.visibleLocalVariableAnnotations = null;
                method.invisibleLocalVariableAnnotations = null;
                return;
            }
        }
        Set<AbstractInsnNode> localArrayWrites = localArrayWrites(owner, method);
        Set<AbstractInsnNode> iconReferences = iconReferences(owner, method);
        for (AbstractInsnNode instruction : method.instructions.toArray()) {
            InsnList replacement = null;
            if (instruction instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                    && call.owner.equals("net/minecraftforge/registries/DeferredRegister") && call.name.equals("getEntries")
                    && call.desc.equals("()Ljava/util/Collection;")) {
                replacement = bridge("creativeEntries", "(Ljava/lang/Object;)Ljava/util/Collection;");
            } else if (instruction instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEINTERFACE
                    && Set.of("java/util/Collection", "java/util/List", "java/util/Set", "java/lang/Iterable").contains(call.owner)
                    && call.name.equals("iterator") && call.desc.equals("()Ljava/util/Iterator;")) {
                replacement = bridge("creativeIterator", "(Ljava/lang/Object;)Ljava/util/Iterator;");
            } else if (instruction instanceof InvokeDynamicInsnNode && iconReferences.contains(instruction)) {
                replacement = bridge("creativeIcon", "(Ljava/lang/Object;)Ljava/util/function/Supplier;");
            } else if (instruction instanceof MethodInsnNode call && !allowed(call, actions)) {
                replacement = discard(call.desc, call.getOpcode() != Opcodes.INVOKESTATIC);
            } else if (instruction instanceof InvokeDynamicInsnNode dynamic && !lambda(dynamic, actions)) {
                replacement = discard(dynamic.desc, false);
            } else if (instruction instanceof FieldInsnNode field
                    && (field.getOpcode() == Opcodes.PUTFIELD || field.getOpcode() == Opcodes.PUTSTATIC)) {
                replacement = new InsnList();
                replacement.add(new InsnNode(Type.getType(field.desc).getSize() == 2 ? Opcodes.POP2 : Opcodes.POP));
                if (field.getOpcode() == Opcodes.PUTFIELD) replacement.add(new InsnNode(Opcodes.POP));
            } else if (instruction.getOpcode() >= Opcodes.IASTORE && instruction.getOpcode() <= Opcodes.SASTORE
                    && !localArrayWrites.contains(instruction)) {
                replacement = new InsnList();
                replacement.add(new InsnNode(instruction.getOpcode() == Opcodes.LASTORE
                        || instruction.getOpcode() == Opcodes.DASTORE ? Opcodes.POP2 : Opcodes.POP));
                replacement.add(new InsnNode(Opcodes.POP2));
            }
            if (replacement != null) {
                method.instructions.insertBefore(instruction, replacement);
                method.instructions.remove(instruction);
            }
        }
    }

    private static InsnList bridge(String name, String descriptor) {
        InsnList code = new InsnList();
        code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge", name, descriptor, false));
        return code;
    }


    private static Set<AbstractInsnNode> iconReferences(String owner, MethodNode method) {
        Set<AbstractInsnNode> result = new HashSet<>();
        AbstractInsnNode[] current = {null};
        AnalyzerAdapter origins = new AnalyzerAdapter(Opcodes.ASM9, owner, method.access, method.name, method.desc, null) {
            @Override public void visitInvokeDynamicInsn(String name, String desc, Handle bootstrap, Object... arguments) {
                super.visitInvokeDynamicInsn(name, desc, bootstrap, arguments);
                if (current[0] instanceof InvokeDynamicInsnNode dynamic && vanillaIcon(dynamic)
                        && stack != null && !stack.isEmpty()) stack.set(stack.size() - 1, dynamic);
            }
            @Override public void visitMethodInsn(int opcode, String target, String name, String desc, boolean itf) {
                if (opcode == Opcodes.INVOKEVIRTUAL && target.equals(TAB + "$Builder")
                        && Set.of("icon", "m_257737_").contains(name)
                        && desc.equals("(Ljava/util/function/Supplier;)L" + TAB + "$Builder;")
                        && stack != null && !stack.isEmpty()
                        && stack.get(stack.size() - 1) instanceof InvokeDynamicInsnNode dynamic && vanillaIcon(dynamic)) result.add(dynamic);
                super.visitMethodInsn(opcode, target, name, desc, itf);
            }
        };
        try {
            for (AbstractInsnNode instruction : method.instructions) { current[0] = instruction; instruction.accept(origins); }
            return result;
        } catch (RuntimeException unsupported) { return Set.of(); }
    }

    private static boolean vanillaIcon(InvokeDynamicInsnNode dynamic) {
        Type[] capture = Type.getArgumentTypes(dynamic.desc);
        return dynamic.name.equals("get") && capture.length == 1 && capture[0].getSort() == Type.OBJECT
                && Type.getReturnType(dynamic.desc).getDescriptor().equals("Ljava/util/function/Supplier;")
                && dynamic.bsm.getTag() == Opcodes.H_INVOKESTATIC
                && dynamic.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory") && dynamic.bsm.getName().equals("metafactory")
                && !dynamic.bsm.isInterface()
                && dynamic.bsm.getDesc().equals("(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;")
                && dynamic.bsmArgs.length == 3
                && dynamic.bsmArgs[0] instanceof Type sam && sam.getDescriptor().equals("()Ljava/lang/Object;")
                && dynamic.bsmArgs[1] instanceof Handle target && target.getTag() == Opcodes.H_INVOKEVIRTUAL
                && !target.isInterface()
                && target.getOwner().equals("net/minecraft/world/item/Item")
                && Set.of("getDefaultInstance", "m_7968_").contains(target.getName())
                && target.getDesc().equals("()Lnet/minecraft/world/item/ItemStack;")
                && dynamic.bsmArgs[2] instanceof Type product && product.getDescriptor().equals("()Lnet/minecraft/world/item/ItemStack;");
    }


    private static Set<AbstractInsnNode> localArrayWrites(String owner, MethodNode method) {
        Set<AbstractInsnNode> writes = new HashSet<>();
        Object fresh = new Object();
        AbstractInsnNode[] current = {null};
        AnalyzerAdapter origins = new AnalyzerAdapter(Opcodes.ASM9, owner, method.access, method.name, method.desc, null) {
            @Override public void visitTypeInsn(int opcode, String type) {
                super.visitTypeInsn(opcode, type);
                if (opcode == Opcodes.ANEWARRAY && stack != null && !stack.isEmpty()) stack.set(stack.size() - 1, fresh);
            }
            @Override public void visitIntInsn(int opcode, int operand) {
                super.visitIntInsn(opcode, operand);
                if (opcode == Opcodes.NEWARRAY && stack != null && !stack.isEmpty()) stack.set(stack.size() - 1, fresh);
            }
            @Override public void visitMultiANewArrayInsn(String descriptor, int dimensions) {
                super.visitMultiANewArrayInsn(descriptor, dimensions);
                if (stack != null && !stack.isEmpty()) stack.set(stack.size() - 1, fresh);
            }
            @Override public void visitInsn(int opcode) {
                if (opcode >= Opcodes.IASTORE && opcode <= Opcodes.SASTORE && stack != null) {
                    int consumed = opcode == Opcodes.LASTORE || opcode == Opcodes.DASTORE ? 4 : 3;
                    if (stack.size() >= consumed && stack.get(stack.size() - consumed) == fresh) writes.add(current[0]);
                }
                super.visitInsn(opcode);
            }
        };
        try {
            for (AbstractInsnNode instruction : method.instructions) {
                current[0] = instruction;
                instruction.accept(origins);
            }
            return writes;
        } catch (RuntimeException unsupported) {

            return Set.of();
        }
    }

    private static boolean constructible(String owner) {
        return owner.equals(TAB + "$Builder") || owner.equals("net/minecraft/world/item/ItemStack")
                || owner.equals("net/minecraft/resources/ResourceLocation");
    }

    private static boolean allowed(MethodInsnNode call, Set<String> actions) {
        String owner = call.owner, name = call.name;
        if (actions.contains(owner + '#' + name + call.desc)) return true;
        if (name.equals("<init>")) return constructible(owner);
        if (owner.equals(TAB)) return name.equals("builder") || name.equals("m_257815_");
        if (owner.equals(TAB + "$Builder")) return Set.of("title", "m_257941_", "icon", "m_257737_",
                "displayItems", "m_257501_", "build", "m_257652_", "withTabsBefore", "withTabsAfter",
                "withBackgroundLocation", "withSlotColor", "withLabelColor", "withSearchBar").contains(name);
        if (owner.equals(TAB + "$Output")) return Set.of("accept", "acceptAll", "m_246326_", "m_246342_",
                "m_245282_", "m_246267_", "m_246233_", "m_246601_").contains(name);
        if (owner.equals(EVENT)) return Set.of("accept", "acceptAll", "m_246326_", "m_246342_", "m_246267_",
                "m_245282_", "m_246233_", "m_246601_", "getTab", "getTabKey", "getFlags",
                "hasPermissions", "getParameters").contains(name);
        if (owner.equals("net/minecraftforge/registries/RegistryObject")) return Set.of("get", "isPresent", "getId", "getKey").contains(name);
        if (owner.equals("net/minecraft/network/chat/Component")) return Set.of("literal", "translatable",
                "m_237113_", "m_237115_", "m_237110_").contains(name);
        if (owner.equals("net/minecraft/resources/ResourceKey")) return Set.of("location", "m_135782_", "equals").contains(name);
        if (owner.equals("net/minecraft/resources/ResourceLocation")) return Set.of("getNamespace", "m_135827_",
                "getPath", "m_135815_", "equals", "toString").contains(name);
        if (owner.equals("java/lang/String")) return Set.of("equals", "equalsIgnoreCase", "hashCode", "startsWith",
                "endsWith", "length", "isEmpty", "concat").contains(name);
        if (owner.equals("java/util/Objects")) return name.equals("equals") || name.equals("requireNonNull");
        if (owner.equals("java/util/List") || owner.equals("java/util/Set")) return name.equals("of") || name.equals("iterator");
        if (owner.equals("java/util/Arrays")) return name.equals("asList");
        return owner.equals("java/util/Iterator") && Set.of("hasNext", "next").contains(name);
    }

    private static boolean lambda(InvokeDynamicInsnNode dynamic, Set<String> actions) {
        if (!dynamic.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory")
                || !Set.of("metafactory", "altMetafactory").contains(dynamic.bsm.getName())) return false;
        boolean implementation = false;
        for (Object argument : dynamic.bsmArgs) if (argument instanceof Handle handle) {
            if (!actions.contains(handle.getOwner() + '#' + handle.getName() + handle.getDesc())) return false;
            implementation = true;
        }
        return implementation;
    }

    private static InsnList discard(String descriptor, boolean receiver) {
        InsnList result = new InsnList();
        Type[] arguments = Type.getArgumentTypes(descriptor);
        for (int index = arguments.length - 1; index >= 0; index--) {
            result.add(new InsnNode(arguments[index].getSize() == 2 ? Opcodes.POP2 : Opcodes.POP));
        }
        if (receiver) result.add(new InsnNode(Opcodes.POP));
        defaultValue(result, Type.getReturnType(descriptor));
        return result;
    }

    private static void defaultValue(InsnList body, Type type) {
        switch (type.getSort()) {
            case Type.VOID -> { }
            case Type.OBJECT, Type.ARRAY -> body.add(new InsnNode(Opcodes.ACONST_NULL));
            case Type.LONG -> body.add(new InsnNode(Opcodes.LCONST_0));
            case Type.FLOAT -> body.add(new InsnNode(Opcodes.FCONST_0));
            case Type.DOUBLE -> body.add(new InsnNode(Opcodes.DCONST_0));
            default -> body.add(new InsnNode(Opcodes.ICONST_0));
        }
    }
}

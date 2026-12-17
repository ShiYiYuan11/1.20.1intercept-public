package com.yuan.intercept.weave;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;


public final class RegistryCompatibilityPatches {
    private static final String BRIDGE = "com/yuan/intercept/boot/BootBridge";
    private static final String ORPHAN_MESSAGE = "Some intrusive holders were not registered:";
    private static final String FREEZE_CONTEXT = "registry:intrusive-holders";

    private RegistryCompatibilityPatches() { }

    public static boolean apply(ClassNode owner) {
        return switch (owner.name) {
            case "net/minecraftforge/registries/NamespacedWrapper" -> intrusiveFreezeFailure(owner);
            case "net/minecraftforge/registries/GameData$BlockCallbacks" -> blockStateCache(owner);
            default -> false;
        };
    }

    private static boolean intrusiveFreezeFailure(ClassNode owner) {
        int changed = 0;
        for (MethodNode method : owner.methods) {
            if (!(method.name.equals("freeze") || method.name.equals("m_203521_"))
                    || !method.desc.equals("()Lnet/minecraft/core/Registry;")) continue;
            for (AbstractInsnNode instruction : method.instructions.toArray()) {
                if (instruction.getOpcode() != Opcodes.ATHROW) continue;
                AbstractInsnNode previous = previousCode(instruction);
                if (!(previous instanceof MethodInsnNode constructor)
                        || constructor.getOpcode() != Opcodes.INVOKESPECIAL
                        || !constructor.owner.equals("java/lang/IllegalStateException")
                        || !constructor.name.equals("<init>")
                        || !constructor.desc.equals("(Ljava/lang/String;)V")
                        || !orphanMessage(previousCode(constructor))) continue;


                InsnList recovery = new InsnList();
                recovery.add(new LdcInsnNode(FREEZE_CONTEXT));
                recovery.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "ignoreFailure",
                        "(Ljava/lang/Throwable;Ljava/lang/String;)V", false));
                method.instructions.insertBefore(instruction, recovery);
                method.instructions.remove(instruction);
                changed++;
            }
        }
        if (changed != 1) throw new IllegalStateException("Expected one intrusive-holder freeze failure, found " + changed);
        return true;
    }

    private static boolean orphanMessage(AbstractInsnNode producer) {
        if (producer instanceof LdcInsnNode literal && literal.cst instanceof String message) {
            return message.startsWith(ORPHAN_MESSAGE);
        }
        if (producer instanceof InvokeDynamicInsnNode concat
                && concat.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory")
                && concat.bsm.getName().equals("makeConcatWithConstants")
                && concat.desc.endsWith(")Ljava/lang/String;")) {
            for (Object argument : concat.bsmArgs) {
                if (argument instanceof String recipe && recipe.startsWith(ORPHAN_MESSAGE)) return true;
            }
        }
        return false;
    }

    private static boolean blockStateCache(ClassNode owner) {
        int changed = 0;
        for (MethodNode method : owner.methods) {
            if (!method.name.equals("onBake") || !method.desc.equals(
                    "(Lnet/minecraftforge/registries/IForgeRegistryInternal;Lnet/minecraftforge/registries/RegistryManager;)V")) continue;
            for (AbstractInsnNode instruction : method.instructions.toArray()) {
                if (!(instruction instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKEVIRTUAL
                        || !call.owner.equals("net/minecraft/world/level/block/state/BlockState")
                        || !(call.name.equals("initCache") || call.name.equals("m_60611_"))
                        || !call.desc.equals("()V")) continue;
                method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "registryInitCache",
                        "(Ljava/lang/Object;)V", false));
                changed++;
            }
        }
        if (changed != 1) throw new IllegalStateException("Expected one registry block-state cache call, found " + changed);
        return true;
    }

    private static AbstractInsnNode previousCode(AbstractInsnNode instruction) {
        AbstractInsnNode previous = instruction == null ? null : instruction.getPrevious();
        while (previous != null && previous.getOpcode() < 0) previous = previous.getPrevious();
        return previous;
    }
}

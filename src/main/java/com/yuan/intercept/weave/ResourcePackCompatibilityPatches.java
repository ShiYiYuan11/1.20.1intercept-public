package com.yuan.intercept.weave;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;


public final class ResourcePackCompatibilityPatches {
    private static final String OWNER = "net/minecraftforge/resource/ResourcePackLoader";
    private static final String MOD_LIST = "net/minecraftforge/fml/ModList";
    private static final String FILE_INFO = "net/minecraftforge/forgespi/language/IModFileInfo";
    private static final String FILE = "net/minecraftforge/forgespi/locating/IModFile";
    private static final String BRIDGE = "com/yuan/intercept/boot/BootBridge";
    private static final String LIST = "()Ljava/util/List;";
    private static final String FILTER = "(Ljava/util/List;)Ljava/util/List;";
    private static final String MAP = "(Ljava/util/function/Function;)Ljava/util/stream/Stream;";
    private static final Handle METAFACTORY = new Handle(Opcodes.H_INVOKESTATIC,
            "java/lang/invoke/LambdaMetafactory", "metafactory",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                    + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;", false);

    private ResourcePackCompatibilityPatches() { }

    public static boolean apply(ClassNode owner) {
        if (!owner.name.equals(OWNER)) return false;
        MethodNode load = method(owner, "loadResourcePacks",
                "(Lnet/minecraft/server/packs/repository/PackRepository;Ljava/util/function/Function;)V");
        MethodNode sorter = method(owner, "getSorter", "()Ljava/util/Comparator;");
        MethodNode names = method(owner, "getPackNames", LIST);
        filterDeclaredFiles(load);
        filterDeclaredFiles(sorter);
        filterPackNames(names);
        return true;
    }

    private static MethodNode method(ClassNode owner, String name, String descriptor) {
        MethodNode result = null;
        for (MethodNode method : owner.methods) if (method.name.equals(name) && method.desc.equals(descriptor)) {
            if (result != null || (method.access & Opcodes.ACC_STATIC) == 0) {
                throw new IllegalStateException("Unexpected resource-pack method " + name + descriptor);
            }
            result = method;
        }
        if (result == null) throw new IllegalStateException("Missing resource-pack method " + name + descriptor);
        return result;
    }

    private static void filterDeclaredFiles(MethodNode method) {
        int count = 0;
        for (AbstractInsnNode instruction : method.instructions.toArray()) {
            if (!(instruction instanceof MethodInsnNode call) || !declaredFiles(call)) continue;
            if (!isFilter(nextCode(call))) method.instructions.insert(call, filterCall());
            count++;
        }
        if (count != 1) throw new IllegalStateException("Expected one mod-file list in " + method.name + ", found " + count);
    }

    private static void filterPackNames(MethodNode method) {
        MethodInsnNode original = null;
        for (AbstractInsnNode instruction : method.instructions) {
            if (!(instruction instanceof MethodInsnNode call)
                    || call.getOpcode() != Opcodes.INVOKEVIRTUAL || !call.owner.equals(MOD_LIST)
                    || !call.name.equals("applyForEachModFile") || !call.desc.equals(MAP)) continue;
            if (original != null) throw new IllegalStateException("Multiple pack-name file streams");
            original = call;
        }
        if (original == null) {

            int filters = 0, declarations = 0, extractors = 0;
            for (AbstractInsnNode instruction : method.instructions) {
                if (isFilter(instruction)) filters++;
                if (instruction instanceof MethodInsnNode call && declaredFiles(call)) declarations++;
                if (instruction instanceof InvokeDynamicInsnNode lambda) {
                    for (Object argument : lambda.bsmArgs) if (argument instanceof Handle handle
                            && handle.getOwner().equals(FILE_INFO) && handle.getName().equals("getFile")
                            && handle.getDesc().equals("()L" + FILE + ";")) extractors++;
                }
            }
            if (filters == 1 && declarations == 1 && extractors == 1) return;
            throw new IllegalStateException("Missing original pack-name file stream");
        }




        InsnList replacement = new InsnList();
        replacement.add(new InsnNode(Opcodes.SWAP));
        replacement.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, MOD_LIST, "getModFiles", LIST, false));
        replacement.add(filterCall());
        replacement.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/List", "stream", "()Ljava/util/stream/Stream;", true));
        replacement.add(new InvokeDynamicInsnNode("apply", "()Ljava/util/function/Function;", METAFACTORY,
                Type.getMethodType("(Ljava/lang/Object;)Ljava/lang/Object;"),
                new Handle(Opcodes.H_INVOKEINTERFACE, FILE_INFO, "getFile", "()L" + FILE + ";", true),
                Type.getMethodType("(L" + FILE_INFO + ";)L" + FILE + ";")));
        replacement.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/stream/Stream", "map", MAP, true));
        replacement.add(new InsnNode(Opcodes.SWAP));
        replacement.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/stream/Stream", "map", MAP, true));
        method.instructions.insertBefore(original, replacement);
        method.instructions.remove(original);
        method.maxStack = Math.max(method.maxStack, 3);
    }

    private static boolean declaredFiles(MethodInsnNode call) {
        return call.getOpcode() == Opcodes.INVOKEVIRTUAL && call.owner.equals(MOD_LIST)
                && call.name.equals("getModFiles") && call.desc.equals(LIST);
    }

    private static boolean isFilter(AbstractInsnNode instruction) {
        return instruction instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals(BRIDGE) && call.name.equals("resourceModFiles") && call.desc.equals(FILTER);
    }

    private static MethodInsnNode filterCall() {
        return new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "resourceModFiles", FILTER, false);
    }

    private static AbstractInsnNode nextCode(AbstractInsnNode instruction) {
        AbstractInsnNode next = instruction.getNext();
        while (next != null && next.getOpcode() < 0) next = next.getNext();
        return next;
    }
}

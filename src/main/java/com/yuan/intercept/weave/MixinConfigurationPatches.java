package com.yuan.intercept.weave;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;


public final class MixinConfigurationPatches {
    private static final String MIXINS = "org/spongepowered/asm/mixin/Mixins";
    private static final String MANAGER = "org/spongepowered/asm/launch/platform/MixinPlatformManager";
    private static final String ENVIRONMENT = "Lorg/spongepowered/asm/mixin/MixinEnvironment;";
    private static final String SOURCE = "Lorg/spongepowered/asm/mixin/extensibility/IMixinConfigSource;";
    private static final String CONFIG = "Lorg/spongepowered/asm/mixin/transformer/Config;";
    private static final String STRING = "Ljava/lang/String;";
    private static final Map<String, Set<String>> CONFIGURATION_METHODS = Map.of(
            "addConfigurations", Set.of("([" + STRING + ")V", "([" + STRING + SOURCE + ")V"),
            "addConfiguration", Set.of("(" + STRING + ")V", "(" + STRING + ENVIRONMENT + ")V",
                    "(" + STRING + SOURCE + ")V"),
            "createConfiguration", Set.of("(" + STRING + ENVIRONMENT + ")V",
                    "(" + STRING + ENVIRONMENT + SOURCE + ")V"),
            "registerConfiguration", Set.of("(" + CONFIG + ")V"));

    private MixinConfigurationPatches() { }

    public static boolean apply(ClassNode owner) {
        return switch (owner.name) {
            case MIXINS -> configurations(owner);
            case MANAGER -> platformConfigurations(owner);
            default -> false;
        };
    }

    private static boolean configurations(ClassNode owner) {
        Set<String> matchedNames = new HashSet<>();
        int count = 0;
        for (MethodNode method : owner.methods) {
            Set<String> descriptors = CONFIGURATION_METHODS.get(method.name);
            if (descriptors == null) continue;
            requireShape(method, descriptors, true);
            empty(method);
            matchedNames.add(method.name);
            count++;
        }


        if (!matchedNames.equals(CONFIGURATION_METHODS.keySet()) || (count != 5 && count != 6)) {
            throw new IllegalStateException("Unexpected Mixin configuration registration API: " + count + " methods");
        }
        return true;
    }

    private static boolean platformConfigurations(ClassNode owner) {
        int count = 0;
        Set<String> descriptors = Set.of("(" + STRING + ")V", "(" + STRING + SOURCE + ")V");
        for (MethodNode method : owner.methods) {
            if (!method.name.equals("addConfig")) continue;
            requireShape(method, descriptors, false);
            empty(method);
            count++;
        }
        if (count != 1) {
            throw new IllegalStateException("Unexpected Mixin platform configuration API: " + count + " methods");
        }
        return true;
    }

    private static void requireShape(MethodNode method, Set<String> descriptors, boolean isStatic) {
        if (!descriptors.contains(method.desc)
                || Type.getReturnType(method.desc).getSort() != Type.VOID
                || ((method.access & Opcodes.ACC_STATIC) != 0) != isStatic
                || (method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
            throw new IllegalStateException("Unsupported Mixin configuration method " + method.name + method.desc);
        }
    }

    private static void empty(MethodNode method) {
        InsnList body = new InsnList();
        body.add(new InsnNode(Opcodes.RETURN));
        method.instructions = body;
        method.tryCatchBlocks = new ArrayList<>();
        method.localVariables = null;
        method.visibleLocalVariableAnnotations = null;
        method.invisibleLocalVariableAnnotations = null;
        method.maxStack = 0;
        int slots = (method.access & Opcodes.ACC_STATIC) == 0 ? 1 : 0;
        for (Type argument : Type.getArgumentTypes(method.desc)) slots += argument.getSize();
        method.maxLocals = slots;
    }
}

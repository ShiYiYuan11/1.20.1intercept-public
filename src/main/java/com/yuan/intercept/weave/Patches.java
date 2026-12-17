package com.yuan.intercept.weave;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.ArrayList;


public final class Patches {

    private static final String SHUTDOWN = "java/lang/Shutdown";
    private static final String RUNTIME = "java/lang/Runtime";
    private static final String PROCESS_BUILDER = "java/lang/ProcessBuilder";
    private static final String INSTRUMENTATION_IMPL = "sun/instrument/InstrumentationImpl";
    private static final String HOTSPOT_VM = "sun/tools/attach/HotSpotVirtualMachine";
    private static final String SERVICE_LOADER_UTILS = "cpw/mods/modlauncher/util/ServiceLoaderUtils";
    private static final String MIXIN_LEGACY = "org/spongepowered/asm/launch/MixinLaunchPluginLegacy";
    private static final String EVENT_BUS = "net/minecraftforge/eventbus/EventBus";
    private static final String PHASE = "cpw/mods/modlauncher/serviceapi/ILaunchPluginService$Phase";

    private Patches() {
    }

    public static byte[] apply(String className, byte[] bytes, ClassLoader loader) {
        ClassNode node = new ClassNode(Opcodes.ASM9);
        new ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES);
        boolean changed = switch (className) {
            case SHUTDOWN -> shutdown(node);
            case RUNTIME -> runtime(node);
            case PROCESS_BUILDER -> processBuilder(node);
            case INSTRUMENTATION_IMPL -> instrumentation(node);
            case "java/lang/reflect/Field" -> reflectionFields(node);
            case "java/lang/reflect/Method" -> reflectionMethods(node);
            case "java/lang/reflect/Constructor" -> constructorResults(node);
            case "java/lang/invoke/MethodHandles" -> privateLookups(node);
            case "java/lang/invoke/MethodHandles$Lookup" -> capabilityLookups(node);
            case "sun/misc/Unsafe", "jdk/internal/misc/Unsafe" -> unsafeAccess(node);
            case HOTSPOT_VM -> hotspotVm(node);
            case SERVICE_LOADER_UTILS -> serviceLoaderUtils(node);
            case "cpw/mods/bootstraplauncher/BootstrapLauncher" -> bootstrapLayer(node);
            case "net/minecraftforge/fml/loading/moddiscovery/MinecraftLocator" -> platformPaths(node);
            case "net/minecraftforge/fml/loading/FMLLoader" -> forgeLifecycle(node);
            case "net/minecraftforge/fml/ModLoader" -> emptyModFiles(node);
            case "net/minecraftforge/registries/DeferredRegister" -> controlledCreativeRegistration(node);
            case "net/minecraftforge/common/ForgeHooks" -> controlledCreativeContents(node);
            case "net/minecraftforge/resource/ResourcePackLoader" -> ResourcePackCompatibilityPatches.apply(node);
            case "net/minecraftforge/registries/NamespacedWrapper",
                 "net/minecraftforge/registries/GameData$BlockCallbacks" -> RegistryCompatibilityPatches.apply(node);
            case "net/minecraftforge/fml/loading/ModDirTransformerDiscoverer" -> discoveryCandidates(node);
            case "net/minecraftforge/coremod/api/ASMAPI" -> publicFieldRedirect(node);
            case MIXIN_LEGACY -> mixin(node);
            case "org/spongepowered/asm/mixin/Mixins",
                 "org/spongepowered/asm/launch/platform/MixinPlatformManager" -> MixinConfigurationPatches.apply(node);
            case EVENT_BUS -> eventBus(node);
            case "net/minecraftforge/fml/DeferredWorkQueue" -> deferredFailures(node);
            case "net/minecraftforge/network/NetworkRegistry" -> optionalNetworkProtocols(node);
            case "net/minecraft/client/renderer/entity/EntityRenderDispatcher" -> externalEntityRendering(node);
            case "net/minecraft/world/item/ItemStack" -> itemModifiers(node, "getAttributeModifiers", "m_41638_");
            case "net/minecraft/world/item/Item",
                 "net/minecraft/world/item/SwordItem",
                 "net/minecraft/world/item/DiggerItem",
                 "net/minecraft/world/item/ArmorItem" -> itemModifiers(node, "getDefaultAttributeModifiers", "m_7167_");
            default -> CompatibilityPatches.apply(node);
        };
        if (!changed) {
            return null;
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static boolean forgeLifecycle(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if ((method.access & Opcodes.ACC_STATIC) == 0) continue;
            if (method.name.equals("beginModScan") && method.desc.equals("(Ljava/util/Map;)Ljava/util/List;")) {
                for (var instruction : method.instructions.toArray()) if (instruction.getOpcode() == Opcodes.ARETURN) {
                    InsnList tail = new InsnList();
                    tail.add(new InsnNode(Opcodes.DUP));
                    tail.add(new InsnNode(Opcodes.ACONST_NULL));
                    tail.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge",
                            "platformResources", "(Ljava/lang/Object;Ljava/lang/Object;)V", false));
                    method.instructions.insertBefore(instruction, tail);
                    changed = true;
                }
            } else if (method.name.equals("completeScan")
                    && method.desc.equals("(Lcpw/mods/modlauncher/api/IModuleLayerManager;)Ljava/util/List;")) {
                for (var instruction : method.instructions.toArray()) if (instruction.getOpcode() == Opcodes.ARETURN) {
                    InsnList tail = new InsnList();
                    tail.add(new InsnNode(Opcodes.DUP));
                    tail.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    tail.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge",
                            "platformResources", "(Ljava/lang/Object;Ljava/lang/Object;)V", false));
                    tail.add(new MethodInsnNode(Opcodes.INVOKESTATIC, node.name, "getLoadingModList",
                            "()Lnet/minecraftforge/fml/loading/LoadingModList;", false));
                    tail.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge",
                            "forgeFiles", "(Ljava/lang/Object;)V", false));

                    method.instructions.insertBefore(instruction, tail);
                    changed = true;
                }
            } else if (method.name.equals("beforeStart") && method.desc.equals("(Ljava/lang/ModuleLayer;)V")) {
                InsnList head = new InsnList();
                head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, node.name, "getLoadingModList",
                        "()Lnet/minecraftforge/fml/loading/LoadingModList;", false));
                head.add(new VarInsnNode(Opcodes.ALOAD, 0));
                head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge",
                        "forgeLayer", "(Ljava/lang/Object;Ljava/lang/ModuleLayer;)V", false));
                method.instructions.insert(head);
                changed = true;
            }
        }
        return changed;
    }

    private static boolean bootstrapLayer(ClassNode node) {
        int changed = 0;
        for (MethodNode method : node.methods) {
            if (!method.name.equals("main") || !method.desc.equals("([Ljava/lang/String;)V")) continue;
            for (var instruction : method.instructions.toArray()) if (instruction instanceof MethodInsnNode call
                    && call.owner.equals("java/lang/ModuleLayer$Controller") && call.name.equals("layer")
                    && call.desc.equals("()Ljava/lang/ModuleLayer;")) {
                InsnList capture = new InsnList();
                capture.add(new InsnNode(Opcodes.DUP));
                capture.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge",
                        "bootstrapLayer", "(Ljava/lang/ModuleLayer;)V", false));
                method.instructions.insert(call, capture);
                changed++;
            }
        }
        if (changed != 1) throw new IllegalStateException("Expected one actual bootstrap layer, found " + changed);
        return true;
    }

    private static boolean platformPaths(ClassNode node) {
        int changed = 0;
        for (MethodNode method : node.methods) {
            if (!method.name.equals("scanMods") || !method.desc.equals("()Ljava/util/List;")) continue;
            for (var instruction : method.instructions.toArray()) if (instruction instanceof MethodInsnNode call
                    && call.owner.equals("net/minecraftforge/fml/loading/targets/CommonLaunchHandler")
                    && call.name.equals("getMinecraftPaths") && call.desc.equals(
                    "()Lnet/minecraftforge/fml/loading/targets/CommonLaunchHandler$LocatedPaths;")) {
                InsnList capture = new InsnList();
                capture.add(new InsnNode(Opcodes.DUP));
                capture.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge",
                        "platformPaths", "(Ljava/lang/Object;)V", false));
                method.instructions.insert(call, capture);
                changed++;
            }
        }
        if (changed != 1) throw new IllegalStateException("Expected one actual selected platform path result, found " + changed);
        return true;
    }

    private static boolean controlledCreativeRegistration(ClassNode node) {
        int changed = 0;
        for (MethodNode method : node.methods) {
            if (!method.name.equals("register") || !method.desc.equals(
                    "(Ljava/lang/String;Ljava/util/function/Supplier;)Lnet/minecraftforge/registries/RegistryObject;")) continue;
            if ((method.access & Opcodes.ACC_STATIC) != 0) throw new IllegalStateException("Unexpected static registry action");
            InsnList head = new InsnList();
            head.add(new VarInsnNode(Opcodes.ALOAD, 0));
            head.add(new VarInsnNode(Opcodes.ALOAD, 1));
            head.add(new VarInsnNode(Opcodes.ALOAD, 2));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge", "creativeTabSupplier",
                    "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/Object;)Ljava/util/function/Supplier;", false));
            head.add(new VarInsnNode(Opcodes.ASTORE, 2));
            method.instructions.insert(head);
            changed++;
        }
        if (changed != 1) throw new IllegalStateException("Expected one deferred registration action, found " + changed);
        return true;
    }

    private static boolean controlledCreativeContents(ClassNode node) {
        String[] arguments = {"net/minecraft/world/item/CreativeModeTab", "net/minecraft/resources/ResourceKey",
                "net/minecraft/world/item/CreativeModeTab$DisplayItemsGenerator",
                "net/minecraft/world/item/CreativeModeTab$ItemDisplayParameters", "net/minecraft/world/item/CreativeModeTab$Output"};
        String descriptor = "(" + java.util.Arrays.stream(arguments).map(type -> "L" + type + ";").collect(java.util.stream.Collectors.joining()) + ")V";
        int changed = 0;
        for (MethodNode method : node.methods) {
            if (!method.name.equals("onCreativeModeTabBuildContents") || !method.desc.equals(descriptor)) continue;
            if ((method.access & Opcodes.ACC_STATIC) == 0) throw new IllegalStateException("Unexpected instance creative-content hook");
            InsnList head = new InsnList();
            var original = new org.objectweb.asm.tree.LabelNode();
            head.add(new VarInsnNode(Opcodes.ALOAD, 4));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge", "creativeOutputAllowed",
                    "(Ljava/lang/Object;)Z", false));
            head.add(new org.objectweb.asm.tree.JumpInsnNode(Opcodes.IFNE, original));
            head.add(new InsnNode(Opcodes.RETURN));
            head.add(original);
            head.add(new FrameNode(Opcodes.F_NEW, arguments.length, arguments, 0, new Object[0]));
            method.instructions.insert(head);
            changed++;
        }
        if (changed != 1) throw new IllegalStateException("Expected one Forge creative-content hook, found " + changed);
        return true;
    }

    private static boolean emptyModFiles(ClassNode node) {
        int changed = 0;
        for (MethodNode method : node.methods) {
            if (!method.name.equals("buildMods")
                    || !method.desc.equals("(Lnet/minecraftforge/forgespi/locating/IModFile;)Ljava/util/List;")) continue;
            if ((method.access & Opcodes.ACC_STATIC) != 0) throw new IllegalStateException("Unexpected static mod builder");
            InsnList head = new InsnList();
            var original = new org.objectweb.asm.tree.LabelNode();
            head.add(new VarInsnNode(Opcodes.ALOAD, 1));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge", "skipEmptyModFile",
                    "(Ljava/lang/Object;)Z", false));
            head.add(new org.objectweb.asm.tree.JumpInsnNode(Opcodes.IFEQ, original));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/util/Collections", "emptyList", "()Ljava/util/List;", false));
            head.add(new InsnNode(Opcodes.ARETURN));
            head.add(original);
            head.add(new FrameNode(Opcodes.F_NEW, 2, new Object[]{node.name,
                    "net/minecraftforge/forgespi/locating/IModFile"}, 0, new Object[0]));
            method.instructions.insert(head);
            changed++;
        }
        if (changed != 1) throw new IllegalStateException("Expected one Forge mod-file builder, found " + changed);
        return true;
    }

    private static boolean externalEntityRendering(ClassNode node) {
        String getter = null;
        for (MethodNode method : node.methods) if ((method.name.equals("getRenderer") || method.name.equals("m_114382_"))
                && method.desc.equals("(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;")) getter = method.name;
        if (getter == null) return false;
        boolean changed = false;
        for (MethodNode method : node.methods) if ((method.name.equals("render") || method.name.equals("m_114384_"))
                && method.desc.equals("(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V")) {
            InsnList head = new InsnList();
            head.add(new VarInsnNode(Opcodes.ALOAD, 1));
            head.add(new VarInsnNode(Opcodes.ALOAD, 0));
            head.add(new VarInsnNode(Opcodes.ALOAD, 1));
            head.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, node.name, getter,
                    "(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;", false));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge", "renderAllowed", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false));
            var vanilla = new org.objectweb.asm.tree.LabelNode();
            head.add(new org.objectweb.asm.tree.JumpInsnNode(Opcodes.IFNE, vanilla));
            head.add(new InsnNode(Opcodes.RETURN));
            head.add(vanilla);
            head.add(new FrameNode(Opcodes.F_NEW, 10, new Object[]{node.name, "net/minecraft/world/entity/Entity",
                    Opcodes.DOUBLE, Opcodes.DOUBLE, Opcodes.DOUBLE, Opcodes.FLOAT, Opcodes.FLOAT,
                    "com/mojang/blaze3d/vertex/PoseStack", "net/minecraft/client/renderer/MultiBufferSource", Opcodes.INTEGER}, 0, new Object[0]));
            method.instructions.insert(head);
            changed = true;
        }
        return changed;
    }

    private static boolean optionalNetworkProtocols(ClassNode node) {
        for (MethodNode method : node.methods) {
            if (!method.name.equals("createInstance") || !method.desc.equals("(Lnet/minecraft/resources/ResourceLocation;Ljava/util/function/Supplier;Ljava/util/function/Predicate;Ljava/util/function/Predicate;)Lnet/minecraftforge/network/NetworkInstance;")) continue;
            org.objectweb.asm.tree.AbstractInsnNode creation = null;
            for (var instruction : method.instructions) if (instruction instanceof TypeInsnNode type
                    && type.getOpcode() == Opcodes.NEW && type.desc.equals("net/minecraftforge/network/NetworkInstance")) { creation = instruction; break; }
            if (creation == null) return false;
            InsnList head = new InsnList();
            head.add(new VarInsnNode(Opcodes.ALOAD, 1));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge", "compatibilityProtocol", "(Ljava/lang/Object;)Ljava/util/function/Supplier;", false));
            head.add(new VarInsnNode(Opcodes.ASTORE, 1));
            head.add(new VarInsnNode(Opcodes.ALOAD, 1));
            var valid = new org.objectweb.asm.tree.LabelNode();
            head.add(new org.objectweb.asm.tree.JumpInsnNode(Opcodes.IFNONNULL, valid));
            head.add(new InsnNode(Opcodes.ACONST_NULL));
            head.add(new InsnNode(Opcodes.ARETURN));
            head.add(valid);
            head.add(new FrameNode(Opcodes.F_NEW, 4, new Object[]{"net/minecraft/resources/ResourceLocation",
                    "java/util/function/Supplier", "java/util/function/Predicate", "java/util/function/Predicate"}, 0, new Object[0]));

            method.instructions.insertBefore(creation, head);
            return true;
        }
        return false;
    }

    private static boolean deferredFailures(ClassNode node) {
        for (MethodNode method : node.methods) {
            if (!method.name.equals("captureException") || !method.desc.equals("(Ljava/lang/String;Ljava/lang/RuntimeException;Ljava/lang/Throwable;)Ljava/lang/Object;")) continue;
            InsnList head = new InsnList();
            head.add(new VarInsnNode(Opcodes.ALOAD, 2));
            head.add(new LdcInsnNode("forge:deferred-task"));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge", "compatibilityFailure", "(Ljava/lang/Throwable;Ljava/lang/String;)Z", false));
            var propagate = new org.objectweb.asm.tree.LabelNode();
            head.add(new org.objectweb.asm.tree.JumpInsnNode(Opcodes.IFEQ, propagate));
            head.add(new InsnNode(Opcodes.ACONST_NULL));
            head.add(new InsnNode(Opcodes.ARETURN));
            head.add(propagate);
            head.add(new FrameNode(Opcodes.F_NEW, 3,
                    new Object[]{"java/lang/String", "java/lang/RuntimeException", "java/lang/Throwable"}, 0, new Object[0]));
            method.instructions.insert(head);
            return true;
        }
        return false;
    }

    private static boolean publicFieldRedirect(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) if (method.name.equals("redirectFieldToMethod")) {
            for (var instruction : method.instructions.toArray()) if (instruction instanceof MethodInsnNode call
                    && call.owner.equals("java/lang/reflect/Modifier") && call.name.equals("isPrivate") && call.desc.equals("(I)Z")) {


                InsnList accepted = new InsnList();
                accepted.add(new InsnNode(Opcodes.POP));
                accepted.add(new InsnNode(Opcodes.ICONST_1));
                method.instructions.insertBefore(call, accepted);
                method.instructions.remove(call);
                changed = true;
            }
        }
        return changed;
    }

    private static boolean discoveryCandidates(ClassNode node) {
        for (MethodNode method : node.methods) {
            if (!method.name.equals("candidates") || !method.desc.equals("(Ljava/nio/file/Path;)Ljava/util/List;")) continue;
            InsnList body = new InsnList();
            body.add(new org.objectweb.asm.tree.FieldInsnNode(Opcodes.GETSTATIC, node.name, "found", "Ljava/util/List;"));
            body.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/List", "clear", "()V", true));
            body.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/util/List", "of", "()Ljava/util/List;", true));
            body.add(new InsnNode(Opcodes.ARETURN));
            replace(method, body);
            return true;
        }
        return false;
    }

    private static boolean itemModifiers(ClassNode node, String mappedName, String runtimeName) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if (!(method.name.equals(mappedName) || method.name.equals(runtimeName))
                    || !method.desc.equals("(Lnet/minecraft/world/entity/EquipmentSlot;)Lcom/google/common/collect/Multimap;")) continue;
            InsnList body = new InsnList();
            body.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/google/common/collect/ImmutableMultimap",
                    "of", "()Lcom/google/common/collect/ImmutableMultimap;", false));
            body.add(new InsnNode(Opcodes.ARETURN));
            replace(method, body);
            changed = true;
        }
        return changed;
    }



    private static boolean shutdown(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            boolean target = ("exit".equals(method.name) || "halt".equals(method.name))
                    && "(I)V".equals(method.desc);
            if (target && stubExit(method)) {
                changed = true;
            }
        }
        return changed;
    }

    private static boolean stubExit(MethodNode method) {
        InsnList list = new InsnList();
        list.add(new InsnNode(Opcodes.RETURN));
        replace(method, list);
        return true;
    }

    private static boolean runtime(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if (!"exec".equals(method.name) || !method.desc.endsWith(")Ljava/lang/Process;")) {
                continue;
            }
            blockWith(method, "execBlocked", "(Ljava/lang/String;)V");
            changed = true;
        }
        return changed;
    }

    private static boolean processBuilder(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if (!"start".equals(method.name) || !"()Ljava/lang/Process;".equals(method.desc)) {
                continue;
            }
            blockWith(method, "execBlocked", "(Ljava/lang/String;)V");
            changed = true;
        }
        return changed;
    }


    private static void blockWith(MethodNode method, String callback, String desc) {
        InsnList list = new InsnList();
        list.add(new LdcInsnNode("blocked"));
        list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootGuard", callback, desc, false));
        list.add(new TypeInsnNode(Opcodes.NEW, "java/lang/SecurityException"));
        list.add(new InsnNode(Opcodes.DUP));
        list.add(new LdcInsnNode("intercept: 拒绝外部进程启动"));
        list.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/SecurityException", "<init>",
                "(Ljava/lang/String;)V", false));
        list.add(new InsnNode(Opcodes.ATHROW));
        replace(method, list);
    }



    private static boolean instrumentation(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if ((method.access & (Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT)) == 0
                    && java.util.Set.of("addTransformer", "removeTransformer", "redefineClasses", "retransformClasses",
                    "setNativeMethodPrefix", "appendToBootstrapClassLoaderSearch", "appendToSystemClassLoaderSearch").contains(method.name)) {
                gate(node, method, "instrumentationAllowed", "()Z", new InsnList(), "java/lang/SecurityException");
                changed = true;
                continue;
            }
            if (!method.name.startsWith("loadAgent")
                    || (method.access & (Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT)) != 0) {
                continue;
            }
            if (method.desc.endsWith(")V")) {
                stubVoid(method);
                changed = true;
            }
        }
        return changed;
    }

    private static void gate(ClassNode owner, MethodNode method, String callback, String desc,
                             InsnList arguments, String exception) {
        InsnList head = new InsnList();
        head.add(arguments);
        head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge", callback, desc, false));
        var allowed = new org.objectweb.asm.tree.LabelNode();
        head.add(new org.objectweb.asm.tree.JumpInsnNode(Opcodes.IFNE, allowed));
        head.add(new TypeInsnNode(Opcodes.NEW, exception));
        head.add(new InsnNode(Opcodes.DUP));
        head.add(new LdcInsnNode("intercept: denied at JDK entry"));
        head.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, exception, "<init>", "(Ljava/lang/String;)V", false));
        head.add(new InsnNode(Opcodes.ATHROW));
        head.add(allowed);
        java.util.List<Object> locals = new ArrayList<>();
        if ((method.access & Opcodes.ACC_STATIC) == 0) locals.add(owner.name);
        for (org.objectweb.asm.Type type : org.objectweb.asm.Type.getArgumentTypes(method.desc)) {
            locals.add(switch (type.getSort()) {
                case org.objectweb.asm.Type.OBJECT -> type.getInternalName();
                case org.objectweb.asm.Type.ARRAY -> type.getDescriptor();
                case org.objectweb.asm.Type.FLOAT -> Opcodes.FLOAT;
                case org.objectweb.asm.Type.LONG -> Opcodes.LONG;
                case org.objectweb.asm.Type.DOUBLE -> Opcodes.DOUBLE;
                default -> Opcodes.INTEGER;
            });
        }
        head.add(new FrameNode(Opcodes.F_NEW, locals.size(), locals.toArray(), 0, new Object[0]));
        method.instructions.insert(head);
    }

    private static boolean reflectionFields(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if (!(method.name.startsWith("get") || method.name.startsWith("set"))
                    || !method.desc.startsWith("(Ljava/lang/Object;") || (method.access & Opcodes.ACC_NATIVE) != 0) continue;
            InsnList arguments = new InsnList(); arguments.add(new VarInsnNode(Opcodes.ALOAD, 0));
            gate(node, method, "fieldAccessAllowed", "(Ljava/lang/reflect/Field;)Z", arguments, "java/lang/IllegalAccessException");
            if (method.name.equals("get") && method.desc.endsWith(")Ljava/lang/Object;")) checkedResults(method);
            changed = true;
        }
        return changed;
    }

    private static boolean reflectionMethods(ClassNode node) {
        for (MethodNode method : node.methods) if (method.name.equals("invoke") && method.desc.startsWith("(Ljava/lang/Object;")) {
            InsnList args = new InsnList(); args.add(new VarInsnNode(Opcodes.ALOAD, 0));
            gate(node, method, "methodInvokeAllowed", "(Ljava/lang/reflect/Method;)Z", args, "java/lang/IllegalAccessException");
            checkedResults(method);
            return true;
        }
        return false;
    }

    private static void checkedResults(MethodNode method) {
        for (var instruction : method.instructions.toArray()) if (instruction.getOpcode() == Opcodes.ARETURN) {
            method.instructions.insertBefore(instruction, new MethodInsnNode(Opcodes.INVOKESTATIC,
                    "com/yuan/intercept/boot/BootBridge", "checkedReflectiveValue", "(Ljava/lang/Object;)Ljava/lang/Object;", false));
        }
    }

    private static boolean constructorResults(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) if (method.name.equals("newInstance") && method.desc.endsWith(")Ljava/lang/Object;")) {
            checkedResults(method); changed = true;
        }
        return changed;
    }

    private static boolean privateLookups(ClassNode node) {
        for (MethodNode method : node.methods) if (method.name.equals("privateLookupIn")) {
            InsnList args = new InsnList(); args.add(new VarInsnNode(Opcodes.ALOAD, 0));
            gate(node, method, "lookupAllowed", "(Ljava/lang/Class;)Z", args, "java/lang/IllegalAccessException");
            return true;
        }
        return false;
    }

    private static boolean capabilityLookups(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if ((method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT)) != 0) continue;
            if (method.name.startsWith("find") && method.desc.startsWith("(Ljava/lang/Class;")) {
                InsnList args = new InsnList(); args.add(new VarInsnNode(Opcodes.ALOAD, 1));
                gate(node, method, "capabilityAccessAllowed", "(Ljava/lang/Class;)Z", args, "java/lang/IllegalAccessException");
                changed = true;
            } else if (java.util.Set.of("unreflect", "unreflectSpecial", "unreflectConstructor", "unreflectGetter",
                    "unreflectSetter", "unreflectVarHandle").contains(method.name)
                    && (method.desc.startsWith("(Ljava/lang/reflect/Method;")
                    || method.desc.startsWith("(Ljava/lang/reflect/Field;")
                    || method.desc.startsWith("(Ljava/lang/reflect/Constructor;"))) {
                InsnList args = new InsnList(); args.add(new VarInsnNode(Opcodes.ALOAD, 1));
                gate(node, method, "unreflectAllowed", "(Ljava/lang/reflect/Member;)Z", args, "java/lang/IllegalAccessException");
                changed = true;
            }
        }
        return changed;
    }

    private static boolean unsafeAccess(ClassNode node) {
        for (MethodNode method : node.methods) if (method.name.equals("getUnsafe") && (method.access & Opcodes.ACC_NATIVE) == 0) {
            InsnList args = new InsnList(); args.add(new LdcInsnNode(org.objectweb.asm.Type.getObjectType(node.name)));
            gate(node, method, "capabilityAccessAllowed", "(Ljava/lang/Class;)Z", args, "java/lang/SecurityException");
            return true;
        }
        return false;
    }

    private static boolean hotspotVm(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if (!method.name.startsWith("loadAgent")
                    || (method.access & (Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT)) != 0) {
                continue;
            }
            if (method.desc.endsWith(")V")) {
                stubVoid(method);
                changed = true;
            }
        }
        return changed;
    }

    private static void stubVoid(MethodNode method) {
        InsnList list = new InsnList();
        list.add(new InsnNode(Opcodes.RETURN));
        replace(method, list);
    }



    private static boolean serviceLoaderUtils(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if (!"streamWithErrorHandling".equals(method.name)
                    || !"(Ljava/util/ServiceLoader;Ljava/util/function/Consumer;)Ljava/util/stream/Stream;"
                    .equals(method.desc)) {
                continue;
            }
            InsnList list = new InsnList();
            list.add(new VarInsnNode(Opcodes.ALOAD, 0));
            list.add(new VarInsnNode(Opcodes.ALOAD, 1));
            list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge",
                    "stream", "(Ljava/util/ServiceLoader;Ljava/util/function/Consumer;)Ljava/util/stream/Stream;", false));
            list.add(new InsnNode(Opcodes.ARETURN));
            replace(method, list);
            changed = true;
        }
        return changed;
    }

    private static boolean mixin(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if ("handlesClass".equals(method.name) && method.desc.endsWith(")Ljava/util/EnumSet;")) {
                InsnList list = new InsnList();
                list.add(new LdcInsnNode(org.objectweb.asm.Type.getObjectType(PHASE)));
                list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/util/EnumSet", "noneOf",
                        "(Ljava/lang/Class;)Ljava/util/EnumSet;", false));
                list.add(new InsnNode(Opcodes.ARETURN));
                replace(method, list);
                changed = true;
            }
            if ("processClass".equals(method.name) && method.desc.endsWith(")Z")) {
                InsnList list = new InsnList();
                list.add(new InsnNode(Opcodes.ICONST_0));
                list.add(new InsnNode(Opcodes.IRETURN));
                replace(method, list);
                changed = true;
            }
        }
        return changed;
    }

    private static boolean eventBus(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if (method.name.equals("post")) {
                for (var instruction : method.instructions.toArray()) if (instruction instanceof MethodInsnNode call
                        && call.owner.equals("net/minecraftforge/eventbus/api/IEventBusInvokeDispatcher")
                        && call.name.equals("invoke")
                        && call.desc.equals("(Lnet/minecraftforge/eventbus/api/IEventListener;Lnet/minecraftforge/eventbus/api/Event;)V")) {
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge",
                            "compatibilityEvent", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V", false));
                    changed = true;
                }
            }
            int targetSlot = -1;
            if ("register".equals(method.name) && "(Ljava/lang/Object;)V".equals(method.desc)) targetSlot = 1;
            else if (("addListener".equals(method.name) || "addGenericListener".equals(method.name))
                    && method.desc.endsWith(")V") && (method.access & Opcodes.ACC_STATIC) == 0) {
                int slot = 1;
                for (var parameter : org.objectweb.asm.Type.getArgumentTypes(method.desc)) {
                    if (parameter.getDescriptor().equals("Ljava/util/function/Consumer;")) targetSlot = slot;
                    slot += parameter.getSize();
                }
            }
            if (targetSlot < 0) continue;
            InsnList list = new InsnList();
            list.add(new VarInsnNode(Opcodes.ALOAD, 0));
            list.add(new VarInsnNode(Opcodes.ALOAD, targetSlot));
            list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/yuan/intercept/boot/BootBridge",
                    "eventAllowed", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false));
            var skip = new org.objectweb.asm.tree.LabelNode();
            list.add(new org.objectweb.asm.tree.JumpInsnNode(Opcodes.IFNE, skip));
            list.add(new InsnNode(Opcodes.RETURN));
            list.add(skip);


            java.util.List<Object> locals = new ArrayList<>();
            locals.add(node.name);
            for (var parameter : org.objectweb.asm.Type.getArgumentTypes(method.desc)) locals.add(switch (parameter.getSort()) {
                case org.objectweb.asm.Type.OBJECT -> parameter.getInternalName();
                case org.objectweb.asm.Type.ARRAY -> parameter.getDescriptor();
                case org.objectweb.asm.Type.FLOAT -> Opcodes.FLOAT;
                case org.objectweb.asm.Type.LONG -> Opcodes.LONG;
                case org.objectweb.asm.Type.DOUBLE -> Opcodes.DOUBLE;
                default -> Opcodes.INTEGER;
            });
            list.add(new FrameNode(Opcodes.F_NEW, locals.size(), locals.toArray(), 0, new Object[0]));
            method.instructions.insert(list);
            changed = true;
        }
        return changed;
    }

    private static void replace(MethodNode method, InsnList list) {
        method.instructions = list;
        method.tryCatchBlocks = new ArrayList<>();
        method.localVariables = null;
        method.visibleLocalVariableAnnotations = null;
        method.invisibleLocalVariableAnnotations = null;
        method.maxStack = 8;
        method.maxLocals = Math.max(1, method.maxLocals);
    }
}

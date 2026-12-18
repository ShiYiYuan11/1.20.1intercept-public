package com.yuan.intercept.weave;

import com.yuan.intercept.core.Policy;
import com.yuan.intercept.core.SourcePaths;
import java.io.IOException;
import java.nio.file.*;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarFile;
import java.util.jar.JarInputStream;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.AnalyzerAdapter;
import org.objectweb.asm.tree.*;


final class Registration {
    private static final Map<Path, Set<String>> PLANS = new ConcurrentHashMap<>();
    private static final Map<Path, Set<String>> CREATIVE_PLANS = new ConcurrentHashMap<>();
    private static final Map<Path, Map<String, TypeRead>> TYPE_READS = new ConcurrentHashMap<>();
    private static final Set<String> REGISTRATION_EVENTS = Set.of(
            "net/minecraftforge/registries/RegisterEvent",
            "net/minecraftforge/registries/NewRegistryEvent",
            "net/minecraftforge/event/entity/EntityAttributeCreationEvent",
            "net/minecraftforge/event/entity/EntityAttributeModificationEvent",
            "net/minecraftforge/event/entity/SpawnPlacementRegisterEvent",
            "net/minecraftforge/event/BuildCreativeModeTabContentsEvent",
            "net/minecraftforge/client/event/EntityRenderersEvent$RegisterRenderers",
            "net/minecraftforge/client/event/EntityRenderersEvent$RegisterLayerDefinitions");
    private static final Set<String> FACTORY_TYPES = Set.of(
            "java/util/function/Supplier",
            "net/minecraft/world/entity/EntityType$EntityFactory",
            "net/minecraft/client/renderer/entity/EntityRendererProvider",
            "net/minecraft/client/renderer/blockentity/BlockEntityRendererProvider");
    private static final Set<String> PRODUCT_TYPES = Set.of(
            "net/minecraftforge/registries/DeferredRegister",
            "net/minecraftforge/registries/RegistryObject",
            "net/minecraftforge/registries/RegistryBuilder",
            "net/minecraft/world/entity/EntityType",
            "net/minecraft/world/entity/EntityType$Builder",
            "net/minecraft/world/entity/ai/attributes/AttributeSupplier",
            "net/minecraft/world/entity/ai/attributes/AttributeSupplier$Builder",
            "net/minecraft/client/model/geom/builders/LayerDefinition",
            "net/minecraft/client/model/geom/builders/MeshDefinition",
            "net/minecraft/client/model/geom/builders/PartDefinition",
            "net/minecraft/world/item/Item",
            "net/minecraft/world/item/Item$Properties",
            "net/minecraft/world/level/block/Block",
            "net/minecraft/world/level/block/state/BlockBehaviour$Properties");
    private Registration() { }

    private static final class MethodInfo {
        final String owner;
        final MethodNode method;
        final Set<String> statics = new HashSet<>();
        final Set<String> factories = new HashSet<>();
        final Set<String> callbacks = new HashSet<>();
        final Set<String> returnedFactories = new HashSet<>();
        final Set<String> registrationValues = new HashSet<>();
        final Set<String> nonVoidComputations = new HashSet<>();
        final Set<String> creativeCallbacks = new HashSet<>();
        final Set<String> spawnEggTypeGetters = new HashSet<>();
        boolean registrationSink;
        MethodInfo(String owner, MethodNode method) { this.owner = owner; this.method = method; }
    }

    private record FactoryValue(String type, Set<Handle> implementations) { }
    private record ValueSources(Set<String> methods, FactoryValue factory) { }
    private record Visit(String method, boolean registrationContext, boolean valueContext) {
        Visit(String method, boolean registrationContext) { this(method, registrationContext, false); }
    }
    private record TypeRead(String owner, String field) { }

    static boolean keep(String owner, MethodNode method, ProtectionDomain domain) {
        Path source = Policy.sourcePath(domain);
        if (source == null || !PLANS.computeIfAbsent(source, Registration::scan)
                .contains(key(owner, method.name, method.desc))) return false;
        TypeRead expected = TYPE_READS.getOrDefault(source, Map.of()).get(key(owner, method.name, method.desc));
        return expected == null || expected.equals(registryEntityTypeGetter(method));
    }

    static Set<String> creative(String owner, MethodNode method, ProtectionDomain domain) {
        Path source = Policy.sourcePath(domain);
        if (source == null) return Set.of();
        PLANS.computeIfAbsent(source, Registration::scan);
        Set<String> actions = CREATIVE_PLANS.getOrDefault(source, Set.of());
        return actions.contains(key(owner, method.name, method.desc)) ? actions : Set.of();
    }

    static boolean forwardingEventAdapter(ClassNode owner, MethodNode method) {
        if (!owner.interfaces.contains("net/minecraftforge/eventbus/api/IEventListener")
                || !method.name.equals("invoke") || !method.desc.equals("(Lnet/minecraftforge/eventbus/api/Event;)V")) return false;
        int calls = 0;
        for (AbstractInsnNode instruction : method.instructions) {
            int op = instruction.getOpcode();
            if (op < 0) continue;
            if (instruction instanceof MethodInsnNode call) {
                if (!call.desc.endsWith(")V") || call.name.startsWith("<")) return false;
                calls++;
            } else if (op != Opcodes.ALOAD && op != Opcodes.GETFIELD && op != Opcodes.CHECKCAST && op != Opcodes.RETURN) return false;
        }
        return calls == 1;
    }

    private static String key(String owner, String name, String desc) { return owner + '#' + name + desc; }

    private static Set<String> scan(Path source) {
        Map<String, ClassNode> classes = new HashMap<>();
        try {
            if (Files.isDirectory(source)) {
                try (var paths = Files.walk(source)) {
                    for (Path file : paths.filter(p -> p.toString().endsWith(".class")).toList()) read(Files.readAllBytes(file), classes);
                }
            } else if (SourcePaths.physical(source)) {
                try (JarFile jar = new JarFile(source.toFile())) {
                    var entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        var entry = entries.nextElement();
                        if (!entry.getName().endsWith(".class") || entry.getName().startsWith("META-INF/versions/")) continue;
                        try (var in = jar.getInputStream(entry)) { read(in.readAllBytes(), classes); }
                    }
                }
            } else {


                try (JarInputStream jar = new JarInputStream(Files.newInputStream(source))) {
                    java.util.jar.JarEntry entry;
                    while ((entry = jar.getNextJarEntry()) != null) {
                        if (!entry.getName().endsWith(".class") || entry.getName().startsWith("META-INF/versions/")) continue;
                        read(jar.readAllBytes(), classes);
                    }
                }
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot inspect registration source " + source, failure);
        }
        Map<String, MethodInfo> methods = new HashMap<>();
        Set<String> roots = new HashSet<>();
        Set<String> eventRoots = new HashSet<>();
        for (ClassNode node : classes.values()) {
            boolean mod = annotated(node.visibleAnnotations, "Lnet/minecraftforge/fml/common/Mod;");
            boolean modBus = modSubscriber(node.visibleAnnotations);
            for (MethodNode method : node.methods) {
                String id = key(node.name, method.name, method.desc);
                methods.put(id, inspect(node.name, method, classes));


                if (method.name.equals("<clinit>") || (mod && method.name.equals("<init>"))) roots.add(id);
                if (modBus && registrationEvent(method.desc)
                        && annotated(method.visibleAnnotations, "Lnet/minecraftforge/eventbus/api/SubscribeEvent;")) eventRoots.add(id);
            }
        }
        Set<String> registration = new HashSet<>(eventRoots);
        methods.forEach((id, info) -> { if (info.registrationSink || !info.factories.isEmpty()) registration.add(id); });
        boolean more;
        do {
            more = false;
            for (var entry : methods.entrySet()) {
                if (!registration.contains(entry.getKey()) && entry.getValue().statics.stream().anyMatch(registration::contains)) {
                    more |= registration.add(entry.getKey());
                }
            }
        } while (more);

        Set<String> keep = new HashSet<>();
        Map<String, TypeRead> typeReads = new HashMap<>();
        Set<String> visited = new HashSet<>();
        Deque<Visit> queue = new ArrayDeque<>();
        roots.forEach(id -> queue.add(new Visit(id, false)));
        eventRoots.forEach(id -> queue.add(new Visit(id, true)));
        while (!queue.isEmpty()) {
            Visit visit = queue.removeFirst();
            if (!visited.add(visit.method + ':' + visit.registrationContext + ':' + visit.valueContext)) continue;
            MethodInfo info = methods.get(visit.method);
            if (info == null) continue;
            if (visit.registrationContext || visit.valueContext) keep.add(visit.method);
            boolean context = visit.registrationContext || registration.contains(visit.method);
            for (String next : info.statics) {
                MethodInfo callee = methods.get(next);
                if (callee == null) continue;
                boolean needed = registration.contains(next)
                        || (context && (registrationProduct(callee.method.desc, classes) || pureInitializer(callee)))
                        || (info.method.name.equals("<clinit>") && pureInitializer(callee));
                if (needed) queue.add(new Visit(next, true));
            }
            for (String factory : info.factories) queue.add(new Visit(factory, true));
            if (context) for (String getter : info.spawnEggTypeGetters) {
                MethodInfo candidate = methods.get(getter);
                TypeRead read = candidate == null ? null : registryEntityTypeGetter(candidate.method);
                if (read != null && classes.containsKey(read.owner)) {
                    keep.add(getter);
                    typeReads.put(getter, read);
                }
            }


            for (String value : info.registrationValues) queue.add(new Visit(value, false, true));
            if (visit.valueContext) {
                for (String dependency : info.nonVoidComputations) queue.add(new Visit(dependency, false, true));
            }
            if ((context || visit.valueContext) && returnsFactory(info.method.desc)) {
                for (String factory : info.returnedFactories) queue.add(new Visit(factory, true));
            }
            for (String callback : info.callbacks) {
                MethodInfo callee = methods.get(callback);
                if (callee != null && registrationEvent(callee.method.desc)) queue.add(new Visit(callback, true));
            }
        }
        Set<String> creative = new HashSet<>();
        for (String id : keep) {
            MethodInfo info = methods.get(id);
            if (info != null && (Type.getReturnType(info.method.desc).getDescriptor()
                    .equals("Lnet/minecraft/world/item/CreativeModeTab;")
                    || info.method.desc.equals("(Lnet/minecraftforge/event/BuildCreativeModeTabContentsEvent;)V"))) creative.add(id);
        }
        do {
            more = false;
            for (String id : List.copyOf(creative)) {
                MethodInfo info = methods.get(id);
                if (info == null) continue;
                for (String callback : info.creativeCallbacks) {
                    if (methods.containsKey(callback)) more |= creative.add(callback);
                }
            }
        } while (more);
        CREATIVE_PLANS.put(source, Set.copyOf(creative));
        TYPE_READS.put(source, Map.copyOf(typeReads));
        System.out.println("[intercept] registration roots=" + roots.size() + " eventRoots=" + eventRoots.size()
                + " retained=" + keep.size() + " source=" + source);
        return Set.copyOf(keep);
    }

    private static MethodInfo inspect(String owner, MethodNode method, Map<String, ClassNode> classes) {
        Set<String> ownedClasses = classes.keySet();
        MethodInfo info = new MethodInfo(owner, method);
        for (AbstractInsnNode instruction : method.instructions) if (instruction instanceof MethodInsnNode call) {
            if (call.getOpcode() == Opcodes.INVOKESTATIC) info.statics.add(key(call.owner, call.name, call.desc));
            if (ownedClasses.contains(call.owner) && Type.getReturnType(call.desc).getSort() != Type.VOID
                    && !call.name.startsWith("<")) info.nonVoidComputations.add(key(call.owner, call.name, call.desc));
            if (!ownedClasses.contains(call.owner) && registrationApi(call.owner, call.name)) info.registrationSink = true;
        }
        if ((method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) return info;


        AnalyzerAdapter origins = new AnalyzerAdapter(Opcodes.ASM9, owner, method.access, method.name, method.desc, null) {
            @Override public void visitInvokeDynamicInsn(String name, String desc, Handle bootstrap, Object... arguments) {
                int slots = 0;
                for (Type arg : Type.getArgumentTypes(desc)) slots += arg.getSize();
                Set<String> captured = sources(stack, slots);
                super.visitInvokeDynamicInsn(name, desc, bootstrap, arguments);
                Type result = Type.getReturnType(desc);
                if (stack == null || result.getSort() == Type.VOID || stack.size() < result.getSize()) return;
                FactoryValue factory = null;
                if (result.getSort() == Type.OBJECT && bootstrap.getOwner().equals("java/lang/invoke/LambdaMetafactory")
                        && (bootstrap.getName().equals("metafactory") || bootstrap.getName().equals("altMetafactory"))) {
                    Set<Handle> handles = new HashSet<>();
                    for (Object argument : arguments) if (argument instanceof Handle handle
                            && handle.getTag() != Opcodes.H_NEWINVOKESPECIAL) handles.add(handle);
                    factory = new FactoryValue(result.getInternalName(), Set.copyOf(handles));
                }
                if (factory != null || !captured.isEmpty()) stack.set(stack.size() - result.getSize(), new ValueSources(Set.copyOf(captured), factory));
            }

            @Override public void visitMethodInsn(int opcode, String target, String name, String desc, boolean itf) {
                int slots = 0;
                for (Type arg : Type.getArgumentTypes(desc)) slots += arg.getSize();
                Set<String> inputs = sources(stack, slots + (opcode == Opcodes.INVOKESTATIC ? 0 : 1));
                boolean sink = !ownedClasses.contains(target) && (registrationApi(target, name) || factoryApi(target, name));
                if (stack != null) {
                    if (sink) info.registrationValues.addAll(sources(stack, slots));
                    for (int i = Math.max(0, stack.size() - slots); i < stack.size(); i++) {
                        FactoryValue factory = factory(stack.get(i));
                        if (factory == null) continue;
                        if (name.equals("<init>") && i == stack.size() - slots
                                && desc.equals("(Ljava/util/function/Supplier;IILnet/minecraft/world/item/Item$Properties;)V")
                                && factory.type.equals("java/util/function/Supplier") && spawnEggSubclass(target, classes)) {
                            addHandles(info.spawnEggTypeGetters, factory);
                        }
                        if (target.equals("net/minecraft/world/item/CreativeModeTab$Builder")
                                && Set.of("icon", "m_257737_", "displayItems", "m_257501_").contains(name)) {
                            addHandles(info.creativeCallbacks, factory);
                        }
                        if (sink) {
                            if (FACTORY_TYPES.contains(factory.type)) addHandles(info.factories, factory);
                            else if (factory.type.equals("java/util/function/Consumer")) addHandles(info.callbacks, factory);
                        } else if (!ownedClasses.contains(target) && target.equals("net/minecraftforge/eventbus/api/IEventBus") && name.equals("addListener")
                                && factory.type.equals("java/util/function/Consumer")) {
                            addHandles(info.callbacks, factory);
                        }
                    }
                }



                List<Integer> aliases = new ArrayList<>();
                if (name.equals("<init>") && stack != null && stack.size() > slots && !inputs.isEmpty()) {
                    Object receiver = stack.get(stack.size() - slots - 1);
                    for (int i = 0; i < stack.size() - slots - 1; i++) if (stack.get(i) == receiver) aliases.add(i);
                }
                super.visitMethodInsn(opcode, target, name, desc, itf);
                Type result = Type.getReturnType(desc);
                if (result.getSort() != Type.VOID && stack != null && stack.size() >= result.getSize()) {
                    if (ownedClasses.contains(target) && !name.startsWith("<")) inputs.add(key(target, name, desc));
                    if (!inputs.isEmpty()) stack.set(stack.size() - result.getSize(), new ValueSources(Set.copyOf(inputs), null));
                } else if (stack != null) {
                    for (int alias : aliases) if (alias < stack.size()) stack.set(alias, new ValueSources(Set.copyOf(inputs), null));
                }
            }

            @Override public void visitInsn(int opcode) {
                if (opcode == Opcodes.ARETURN && stack != null && !stack.isEmpty()) {
                    FactoryValue returned = factory(stack.get(stack.size() - 1));
                    if (returned != null && FACTORY_TYPES.contains(returned.type)) addHandles(info.returnedFactories, returned);
                }
                int inputSlots = arithmeticInputs(opcode);
                Set<String> values = inputSlots == 0 ? Set.of() : sources(stack, inputSlots);
                super.visitInsn(opcode);
                int outputSlots = arithmeticOutput(opcode);
                if (!values.isEmpty() && outputSlots > 0 && stack != null && stack.size() >= outputSlots) {
                    stack.set(stack.size() - outputSlots, new ValueSources(Set.copyOf(values), null));
                }
            }

            @Override public void visitTypeInsn(int opcode, String type) {
                Object previous = opcode == Opcodes.CHECKCAST && stack != null && !stack.isEmpty()
                        ? stack.get(stack.size() - 1) : null;
                super.visitTypeInsn(opcode, type);
                if (previous instanceof ValueSources && stack != null && !stack.isEmpty()) stack.set(stack.size() - 1, previous);
            }
        };
        try { method.accept(origins); }
        catch (RuntimeException failure) { throw new IllegalStateException("Cannot inspect registration operands: " + key(owner, method.name, method.desc), failure); }
        return info;
    }

    private static FactoryValue factory(Object value) {
        return value instanceof ValueSources sources ? sources.factory : null;
    }

    private static boolean spawnEggSubclass(String type, Map<String, ClassNode> classes) {
        Set<String> seen = new HashSet<>();
        while (type != null && seen.add(type)) {
            if (type.equals("net/minecraftforge/common/ForgeSpawnEggItem")) return true;
            ClassNode node = classes.get(type);
            type = node == null ? null : node.superName;
        }
        return false;
    }


    private static TypeRead registryEntityTypeGetter(MethodNode method) {
        if ((method.access & Opcodes.ACC_STATIC) == 0
                || (method.access & (Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT | Opcodes.ACC_SYNCHRONIZED)) != 0
                || !method.desc.equals("()Lnet/minecraft/world/entity/EntityType;")
                || !method.tryCatchBlocks.isEmpty()) return null;
        List<AbstractInsnNode> code = new ArrayList<>();
        for (AbstractInsnNode instruction : method.instructions) if (instruction.getOpcode() >= 0
                && instruction.getOpcode() != Opcodes.NOP) code.add(instruction);
        if (code.size() == 4
                && code.get(0) instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC
                && field.desc.equals("Lnet/minecraftforge/registries/RegistryObject;")
                && code.get(1) instanceof MethodInsnNode get && get.getOpcode() == Opcodes.INVOKEVIRTUAL
                && get.owner.equals("net/minecraftforge/registries/RegistryObject") && get.name.equals("get")
                && get.desc.equals("()Ljava/lang/Object;")
                && code.get(2) instanceof TypeInsnNode cast && cast.getOpcode() == Opcodes.CHECKCAST
                && cast.desc.equals("net/minecraft/world/entity/EntityType") && code.get(3).getOpcode() == Opcodes.ARETURN) {
            return new TypeRead(field.owner, field.name);
        }
        return null;
    }

    private static Set<String> sources(List<Object> values, int slots) {
        Set<String> result = new HashSet<>();
        if (values != null) for (int i = Math.max(0, values.size() - slots); i < values.size(); i++) {
            if (values.get(i) instanceof ValueSources source) result.addAll(source.methods);
        }
        return result;
    }

    private static int arithmeticInputs(int opcode) {
        if (opcode >= Opcodes.IADD && opcode <= Opcodes.DREM) return arithmeticOutput(opcode) * 2;
        if (opcode >= Opcodes.INEG && opcode <= Opcodes.DNEG) return arithmeticOutput(opcode);
        if (opcode >= Opcodes.ISHL && opcode <= Opcodes.LUSHR) return arithmeticOutput(opcode) + 1;
        if (opcode >= Opcodes.IAND && opcode <= Opcodes.LXOR) return arithmeticOutput(opcode) * 2;
        if (opcode >= Opcodes.IALOAD && opcode <= Opcodes.SALOAD) return 2;
        return switch (opcode) {
            case Opcodes.I2L, Opcodes.I2F, Opcodes.I2D, Opcodes.F2I, Opcodes.F2L, Opcodes.F2D,
                    Opcodes.I2B, Opcodes.I2C, Opcodes.I2S, Opcodes.ARRAYLENGTH -> 1;
            case Opcodes.L2I, Opcodes.L2F, Opcodes.L2D, Opcodes.D2I, Opcodes.D2L, Opcodes.D2F,
                    Opcodes.FCMPL, Opcodes.FCMPG -> 2;
            case Opcodes.LCMP, Opcodes.DCMPL, Opcodes.DCMPG -> 4;
            default -> 0;
        };
    }

    private static int arithmeticOutput(int opcode) {
        if (opcode >= Opcodes.IADD && opcode <= Opcodes.DNEG) {
            int type = (opcode - Opcodes.IADD) % 4;
            return type == 1 || type == 3 ? 2 : 1;
        }
        if (opcode >= Opcodes.ISHL && opcode <= Opcodes.LXOR) return (opcode - Opcodes.ISHL) % 2 == 0 ? 1 : 2;
        if (opcode >= Opcodes.IALOAD && opcode <= Opcodes.SALOAD) return opcode == Opcodes.LALOAD || opcode == Opcodes.DALOAD ? 2 : 1;
        return switch (opcode) {
            case Opcodes.I2L, Opcodes.I2D, Opcodes.L2D, Opcodes.F2L, Opcodes.F2D, Opcodes.D2L -> 2;
            case Opcodes.I2F, Opcodes.L2I, Opcodes.L2F, Opcodes.F2I, Opcodes.D2I, Opcodes.D2F,
                    Opcodes.I2B, Opcodes.I2C, Opcodes.I2S, Opcodes.ARRAYLENGTH, Opcodes.LCMP,
                    Opcodes.FCMPL, Opcodes.FCMPG, Opcodes.DCMPL, Opcodes.DCMPG -> 1;
            default -> 0;
        };
    }

    private static void addHandles(Set<String> targets, FactoryValue factory) {
        for (Handle handle : factory.implementations) targets.add(key(handle.getOwner(), handle.getName(), handle.getDesc()));
    }

    private static boolean registrationApi(String owner, String name) {
        if (owner.equals("net/minecraftforge/registries/DeferredRegister")) return Set.of("register", "create", "makeRegistry").contains(name);
        if (owner.equals("net/minecraftforge/registries/RegisterEvent")) return name.equals("register");
        if (owner.equals("net/minecraftforge/registries/NewRegistryEvent")) return name.equals("create");
        if (owner.equals("net/minecraftforge/event/entity/EntityAttributeCreationEvent")) return name.equals("put");
        if (owner.equals("net/minecraftforge/event/entity/EntityAttributeModificationEvent")) return Set.of("add", "addSupplier").contains(name);
        if (owner.equals("net/minecraftforge/event/entity/SpawnPlacementRegisterEvent")) return name.equals("register");
        if (owner.equals("net/minecraftforge/client/event/EntityRenderersEvent$RegisterRenderers")) return Set.of("registerEntityRenderer", "registerBlockEntityRenderer").contains(name);
        if (owner.equals("net/minecraftforge/client/event/EntityRenderersEvent$RegisterLayerDefinitions")) return name.equals("registerLayerDefinition");
        if (owner.equals("net/minecraftforge/event/BuildCreativeModeTabContentsEvent")) return Set.of("accept", "acceptAll").contains(name);
        return false;
    }

    private static boolean factoryApi(String owner, String name) {
        return (owner.equals("net/minecraft/world/entity/EntityType$Builder") && Set.of("of", "m_20704_").contains(name))
                || (owner.equals("net/minecraft/client/renderer/entity/EntityRenderers") && Set.of("register", "m_174036_").contains(name));
    }

    private static boolean registrationEvent(String desc) {
        Type[] args = Type.getArgumentTypes(desc);
        return args.length == 1 && args[0].getSort() == Type.OBJECT && REGISTRATION_EVENTS.contains(args[0].getInternalName());
    }

    private static boolean returnsFactory(String desc) {
        Type result = Type.getReturnType(desc);
        return result.getSort() == Type.OBJECT && FACTORY_TYPES.contains(result.getInternalName());
    }

    private static boolean registrationProduct(String desc, Map<String, ClassNode> classes) {
        Type result = Type.getReturnType(desc);
        if (result.getSort() != Type.OBJECT) return false;
        String cursor = result.getInternalName();
        if (FACTORY_TYPES.contains(cursor)) return true;
        for (int depth = 0; cursor != null && depth < 128; depth++) {
            if (PRODUCT_TYPES.contains(cursor)) return true;
            ClassNode node = classes.get(cursor);
            cursor = node == null ? null : node.superName;
        }
        return false;
    }

    private static boolean pureInitializer(MethodInfo info) {
        if ((info.method.access & Opcodes.ACC_STATIC) == 0) return false;
        boolean enumArray = (info.method.access & Opcodes.ACC_SYNTHETIC) != 0
                && info.method.desc.equals("()[L" + info.owner + ";");
        for (AbstractInsnNode instruction : info.method.instructions) {
            int opcode = instruction.getOpcode();
            if (opcode < 0) continue;
            if (instruction instanceof JumpInsnNode || instruction instanceof TableSwitchInsnNode || instruction instanceof LookupSwitchInsnNode
                    || instruction instanceof InvokeDynamicInsnNode || instruction instanceof IincInsnNode) return false;
            if (instruction instanceof MethodInsnNode call) {
                if (!(call.owner.equals("java/lang/Math") && call.getOpcode() == Opcodes.INVOKESTATIC)
                        && !(call.owner.startsWith("[") && call.name.equals("clone"))) return false;
            }
            if (opcode >= Opcodes.IASTORE && opcode <= Opcodes.SASTORE && !enumArray) return false;
            if (enumArray && instruction instanceof FieldInsnNode field
                    && (opcode != Opcodes.GETSTATIC || !field.owner.equals(info.owner) || !field.desc.equals("L" + info.owner + ";"))) return false;
            if (opcode == Opcodes.NEW || opcode == Opcodes.PUTFIELD || opcode == Opcodes.PUTSTATIC || opcode == Opcodes.ATHROW
                    || opcode == Opcodes.MONITORENTER || opcode == Opcodes.MONITOREXIT) return false;
        }
        return true;
    }

    private static void read(byte[] bytes, Map<String, ClassNode> classes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.EXPAND_FRAMES);
        classes.put(node.name, node);
    }

    private static boolean annotated(List<AnnotationNode> annotations, String desc) {
        return annotations != null && annotations.stream().anyMatch(a -> a.desc.equals(desc));
    }

    private static boolean modSubscriber(List<AnnotationNode> annotations) {
        if (annotations == null) return false;
        for (AnnotationNode annotation : annotations) {
            if (!annotation.desc.equals("Lnet/minecraftforge/fml/common/Mod$EventBusSubscriber;") || annotation.values == null) continue;
            for (int i = 0; i < annotation.values.size(); i += 2) {
                Object value = annotation.values.get(i + 1);
                if (annotation.values.get(i).equals("bus") && value instanceof String[] enumValue && enumValue[1].equals("MOD")) return true;
            }
        }
        return false;
    }
}

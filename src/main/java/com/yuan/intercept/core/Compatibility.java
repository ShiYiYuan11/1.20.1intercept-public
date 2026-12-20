package com.yuan.intercept.core;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;


public final class Compatibility {
    private static final LongAdder RECOVERED = new LongAdder();
    private static final LongAdder VERSION_RELAXATIONS = new LongAdder();
    private static final LongAdder WEAVING_FALLBACKS = new LongAdder();
    private static final LongAdder LINKED_CALL_SITES = new LongAdder();
    private static final boolean TRACE_RECOVERY = Boolean.getBoolean("intercept.compatibilityTrace");
    private static final Map<String, LongAdder> COUNTS = new ConcurrentHashMap<>();
    private static final Set<java.nio.file.Path> DISABLED_MOD_FILES = ConcurrentHashMap.newKeySet();
    private static final StackWalker LOAD_CALLERS = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final ClassValue<List<java.lang.reflect.Field>> CONTROL_CONSTANTS = new ClassValue<>() {
        @Override protected List<java.lang.reflect.Field> computeValue(Class<?> type) {
            List<java.lang.reflect.Field> result = new ArrayList<>();


            try (var stream = type.getResourceAsStream('/' + type.getName().replace('.', '/') + ".class")) {
                if (stream == null) return List.of();
                var node = new org.objectweb.asm.tree.ClassNode();
                new org.objectweb.asm.ClassReader(stream).accept(node, org.objectweb.asm.ClassReader.SKIP_CODE
                        | org.objectweb.asm.ClassReader.SKIP_DEBUG | org.objectweb.asm.ClassReader.SKIP_FRAMES);
                for (var declared : node.fields) {
                    int flags = declared.access;
                    if ((flags & (org.objectweb.asm.Opcodes.ACC_STATIC | org.objectweb.asm.Opcodes.ACC_FINAL))
                            != (org.objectweb.asm.Opcodes.ACC_STATIC | org.objectweb.asm.Opcodes.ACC_FINAL)
                            || !declared.desc.equals('L' + type.getName().replace('.', '/') + ';')) continue;
                    var field = type.getDeclaredField(declared.name);
                    if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) && field.getType() == type
                            && field.trySetAccessible()) result.add(field);
                }
            } catch (IOException | ReflectiveOperationException unreadable) {
                return List.of();
            }
            return List.copyOf(result);
        }
    };
    private static final ClassValue<Set<String>> VALIDATIONS = new ClassValue<>() {
        @Override protected Set<String> computeValue(Class<?> type) {
            try (var stream = type.getResourceAsStream('/' + type.getName().replace('.', '/') + ".class")) {
                if (stream == null) return Set.of();
                var node = new org.objectweb.asm.tree.ClassNode();
                new org.objectweb.asm.ClassReader(stream).accept(node,
                        org.objectweb.asm.ClassReader.SKIP_DEBUG | org.objectweb.asm.ClassReader.SKIP_FRAMES);
                Set<String> result = new HashSet<>();
                for (var method : node.methods) {
                    boolean throwsFailure = false, returnsNormally = false, changesState = false;
                    for (var instruction : method.instructions) {
                        int opcode = instruction.getOpcode();
                        if (opcode == org.objectweb.asm.Opcodes.ATHROW) throwsFailure = true;
                        if (opcode >= org.objectweb.asm.Opcodes.IRETURN && opcode <= org.objectweb.asm.Opcodes.RETURN) returnsNormally = true;
                        if (opcode == org.objectweb.asm.Opcodes.PUTFIELD || opcode == org.objectweb.asm.Opcodes.PUTSTATIC
                                || opcode == org.objectweb.asm.Opcodes.MONITORENTER || opcode == org.objectweb.asm.Opcodes.MONITOREXIT
                                || (opcode >= org.objectweb.asm.Opcodes.IASTORE && opcode <= org.objectweb.asm.Opcodes.SASTORE)
                                || (instruction instanceof org.objectweb.asm.tree.InvokeDynamicInsnNode dynamic
                                && !dynamic.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory"))) changesState = true;
                        if (instruction instanceof org.objectweb.asm.tree.MethodInsnNode call && !call.name.equals("<init>")
                                && org.objectweb.asm.Type.getReturnType(call.desc).getSort() == org.objectweb.asm.Type.VOID) changesState = true;
                    }
                    if (throwsFailure && returnsNormally && !changesState) result.add(method.name + method.desc);
                }
                return Set.copyOf(result);
            } catch (IOException unreadable) {
                return Set.of();
            }
        }
    };
    private static final ClassValue<MethodHandle> REGISTRY_CACHES = new ClassValue<>() {
        @Override protected MethodHandle computeValue(Class<?> state) {
            for (String name : new String[]{"initCache", "m_60611_"}) {
                try {
                    var method = state.getMethod(name);
                    if (method.getReturnType() != void.class || java.lang.reflect.Modifier.isStatic(method.getModifiers())) continue;
                    return MethodHandles.publicLookup().unreflect(method).asType(MethodType.methodType(void.class, Object.class));
                } catch (NoSuchMethodException missing) {

                } catch (IllegalAccessException inaccessible) {
                    throw new IllegalStateException("Cannot bind block-state cache initialization", inaccessible);
                }
            }
            throw new IllegalStateException("Missing block-state cache initialization method");
        }
    };
    private static final ClassValue<MethodHandle> DISPATCHERS = new ClassValue<>() {
        @Override protected MethodHandle computeValue(Class<?> dispatcher) {
            try {
                ClassLoader loader = dispatcher.getClassLoader();
                Class<?> api = Class.forName("net.minecraftforge.eventbus.api.IEventBusInvokeDispatcher", false, loader);
                Class<?> listener = Class.forName("net.minecraftforge.eventbus.api.IEventListener", false, loader);
                Class<?> event = Class.forName("net.minecraftforge.eventbus.api.Event", false, loader);
                return MethodHandles.publicLookup().findVirtual(api, "invoke", MethodType.methodType(void.class, listener, event))
                        .asType(MethodType.methodType(void.class, Object.class, Object.class, Object.class));
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Cannot bind event dispatcher", failure);
            }
        }
    };

    private Compatibility() { }

    public static void initialize() { MethodHandles.publicLookup(); }

    public static boolean failure(Throwable failure, String context) {
        if (!recoverable(failure)) return false;
        RECOVERED.increment();
        count(context + "|" + failure.getClass().getName());
        return true;
    }

    public static void ignoreFailure(Throwable failure, String context) {
        if (!failure(failure, context)) Compatibility.<RuntimeException>raise(failure);
    }


    public static java.lang.invoke.CallSite callSite(MethodHandles.Lookup caller, MethodType type,
                                                     MethodHandle target, String context) {
        requireGameCaller(caller);
        return guardedCallSite(caller, type, target, context);
    }

    public static java.lang.invoke.CallSite symbolicCallSite(MethodHandles.Lookup caller, MethodType type,
            int opcode, String owner, String name, String descriptor, String context) throws ReflectiveOperationException {
        requireGameCaller(caller);
        ClassLoader loader = caller.lookupClass().getClassLoader();
        Class<?> declared = Class.forName(owner.replace('/', '.'), false, loader);
        MethodType signature = MethodType.fromMethodDescriptorString(descriptor, loader);


        MethodHandle target = switch (opcode) {
            case org.objectweb.asm.Opcodes.INVOKESTATIC -> caller.findStatic(declared, name, signature);
            case org.objectweb.asm.Opcodes.INVOKEVIRTUAL, org.objectweb.asm.Opcodes.INVOKEINTERFACE -> caller.findVirtual(declared, name, signature);
            case org.objectweb.asm.Opcodes.INVOKESPECIAL -> caller.findSpecial(declared, name, signature, caller.lookupClass());
            default -> throw new IllegalArgumentException("Unsupported recovery invocation");
        };
        return guardedCallSite(caller, type, target, context);
    }

    private static void requireGameCaller(MethodHandles.Lookup caller) {
        Class<?> owner = caller.lookupClass();
        if (!caller.hasFullPrivilegeAccess() || (caller.lookupModes() & MethodHandles.Lookup.ORIGINAL) == 0
                || ForgeOwnership.role(owner.getModule(), Policy.sourcePath(owner.getProtectionDomain())) == null) {
            throw new SecurityException("Recovery requires an actual Forge GAME caller");
        }
    }

    private static java.lang.invoke.CallSite guardedCallSite(MethodHandles.Lookup caller, MethodType type,
                                                             MethodHandle target, String context) {
        MethodHandle original = target.asFixedArity().asType(type);


        try {
            var member = caller.revealDirect(target.asFixedArity());
            if (VALIDATIONS.get(member.getDeclaringClass()).contains(member.getName() + member.getMethodType().toMethodDescriptorString())) {
                return new java.lang.invoke.ConstantCallSite(original);
            }
        } catch (IllegalArgumentException opaqueTarget) {
            return new java.lang.invoke.ConstantCallSite(original);
        }
        Class<?> result = type.returnType();
        MethodHandle recover = MethodHandles.insertArguments(CallRecovery.HANDLER, 1, context);
        MethodHandle empty = MethodHandles.dropArguments(MethodHandles.zero(result), 0, Throwable.class);
        MethodHandle rethrow = MethodHandles.throwException(result, Throwable.class);
        MethodHandle handler = MethodHandles.guardWithTest(recover, empty, rethrow);
        MethodHandle guarded = MethodHandles.catchException(original, Throwable.class, handler);
        LINKED_CALL_SITES.increment();
        return new java.lang.invoke.ConstantCallSite(guarded);
    }

    private static final class CallRecovery {
        static final MethodHandle HANDLER = handler();
        private static MethodHandle handler() {
            try {
                return MethodHandles.publicLookup().findStatic(Compatibility.class, "callFailure",
                        MethodType.methodType(boolean.class, Throwable.class, String.class));
            } catch (ReflectiveOperationException impossible) {
                throw new ExceptionInInitializerError(impossible);
            }
        }
    }

    public static boolean callFailure(Throwable failure, String context) {
        if (TRACE_RECOVERY && failure instanceof LinkageError) failure.printStackTrace(System.err);
        if (!recoverable(failure)) return false;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Throwable> pending = new ArrayDeque<>();
        pending.add(failure);
        while (!pending.isEmpty()) {
            Throwable current = pending.removeFirst();
            if (!seen.add(current)) continue;


            if (current instanceof SecurityException || (current instanceof Exception && !(current instanceof RuntimeException))) return false;
            Throwable cause = current.getCause();
            if (cause != null) pending.add(cause);
            for (Throwable suppressed : current.getSuppressed()) pending.add(suppressed);
        }
        return failure(failure, context);
    }


    @SuppressWarnings("unchecked")
    public static void mapForEach(Object entries,Object action,String context) {
        Map<Object,Object> map=(Map<Object,Object>)Objects.requireNonNull(entries);
        java.util.function.BiConsumer<Object,Object> callback=(java.util.function.BiConsumer<Object,Object>)Objects.requireNonNull(action);
        map.forEach(new java.util.function.BiConsumer<>() {
            @Override public void accept(Object key,Object value) {
                try{callback.accept(key,value);}
                catch(Throwable failure){
                    if(!batchFailure(failure,callback,key,value,context))Compatibility.<RuntimeException>raise(failure);
                }
            }
        });
    }

    @SuppressWarnings("unchecked")
    public static void iterableForEach(Object entries,Object action,String context) {
        Iterable<Object> iterable=(Iterable<Object>)Objects.requireNonNull(entries);
        iterable.forEach(isolatingConsumer(action,context));
    }

    @SuppressWarnings("unchecked")
    public static void iteratorForEach(Object entries,Object action,String context) {
        ((Iterator<Object>)Objects.requireNonNull(entries)).forEachRemaining(isolatingConsumer(action,context));
    }

    @SuppressWarnings("unchecked")
    public static void streamForEach(Object entries,Object action,String context,boolean ordered) {
        java.util.stream.Stream<Object> stream=(java.util.stream.Stream<Object>)Objects.requireNonNull(entries);
        if(ordered)stream.forEachOrdered(isolatingConsumer(action,context));
        else stream.forEach(isolatingConsumer(action,context));
    }

    @SuppressWarnings("unchecked")
    private static java.util.function.Consumer<Object> isolatingConsumer(Object action,String context) {
        java.util.function.Consumer<Object> callback=(java.util.function.Consumer<Object>)Objects.requireNonNull(action);
        return new java.util.function.Consumer<>() {
            @Override public void accept(Object value) {
                try{callback.accept(value);}
                catch(Throwable failure){
                    if(!batchFailure(failure,callback,value,null,context))Compatibility.<RuntimeException>raise(failure);
                }
            }
        };
    }

    private static boolean batchFailure(Throwable failure,Object callback,Object key,Object value,String context) {
        if(!recoverable(failure))return false;
        if(!thirdParty(callback)&&!thirdParty(key)&&!thirdParty(value))return false;
        return failure(failure,context);
    }

    private static boolean thirdParty(Object object) {
        if(object==null)return false;
        Class<?> type=object instanceof Class<?> represented?represented:object.getClass();
        ForgeOwnership.Role module=ForgeOwnership.role(type.getModule(),null);
        if(module!=null)return module==ForgeOwnership.Role.THIRD_PARTY;
        return ForgeOwnership.role(null,Policy.sourcePath(type.getProtectionDomain()))==ForgeOwnership.Role.THIRD_PARTY;
    }


    public static void registryInitCache(Object state) {
        if (state == null) {
            ignoreFailure(new NullPointerException("Missing block state"), "registry:block-state-cache");
            return;
        }
        MethodHandle initializer = REGISTRY_CACHES.get(state.getClass());
        try { initializer.invokeExact(state); }
        catch (Throwable failure) { ignoreFailure(failure, "registry:block-state-cache"); }
    }


    public static boolean skipEmptyModFile(Object file) {
        if (!actualModBuilder(file)) return false;
        return inspectEmptyModFile(file);
    }

    private static boolean inspectEmptyModFile(Object file) {
        if (file == null || java.lang.reflect.Proxy.isProxyClass(file.getClass()) || !Policy.isSystem(file.getClass())) return false;
        try {
            Object rawPath = file.getClass().getMethod("getFilePath").invoke(file);
            if (!(rawPath instanceof java.nio.file.Path path)
                    || ForgeOwnership.role(null, path) != ForgeOwnership.Role.THIRD_PARTY) return false;
            Object scan = file.getClass().getMethod("getScanResult").invoke(file);
            if (scan == null || java.lang.reflect.Proxy.isProxyClass(scan.getClass()) || !Policy.isSystem(scan.getClass())) return false;
            Object targets = scan.getClass().getMethod("getTargets").invoke(scan);


            if (!(targets instanceof Map<?,?> map) || map.getClass() != HashMap.class || !map.isEmpty()) return false;
            DISABLED_MOD_FILES.add(canonical(path));
            RECOVERED.increment();
            count("component:empty-mod-file");
            return true;
        } catch (java.lang.reflect.InvocationTargetException failure) {
            if (failure.getCause() instanceof Error error) throw error;
            throw new IllegalStateException("Cannot inspect mod entry targets", failure.getCause());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot inspect mod entry targets", failure);
        }
    }

    private static boolean actualModBuilder(Object file) {
        Class<?> caller = LOAD_CALLERS.walk(frames -> frames
                .filter(frame -> frame.getDeclaringClass().getNestHost() != Compatibility.class)
                .filter(frame -> !(frame.getDeclaringClass().getClassLoader() == null
                        && frame.getClassName().equals("com.yuan.intercept.boot.BootBridge")))
                .filter(frame -> !(frame.getClassName().equals("com.yuan.intercept.core.BridgeCallbacks")
                        && frame.getDeclaringClass().getClassLoader() == Compatibility.class.getClassLoader()
                        && Policy.isOwnSource(Policy.sourcePath(frame.getDeclaringClass().getProtectionDomain()))))
                .findFirst().filter(frame -> frame.getClassName().equals("net.minecraftforge.fml.ModLoader")
                        && frame.getMethodName().equals("buildMods"))
                .map(StackWalker.StackFrame::getDeclaringClass).orElse(null));
        if (caller == null || file == null || !Policy.isStartupSource(Policy.sourcePath(caller.getProtectionDomain()))) return false;
        try {
            Class<?> modList = Class.forName("net.minecraftforge.fml.ModList", false, caller.getClassLoader());
            if (!Policy.sourcePath(modList.getProtectionDomain()).equals(Policy.sourcePath(caller.getProtectionDomain()))) return false;
            Object mods = modList.getMethod("get").invoke(null);
            if (mods == null) return false;
            Object entries = modList.getMethod("getModFiles").invoke(mods);
            if (!(entries instanceof List<?> infos)) return false;
            for (Object info : infos) {
                if (info == null || java.lang.reflect.Proxy.isProxyClass(info.getClass()) || !Policy.isSystem(info.getClass())) continue;
                if (info.getClass().getMethod("getFile").invoke(info) == file) return true;
            }
            return false;
        } catch (java.lang.reflect.InvocationTargetException failure) {
            if (failure.getCause() instanceof Error error) throw error;
            throw new IllegalStateException("Cannot authenticate the current mod-file builder", failure.getCause());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot authenticate the current mod-file builder", failure);
        }
    }

    public static boolean isDisabledModFile(Object metadata) {
        if (metadata == null || java.lang.reflect.Proxy.isProxyClass(metadata.getClass()) || !Policy.isSystem(metadata.getClass())) return false;
        try {
            Object file = metadata;
            try { file.getClass().getMethod("getFilePath"); }
            catch (NoSuchMethodException info) { file = metadata.getClass().getMethod("getFile").invoke(metadata); }
            if (file == null || java.lang.reflect.Proxy.isProxyClass(file.getClass()) || !Policy.isSystem(file.getClass())) return false;
            Object value = file.getClass().getMethod("getFilePath").invoke(file);
            return value instanceof java.nio.file.Path path && DISABLED_MOD_FILES.contains(canonical(path))
                    && ForgeOwnership.role(null, path) == ForgeOwnership.Role.THIRD_PARTY;
        } catch (java.lang.reflect.InvocationTargetException failure) {
            if (failure.getCause() instanceof Error error) throw error;
            throw new IllegalStateException("Cannot inspect disabled resource file", failure.getCause());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot inspect disabled resource file", failure);
        }
    }


    public static List<?> resourceModFiles(List<?> files) {
        if (files == null) return null;
        List<Object> kept = new ArrayList<>(files.size());
        for (Object file : files) {
            if (isDisabledModFile(file)) count("component:disabled-mod-resources");
            else kept.add(file);
        }
        return kept.size() == files.size() ? files : List.copyOf(kept);
    }

    private static java.nio.file.Path canonical(java.nio.file.Path path) {
        return SourcePaths.canonical(path);
    }

    public static boolean recoverable(Throwable failure) {
        if (failure == null) return false;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Throwable> pending = new ArrayDeque<>();
        pending.add(failure);
        while (!pending.isEmpty()) {
            Throwable current = pending.removeFirst();
            if (!seen.add(current)) continue;
            if (seen.size() > 256 || current instanceof VirtualMachineError || current instanceof ThreadDeath
                    || current instanceof VerifyError || current instanceof ClassFormatError
                    || current instanceof InterruptedException || current instanceof java.util.concurrent.CancellationException
                    || (current instanceof IOException && !(current instanceof FileNotFoundException))) return false;
            if (controlSignal(current)) return false;
            if (current instanceof FileNotFoundException && outputFailure(current)) return false;
            Throwable cause = current.getCause();
            if (cause != null) pending.add(cause);
            for (Throwable suppressed : current.getSuppressed()) pending.add(suppressed);
        }
        return true;
    }

    private static boolean controlSignal(Throwable failure) {
        Class<?> type = failure.getClass();
        if (ForgeOwnership.role(type.getModule(), Policy.sourcePath(type.getProtectionDomain())) != ForgeOwnership.Role.PLATFORM) return false;
        List<java.lang.reflect.Field> constants = CONTROL_CONSTANTS.get(type);
        if (constants.isEmpty() || failure.getStackTrace().length != 0) return false;
        for (var field : constants) {
            try { if (field.get(null) == failure) return true; }
            catch (IllegalAccessException inaccessible) { return true; }
        }
        return false;
    }

    private static boolean outputFailure(Throwable failure) {
        for (StackTraceElement frame : failure.getStackTrace()) {
            String owner = frame.getClassName(), method = frame.getMethodName();
            if (owner.equals("java.io.FileOutputStream") || owner.equals("java.io.FileWriter")
                    || owner.equals("java.io.RandomAccessFile")) return true;
            if (owner.equals("java.nio.file.Files") && Set.of("write", "writeString", "newOutputStream", "newBufferedWriter", "move", "copy").contains(method)) return true;
        }
        return false;
    }

    public static void weavingFallback(Throwable failure, String className) {
        if (!recoverable(failure)) Compatibility.<RuntimeException>raise(failure);
        WEAVING_FALLBACKS.increment();
        count("weaving:" + className + "|" + failure.getClass().getName());
    }

    public static boolean versionAllowed(String id, String installed, String range) {
        if (!com.yuan.intercept.weave.CompatibilityPatches.allowForgeVersion(id, installed, range)) return false;
        VERSION_RELAXATIONS.increment();
        count("version:" + id + ':' + installed + ':' + range);
        return true;
    }


    public static boolean protocolAllowed(Object supplier) {
        return protocolSupplier(supplier) != null;
    }

    public static java.util.function.Supplier<String> protocolSupplier(Object supplier) {
        try {
            Object value = ((java.util.function.Supplier<?>) supplier).get();
            if (value instanceof String version) return () -> version;
            RECOVERED.increment();
            count("component:empty-network-protocol");
            return null;
        } catch (Throwable failure) {
            if (!failure(failure, "component:network-protocol")) Compatibility.<RuntimeException>raise(failure);
            return null;
        }
    }


    public static void event(Object dispatcher, Object listener, Object event) throws Throwable {
        try { DISPATCHERS.get(dispatcher.getClass()).invokeExact(dispatcher, listener, event); }
        catch (Throwable failure) {
            if (!failure(failure, "event:" + (listener == null ? "null" : listener.getClass().getName())
                    + ':' + (event == null ? "null" : event.getClass().getName()))) throw failure;
        }
    }

    private static void count(String key) {
        if (COUNTS.size() < 512 || COUNTS.containsKey(key)) COUNTS.computeIfAbsent(key, ignored -> new LongAdder()).increment();
    }

    public static Map<String, Long> snapshot() {
        Map<String, Long> result = new TreeMap<>();
        COUNTS.forEach((key, value) -> result.put(key, value.sum()));
        result.put("total.recovered", RECOVERED.sum());
        result.put("total.versionRelaxations", VERSION_RELAXATIONS.sum());
        result.put("total.weavingFallbacks", WEAVING_FALLBACKS.sum());
        result.put("total.linkedCallSites", LINKED_CALL_SITES.sum());
        return Collections.unmodifiableMap(result);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void raise(Throwable failure) throws T { throw (T) failure; }
}

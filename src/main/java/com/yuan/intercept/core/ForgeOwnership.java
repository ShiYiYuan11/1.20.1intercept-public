package com.yuan.intercept.core;

import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;


public final class ForgeOwnership {
    public enum Role { PLATFORM, THIRD_PARTY }

    private record FileOwner(Path source, String moduleName, Set<String> ids, Role role) { }

    static final class Snapshot {
        final Map<Module, Role> modules;
        final Map<Path, Role> sources;
        Snapshot(Map<Module, Role> modules, Map<Path, Role> sources) {
            this.modules = Collections.unmodifiableMap(new IdentityHashMap<>(modules));
            Map<Path, Role> normalized = new HashMap<>();
            sources.forEach((path, role) -> normalized.put(canonical(path), role));
            this.sources = Map.copyOf(normalized);
        }
    }

    private record State(Snapshot snapshot, long generation,
                         boolean filesReady, boolean modulesReady) { }

    private static volatile State state = new State(new Snapshot(Map.of(), Map.of()), 0, false, false);
    private static final StackWalker CALLERS = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static volatile Class<?> coordinator;

    private ForgeOwnership() { }

    public static void initialize() { generation(); }
    public static long generation() { return state.generation; }


    public static Role role(Module module, Path source) {
        Snapshot snapshot = state.snapshot;
        Role file = source == null ? null : snapshot.sources.get(canonical(source));
        Role owner = module == null ? null : snapshot.modules.get(module);
        if (file == Role.THIRD_PARTY || owner == Role.THIRD_PARTY) return Role.THIRD_PARTY;
        return file != null ? file : owner;
    }

    public static Map<String, Object> status() {
        State current = state;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generation", current.generation);
        result.put("filesReady", current.filesReady);
        result.put("modulesReady", current.modulesReady);
        result.put("files", current.snapshot.sources.size());
        result.put("modules", current.snapshot.modules.size());
        result.put("thirdPartyFiles", current.snapshot.sources.values().stream().filter(r -> r == Role.THIRD_PARTY).count());
        result.put("thirdPartyModules", current.snapshot.modules.values().stream().filter(r -> r == Role.THIRD_PARTY).count());
        return Collections.unmodifiableMap(result);
    }


    public static synchronized void captureFiles(Object loadingList) {
        authenticate(loadingList);
        List<FileOwner> files = readFiles(loadingList);
        Map<Path, Role> sources = new HashMap<>();
        for (FileOwner file : files) sources.merge(file.source, file.role, ForgeOwnership::stricter);
        publish(new Snapshot(Map.of(), sources), false);
        System.out.println("[intercept] Forge ownership files=" + sources.size()
                + " thirdParty=" + sources.values().stream().filter(r -> r == Role.THIRD_PARTY).count());
    }


    public static synchronized void bindLayer(Object loadingList, ModuleLayer layer) {
        authenticate(loadingList);
        if (layer == null) throw new IllegalStateException("Missing Forge GAME layer");
        List<FileOwner> files = readFiles(loadingList);
        Map<Path, Role> sources = new HashMap<>();
        Map<Module, Role> modules = new IdentityHashMap<>();
        for (FileOwner file : files) {
            sources.merge(file.source, file.role, ForgeOwnership::stricter);
            Module module = layer.findModule(file.moduleName).orElseThrow(() ->
                    new IllegalStateException("Missing Forge module " + file.moduleName));

            if (module.getLayer() != layer) throw new IllegalStateException("Wrong layer for " + file.moduleName);
            Path location = moduleSource(module);
            if (location != null && !location.equals(file.source)) {
                throw new IllegalStateException("Forge module/file mismatch for " + file.moduleName);
            }
            modules.merge(module, file.role, ForgeOwnership::stricter);
        }
        publish(new Snapshot(modules, sources), true);
        System.out.println("[intercept] Forge ownership GAME modules=" + modules.size()
                + " thirdParty=" + modules.values().stream().filter(r -> r == Role.THIRD_PARTY).count());
    }

    private static Role stricter(Role a, Role b) {
        return a == Role.THIRD_PARTY || b == Role.THIRD_PARTY ? Role.THIRD_PARTY : Role.PLATFORM;
    }


    private static synchronized void publish(Snapshot snapshot, boolean modulesReady) {
        State old = state;
        state = new State(snapshot, old.generation + 1, true, modulesReady);
    }

    private static Role classify(Path source, Set<String> ids) {
        if (Policy.isOwnSource(source)) return Role.PLATFORM;
        if (ids.size() == 1) {
            String id = ids.iterator().next();
            if ((id.equals("minecraft") && Policy.isVersionSource(source)) || platformSource(source, id)) {
                return Role.PLATFORM;
            }
        }
        return Role.THIRD_PARTY;
    }

    private static boolean platformSource(Path source, String id) {
        return StartupSources.platform(source, id);
    }

    private static List<FileOwner> readFiles(Object loadingList) {
        Object value = call(loadingList, "getModFiles");
        if (!(value instanceof List<?> infos)) throw new IllegalStateException("Invalid Forge file list");
        java.util.ArrayList<FileOwner> files = new java.util.ArrayList<>();
        for (Object info : infos) {
            Object file = call(info, "getFile");
            Object rawPath = call(file, "getFilePath");
            Object rawName = call(info, "moduleName");
            Object rawMods = call(info, "getMods");
            if (!(rawPath instanceof Path path) || !(rawName instanceof String name) || name.isBlank()
                    || !(rawMods instanceof List<?> mods)) throw new IllegalStateException("Invalid Forge file metadata");
            Set<String> ids = new LinkedHashSet<>();
            for (Object mod : mods) {
                Object id = call(mod, "getModId");
                if (!(id instanceof String text) || text.isBlank()) throw new IllegalStateException("Invalid Forge mod id");
                ids.add(text);
            }
            Path source = canonical(path);
            Set<String> immutableIds = Set.copyOf(ids);
            files.add(new FileOwner(source, name, immutableIds, classify(source, immutableIds)));
        }
        return List.copyOf(files);
    }

    private static void authenticate(Object loadingList) {
        Class<?> caller = CALLERS.walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
                .filter(type -> type.getNestHost() != ForgeOwnership.class && !bridgeAdapter(type))
                .filter(type -> !(type.getClassLoader() == null && type.getName().equals("com.yuan.intercept.boot.BootBridge")))
                .findFirst().orElse(null));
        if (caller == null || !caller.getName().equals("net.minecraftforge.fml.loading.FMLLoader")
                || !Policy.isStartupSource(Policy.sourcePath(caller.getProtectionDomain()))) {
            throw new SecurityException("Only the actual Forge loading coordinator may publish ownership");
        }
        if (coordinator != null && coordinator != caller) throw new SecurityException("Different Forge coordinator");
        if (loadingList == null || !loadingList.getClass().getName().equals("net.minecraftforge.fml.loading.LoadingModList")
                || !Policy.isStartupSource(Policy.sourcePath(loadingList.getClass().getProtectionDomain()))) {
            throw new IllegalStateException("Missing actual Forge loading list");
        }
        try {
            if (caller.getMethod("getLoadingModList").invoke(null) != loadingList) {
                throw new SecurityException("Different Forge loading list");
            }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot validate Forge loading list", failure);
        }
        coordinator = caller;
    }

    private static boolean bridgeAdapter(Class<?> type) {


        return type.getName().equals("com.yuan.intercept.core.BridgeCallbacks")
                && type.getClassLoader() == ForgeOwnership.class.getClassLoader()
                && Policy.isOwnSource(Policy.sourcePath(type.getProtectionDomain()));
    }

    private static Object call(Object target, String name) {
        try {
            return target.getClass().getMethod(name).invoke(target);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Error error) throw error;
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Forge metadata method failed: " + name, cause);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot read Forge metadata: " + name, failure);
        }
    }

    private static Path moduleSource(Module module) {
        return module.getLayer().configuration().findModule(module.getName())
                .flatMap(resolved -> resolved.reference().location()).map(uri -> Policy.origin(uri.toString())).orElse(null);
    }

    private static Path canonical(Path path) {
        return SourcePaths.canonical(path);
    }
}

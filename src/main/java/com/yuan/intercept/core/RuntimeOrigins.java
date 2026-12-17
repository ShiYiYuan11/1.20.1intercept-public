package com.yuan.intercept.core;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.Manifest;


public final class RuntimeOrigins {
    private static final String FML = "fmlloader";
    private static final String MODLAUNCHER = "cpw.mods.modlauncher";
    private static final String SECURE_JAR = "cpw.mods.securejarhandler";
    private static final String FML_LOADER = "net.minecraftforge.fml.loading.FMLLoader";
    private static final String LOCATOR = "net.minecraftforge.fml.loading.moddiscovery.MinecraftLocator";
    private static final String LOCATED_PATHS = "net.minecraftforge.fml.loading.targets.CommonLaunchHandler$LocatedPaths";
    private static final String CLIENT_HANDLER = "net.minecraftforge.fml.loading.targets.ForgeClientLaunchHandler";
    private static final String SERVER_HANDLER = "net.minecraftforge.fml.loading.targets.ForgeServerLaunchHandler";
    private static final String[] MOD_METADATA = {
            "META-INF/mods.toml", "META-INF/neoforge.mods.toml", "fabric.mod.json", "quilt.mod.json", "mcmod.info"
    };
    private static final StackWalker CALLERS = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);


    static final class Snapshot {
        final Map<Module, Path> modules;
        final Set<Path> trustedSources;
        final Set<Path> minecraftSources;
        final Set<Path> forgeSources;

        Snapshot(Map<Module, Path> modules, Set<Path> trustedSources,
                 Set<Path> minecraftSources, Set<Path> forgeSources) {
            Map<Module, Path> identities = new IdentityHashMap<>();
            modules.forEach((module, path) -> identities.put(module, canonical(path)));
            this.modules = Collections.unmodifiableMap(identities);
            this.trustedSources = canonicalSet(trustedSources);
            this.minecraftSources = canonicalSet(minecraftSources);
            this.forgeSources = canonicalSet(forgeSources);
        }
    }

    private record ResourceOrigin(String target, String module, URI uri, Path source) { }
    private record State(Snapshot origins, ModuleLayer bootstrap, Object handler, Object manager,
                         Set<ResourceOrigin> resources, long generation) { }

    private static volatile State state = new State(
            new Snapshot(Map.of(), Set.of(), Set.of(), Set.of()), null, null, null, Set.of(), 0);

    private RuntimeOrigins() { }


    public static void initialize() {
        StartupSources.candidates();
        StartupSources.trusted();
        generation();
    }

    public static long generation() { return state.generation; }

    public static boolean trusted(Path source) {
        return source != null && state.origins.trustedSources.contains(canonical(source));
    }

    public static boolean platform(Path source, String builtinId) {
        if (source == null || builtinId == null) return false;
        Snapshot origins = state.origins;
        Path path = canonical(source);
        return switch (builtinId) {
            case "minecraft" -> origins.minecraftSources.contains(path);
            case "forge" -> origins.forgeSources.contains(path);
            default -> false;
        };
    }

    public static boolean platformModule(Module module) {
        return module != null && state.origins.modules.containsKey(module);
    }


    public static Map<String, Object> snapshot() {
        State current = state;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generation", current.generation);
        result.put("bootstrapReady", current.bootstrap != null);
        result.put("productionPathsReady", current.handler != null);
        result.put("managerReady", current.manager != null);
        result.put("modules", current.origins.modules.size());
        result.put("sources", current.origins.trustedSources.size());
        result.put("minecraftSources", current.origins.minecraftSources.size());
        result.put("forgeCandidates", current.origins.forgeSources.size());
        result.put("resources", current.resources.size());
        result.put("resourceSources", current.resources.stream().map(ResourceOrigin::source).distinct().count());
        return Collections.unmodifiableMap(result);
    }


    public static synchronized void captureBootstrap(ModuleLayer layer) {
        Module bootModule = ModuleLayer.boot().findModule("cpw.mods.bootstraplauncher")
                .orElseThrow(() -> new SecurityException("Missing actual BootstrapLauncher module"));
        Class<?> expected = Class.forName(bootModule, "cpw.mods.bootstraplauncher.BootstrapLauncher");
        Class<?> caller = caller();
        if (expected == null || caller == null || caller.getNestHost() != expected) {
            throw new SecurityException("Only the actual BootstrapLauncher may publish its layer");
        }
        if (layer == null || layer == ModuleLayer.boot() || !layer.parents().contains(ModuleLayer.boot())) {
            throw new IllegalStateException("Missing actual child bootstrap layer");
        }
        State old = state;
        if (old.bootstrap != null && old.bootstrap != layer) {
            throw new SecurityException("Different bootstrap layer");
        }
        Set<Path> declared = StartupSources.candidates();
        Set<Path> plain = StartupSources.trust(declared);
        Set<Path> sources = new LinkedHashSet<>(old.origins.trustedSources);
        Map<Module, Path> modules = new IdentityHashMap<>(old.origins.modules);
        for (ModuleLayer actualLayer : List.of(ModuleLayer.boot(), layer)) {
            for (Module module : actualLayer.modules()) {
                if (module.getLayer() != actualLayer) throw new IllegalStateException("Bootstrap module belongs to another layer");
                if (actualLayer == ModuleLayer.boot() && !StartupSources.bootModule(module)) continue;
                Path source = moduleSource(module);


                if (source != null && declared.contains(source) && plain.contains(source)) {
                    sources.add(source);
                    modules.put(module, source);
                }
            }
        }
        Snapshot next = new Snapshot(modules, sources, old.origins.minecraftSources, old.origins.forgeSources);
        publish(next, layer, old.handler, old.manager, old.resources);
        System.out.println("[intercept] runtime bootstrap modules=" + modules.size() + " sources=" + sources.size());
    }


    public static synchronized void capturePaths(Object locatedPaths) {
        State old = authenticate(FML, LOCATOR);
        Class<?> pathsType = frameworkClass(old, FML, LOCATED_PATHS);
        if (locatedPaths == null || locatedPaths.getClass() != pathsType) {
            throw new IllegalStateException("Missing actual Forge located paths");
        }
        Class<?> fmlLoader = frameworkClass(old, FML, FML_LOADER);
        Object handler = invoke(fmlLoader, null, "getLaunchHandler");
        if (handler == null) throw new IllegalStateException("Missing actual Forge launch handler");
        Class<?> client = frameworkClass(old, FML, CLIENT_HANDLER);
        Class<?> server = frameworkClass(old, FML, SERVER_HANDLER);


        if (handler.getClass() != client && handler.getClass() != server) return;
        if (!Boolean.TRUE.equals(invoke(handler.getClass(), handler, "isProduction"))
                || !Boolean.TRUE.equals(invoke(fmlLoader, null, "isProduction"))) {
            throw new IllegalStateException("Production Forge handler has inconsistent mode");
        }
        if (old.handler != null && old.handler != handler) throw new SecurityException("Different Forge launch handler");

        Set<Path> minecraft = metadataFiltered(paths(invoke(pathsType, locatedPaths, "minecraftPaths")));
        Set<Path> artifacts = metadataFiltered(paths(invoke(pathsType, locatedPaths, "otherArtifacts")));
        Set<Path> forge = new LinkedHashSet<>();
        for (Object group : jdkList(invoke(pathsType, locatedPaths, "otherModPaths"))) forge.addAll(paths(group));
        if (old.handler != null && (!old.origins.minecraftSources.equals(minecraft)
                || !old.origins.forgeSources.equals(forge)
                || !old.origins.trustedSources.containsAll(artifacts))) {
            throw new SecurityException("Forge platform selection changed after capture");
        }
        Set<Path> sources = new LinkedHashSet<>(old.origins.trustedSources);
        sources.addAll(minecraft);
        sources.addAll(artifacts);
        Map<Module, Path> modules = new IdentityHashMap<>(old.origins.modules);
        Snapshot next = new Snapshot(modules, sources, minecraft, forge);
        if (old.manager != null) next = bindLayers(old, old.manager, next);
        publish(next, old.bootstrap, handler, old.manager, old.resources);
        System.out.println("[intercept] runtime platform minecraft=" + minecraft.size()
                + " artifacts=" + artifacts.size() + " forgeCandidates=" + forge.size());
    }


    public static synchronized void captureResources(Object resources, Object manager) {
        State old = authenticate(FML, FML_LOADER);
        Class<?> resourceType = frameworkClass(old, MODLAUNCHER,
                "cpw.mods.modlauncher.api.ITransformationService$Resource");
        Class<?> layerType = frameworkClass(old, MODLAUNCHER,
                "cpw.mods.modlauncher.api.IModuleLayerManager$Layer");
        Class<?> jarType = frameworkClass(old, SECURE_JAR, "cpw.mods.jarhandling.SecureJar");
        Class<?> providerType = frameworkClass(old, SECURE_JAR, "cpw.mods.jarhandling.SecureJar$ModuleDataProvider");
        Set<ResourceOrigin> discovered = new LinkedHashSet<>(old.resources);
        for (Object resource : jdkList(resources)) {
            if (resource == null || resource.getClass() != resourceType) {
                throw new IllegalStateException("Invalid actual Forge scan resource");
            }
            Object target = invoke(resourceType, resource, "target");
            if (target == null || target.getClass() != layerType || !(target instanceof Enum<?> layer)) {
                throw new IllegalStateException("Invalid actual resource target layer");
            }
            for (Object jar : jdkList(invoke(resourceType, resource, "resources"))) {
                requireFrameworkObject(jar, jarType);
                Object rawSource = invoke(jarType, jar, "getPrimaryPath");
                Object provider = invoke(jarType, jar, "moduleDataProvider");
                requireFrameworkObject(provider, providerType);
                Object rawUri = invoke(providerType, provider, "uri");
                Object rawName = invoke(providerType, provider, "name");
                if (!(rawSource instanceof Path source) || !(rawUri instanceof URI uri)
                        || !(rawName instanceof String name) || name.isBlank()) {
                    throw new IllegalStateException("Invalid actual SecureJar origin");
                }
                discovered.add(new ResourceOrigin(layer.name(), name, uri, canonical(source)));
            }
        }
        Object actualManager = old.manager;
        Snapshot next = old.origins;
        if (manager != null) {
            authenticateManager(old, manager);
            if (actualManager != null && actualManager != manager) throw new SecurityException("Different Forge layer manager");
            actualManager = manager;
            next = bindLayers(old, manager, next);
        }
        publish(next, old.bootstrap, old.handler, actualManager, discovered);
    }

    private static State authenticate(String moduleName, String className) {
        State current = state;
        Class<?> expected = frameworkClass(current, moduleName, className);
        Class<?> caller = caller();
        if (caller == null || caller.getNestHost() != expected) {
            throw new SecurityException("Only the actual framework lifecycle may publish runtime origins");
        }
        return current;
    }

    private static Class<?> caller() {
        return CALLERS.walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
                .filter(type -> type.getNestHost() != RuntimeOrigins.class && !bridgeAdapter(type))
                .filter(type -> !(type.getClassLoader() == null
                        && type.getName().equals("com.yuan.intercept.boot.BootBridge")))
                .findFirst().orElse(null));
    }

    private static boolean bridgeAdapter(Class<?> type) {
        return type.getName().equals("com.yuan.intercept.core.BridgeCallbacks")
                && type.getClassLoader() == RuntimeOrigins.class.getClassLoader()
                && Policy.isOwnSource(Policy.sourcePath(type.getProtectionDomain()));
    }

    private static Class<?> frameworkClass(State current, String moduleName, String className) {
        if (current.bootstrap == null) throw new SecurityException("Framework bootstrap origin is not ready");
        Module module = current.bootstrap.findModule(moduleName)
                .orElseThrow(() -> new SecurityException("Missing actual framework module " + moduleName));
        boolean actualLayer = module.getLayer() == current.bootstrap
                || (module.getLayer() == ModuleLayer.boot()
                    && ModuleLayer.boot().findModule(moduleName).orElse(null) == module);
        if (!actualLayer || !current.origins.modules.containsKey(module)
                || (moduleName.equals(FML) && module.getLayer() != current.bootstrap)) {
            throw new SecurityException("Untrusted framework module " + moduleName);
        }
        Class<?> type = Class.forName(module, className);
        if (type == null || type.getModule() != module) throw new SecurityException("Missing actual framework class " + className);
        return type;
    }

    private static void requireFrameworkObject(Object object, Class<?> api) {
        if (object == null || !api.isInstance(object) || object.getClass().getModule() != api.getModule()) {
            throw new SecurityException("Foreign implementation of " + api.getName());
        }
    }

    private static void authenticateManager(State current, Object manager) {
        Class<?> managerType = frameworkClass(current, MODLAUNCHER, "cpw.mods.modlauncher.ModuleLayerHandler");
        if (manager.getClass() != managerType) throw new SecurityException("Foreign module layer manager");
        Class<?> launcherType = frameworkClass(current, MODLAUNCHER, "cpw.mods.modlauncher.Launcher");
        try {
            Object launcher = launcherType.getField("INSTANCE").get(null);
            Object value = invoke(launcherType, launcher, "findLayerManager");
            if (!(value instanceof Optional<?> actual) || actual.orElse(null) != manager) {
                throw new SecurityException("Different actual launcher layer manager");
            }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot validate actual launcher manager", failure);
        }
    }

    private static Snapshot bindLayers(State current, Object manager, Snapshot origins) {
        Class<?> managerApi = frameworkClass(current, MODLAUNCHER, "cpw.mods.modlauncher.api.IModuleLayerManager");
        Class<?> layerType = frameworkClass(current, MODLAUNCHER, "cpw.mods.modlauncher.api.IModuleLayerManager$Layer");
        Map<Module, Path> modules = new IdentityHashMap<>(origins.modules);
        try {
            Method getLayer = managerApi.getMethod("getLayer", layerType);
            for (Object kind : layerType.getEnumConstants()) {
                Object value = getLayer.invoke(manager, kind);
                if (!(value instanceof Optional<?> available)) throw new IllegalStateException("Invalid module layer result");
                if (available.isEmpty()) continue;
                if (!(available.get() instanceof ModuleLayer layer) || !descendsFrom(layer, current.bootstrap)) {
                    throw new SecurityException("Layer is outside the actual bootstrap hierarchy");
                }
                for (Module module : layer.modules()) {
                    if (module.getLayer() != layer) throw new IllegalStateException("Wrong actual module layer");
                    Path source = moduleSource(module);
                    if (source != null && (origins.trustedSources.contains(source)
                            || (module.getName().equals("forge") && origins.forgeSources.contains(source)))) {
                        modules.put(module, source);
                    }
                }
            }
        } catch (InvocationTargetException failure) {
            throw metadataFailure("Module layer lookup failed", failure);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot inspect actual launcher layers", failure);
        }
        return new Snapshot(modules, origins.trustedSources, origins.minecraftSources, origins.forgeSources);
    }

    private static boolean descendsFrom(ModuleLayer layer, ModuleLayer ancestor) {
        if (layer == ancestor) return true;
        for (ModuleLayer parent : layer.parents()) if (descendsFrom(parent, ancestor)) return true;
        return false;
    }

    private static Set<Path> paths(Object value) {
        Set<Path> result = new LinkedHashSet<>();
        for (Object entry : jdkList(value)) {
            if (!(entry instanceof Path path)) throw new IllegalStateException("Invalid actual Forge path");
            result.add(canonical(path));
        }
        return Set.copyOf(result);
    }

    private static List<?> jdkList(Object value) {
        if (!(value instanceof List<?> list) || value.getClass().getModule() != Object.class.getModule()) {
            throw new SecurityException("Foreign lifecycle collection");
        }
        return list;
    }

    private static Set<Path> metadataFiltered(Set<Path> paths) {
        Set<Path> result = new LinkedHashSet<>();
        for (Path path : paths) {
            if (SourcePaths.physical(path)) {
                if (StartupSources.trust(Set.of(path)).contains(path)) result.add(path);
            } else if (plainSelectedDirectory(path)) {
                result.add(path);
            }
        }
        return Set.copyOf(result);
    }


    private static boolean plainSelectedDirectory(Path root) {
        if (!Files.isDirectory(root)) return false;
        try {
            for (String metadata : MOD_METADATA) {
                Path entry = root.resolve(metadata);
                if (Files.exists(entry) || !Files.notExists(entry)) return false;
            }
            Path manifest = root.resolve("META-INF/MANIFEST.MF");
            if (!Files.exists(manifest)) return Files.notExists(manifest);
            try (InputStream input = Files.newInputStream(manifest)) {
                String type = new Manifest(input).getMainAttributes().getValue("FMLModType");
                if (type == null) return true;
                return switch (type.trim().toUpperCase(Locale.ROOT)) {
                    case "LIBRARY", "GAMELIBRARY", "LANGPROVIDER", "FMLLANGPROVIDER" -> true;
                    default -> false;
                };
            }
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    private static Object invoke(Class<?> api, Object target, String name) {
        try {
            return api.getMethod(name).invoke(target);
        } catch (InvocationTargetException failure) {
            throw metadataFailure("Framework metadata method failed: " + name, failure);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot read framework metadata: " + name, failure);
        }
    }

    private static RuntimeException metadataFailure(String message, InvocationTargetException failure) {
        Throwable cause = failure.getCause();
        if (cause instanceof Error error) throw error;
        if (cause instanceof RuntimeException runtime) return runtime;
        return new IllegalStateException(message, cause);
    }

    private static Path moduleSource(Module module) {
        if (module.getLayer() == null) return null;
        return module.getLayer().configuration().findModule(module.getName())
                .flatMap(resolved -> resolved.reference().location())
                .filter(uri -> !"jrt".equalsIgnoreCase(uri.getScheme()))
                .map(uri -> Policy.origin(uri.toString())).orElse(null);
    }

    private static Set<Path> canonicalSet(Set<Path> paths) {
        Set<Path> result = new LinkedHashSet<>();
        for (Path path : paths) result.add(canonical(path));
        return Set.copyOf(result);
    }

    private static Path canonical(Path path) { return SourcePaths.canonical(path); }


    private static synchronized void publish(Snapshot snapshot) {
        State old = state;
        publish(snapshot, old.bootstrap, old.handler, old.manager, old.resources);
    }

    private static void publish(Snapshot snapshot, ModuleLayer bootstrap, Object handler,
                                Object manager, Set<ResourceOrigin> resources) {
        state = new State(snapshot, bootstrap, handler, manager, Set.copyOf(resources), state.generation + 1);
    }
}

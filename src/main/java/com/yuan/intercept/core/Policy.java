package com.yuan.intercept.core;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;


public final class Policy {
    private static final Path OWN_SOURCE = origin(Policy.class.getProtectionDomain().getCodeSource().getLocation());
    private static final Set<Path> STARTUP_SOURCES = StartupSources.trusted();
    private static final Set<Path> VERSION_JARS = MinecraftClientSources.sources();
    private static final Map<String, byte[]> OWN_DEFINITIONS = new ConcurrentHashMap<>();
    private static final Class<?> REFLECTION_LOADER = reflectionLoader();

    private Policy() { }


    public static void initialize() {
        ownDefinition("com/yuan/intercept/core/Policy");
    }


    public static boolean isOwnDefinition(String name, byte[] bytes) {
        if (name == null || !name.startsWith("com/yuan/intercept/")) return false;
        byte[] known = ownDefinition(name);
        return known.length != 0 && Arrays.equals(known, canonicalClass(bytes));
    }

    private static byte[] ownDefinition(String name) {
        return OWN_DEFINITIONS.computeIfAbsent(name, key -> {
            try {
                byte[] bytes;
                if (java.nio.file.Files.isDirectory(OWN_SOURCE)) {
                    Path file = OWN_SOURCE.resolve(key + ".class");
                    if (!java.nio.file.Files.exists(file)) return new byte[0];
                    bytes = java.nio.file.Files.readAllBytes(file);
                } else {
                    try (JarFile jar = new JarFile(OWN_SOURCE.toFile())) {
                        var entry = jar.getJarEntry(key + ".class");
                        if (entry == null) return new byte[0];
                        try (var in = jar.getInputStream(entry)) { bytes = in.readAllBytes(); }
                    }
                }
                return canonicalClass(bytes);
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot authenticate agent class " + key, failure);
            }
        });
    }

    private static byte[] canonicalClass(byte[] bytes) {
        ClassWriter writer = new ClassWriter(0);
        new ClassReader(bytes).accept(writer, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return writer.toByteArray();
    }

    public static boolean isSystem(Class<?> type) {
        if (type.isArray()) {
            return isSystem(type.getComponentType());
        }
        if (type.isPrimitive() || runtimeModule(type.getModule()) || reflectionInfrastructure(type.getClassLoader())) {
            return true;
        }
        ProtectionDomain domain = type.getProtectionDomain();
        ForgeOwnership.Role owner = ForgeOwnership.role(type.getModule(), sourcePath(domain));
        if (owner != null) return owner == ForgeOwnership.Role.PLATFORM;
        if (domain != null && domain.getCodeSource() != null && domain.getCodeSource().getLocation() != null) return trusted(domain);
        return StartupSources.bootModule(type.getModule()) || RuntimeOrigins.platformModule(type.getModule())
                || isGeneratedInfrastructure(type.getClassLoader());
    }

    public static boolean isSystem(Module module, ClassLoader loader, String name, ProtectionDomain domain) {
        if (runtimeModule(module) || reflectionInfrastructure(loader)) {
            return true;
        }
        ForgeOwnership.Role owner = ForgeOwnership.role(module, sourcePath(domain));
        if (owner != null) return owner == ForgeOwnership.Role.PLATFORM;

        if (domain != null && domain.getCodeSource() != null && domain.getCodeSource().getLocation() != null) {
            return trusted(domain);
        }
        if (StartupSources.bootModule(module) || RuntimeOrigins.platformModule(module) || isGeneratedInfrastructure(loader)) return true;


        return false;
    }

    private static Class<?> reflectionLoader() {
        try { return Class.forName("jdk.internal.reflect.DelegatingClassLoader", false, null); }
        catch (ClassNotFoundException unsupported) { throw new ExceptionInInitializerError(unsupported); }
    }

    private static boolean reflectionInfrastructure(ClassLoader loader) {

        return loader != null && loader.getClass() == REFLECTION_LOADER;
    }

    public static boolean isReflectionClass(Class<?> type) { return reflectionInfrastructure(type.getClassLoader()); }

    public static Path sourcePath(ProtectionDomain domain) {
        CodeSource source = domain == null ? null : domain.getCodeSource();
        return source == null || source.getLocation() == null ? null : origin(source.getLocation());
    }

    public static boolean isGeneratedInfrastructure(ClassLoader loader) {
        if (loader == null) return false;
        Class<?> loaderClass = loader.getClass();
        String name = loaderClass.getName();
        return (name.equals("org.openjdk.nashorn.internal.runtime.StructureLoader")
                || name.equals("org.openjdk.nashorn.internal.runtime.ScriptLoader")
                || name.equals("net.minecraftforge.eventbus.ClassLoaderFactory$ASMClassLoader")) && trusted(loaderClass.getProtectionDomain());
    }

    public static boolean isModClass(ClassLoader loader, String name) {
        return !isSystem(loader, name);
    }

    public static boolean isModClass(ClassLoader loader, String name, ProtectionDomain domain) {
        return !isSystem(null, loader, name, domain);
    }

    public static boolean isSystem(ClassLoader loader, String name) {
        if (name == null) {
            return false;
        }
        URL resource = loader == null ? ClassLoader.getSystemResource(name + ".class")
                : loader.getResource(name + ".class");
        return resource != null && trusted(resource);
    }

    public static boolean isForeign(ClassLoader loader, String name) {
        return isModClass(loader, name);
    }

    public static boolean spoofedMinecraft(ClassLoader loader, String name) {
        return name != null && name.startsWith("net/minecraft/") && isModClass(loader, name);
    }

    private static boolean runtimeModule(Module module) {
        if (module == null || !module.isNamed()) {
            return false;
        }


        if (module.getLayer() == null && module.getDescriptor().modifiers()
                .contains(java.lang.module.ModuleDescriptor.Modifier.SYNTHETIC)) {
            return true;
        }
        if (module.getLayer() != ModuleLayer.boot()) {
            return false;
        }
        return ModuleLayer.boot().configuration().findModule(module.getName())
                .flatMap(resolved -> resolved.reference().location())
                .map(location -> "jrt".equals(location.getScheme())).orElse(false);
    }

    private static boolean trusted(ProtectionDomain domain) {
        CodeSource source = domain == null ? null : domain.getCodeSource();
        return source != null && source.getLocation() != null && trusted(source.getLocation());
    }

    private static boolean trusted(URL location) {
        if ("jrt".equals(location.getProtocol())) {
            return true;
        }
        return trustedPath(origin(location));
    }

    private static boolean trustedPath(Path path) {
        if (path == null) {
            return false;
        }
        ForgeOwnership.Role owner = ForgeOwnership.role(null, path);
        if (owner != null) return owner == ForgeOwnership.Role.PLATFORM;
        return isOwnSource(path) || isVersionSource(path) || isStartupSource(path);
    }

    static boolean isOwnSource(Path path) { return SourcePaths.physical(path) && path.equals(OWN_SOURCE); }
    static boolean isVersionSource(Path path) { return SourcePaths.physical(path) && VERSION_JARS.contains(path); }
    static boolean isStartupSource(Path path) { return SourcePaths.physical(path)
            && (STARTUP_SOURCES.contains(path) || RuntimeOrigins.trusted(path)); }

    public static long generation() { return ForgeOwnership.generation() + RuntimeOrigins.generation(); }


    static Path origin(URL url) {
        if (url == null || "jrt".equals(url.getProtocol())) {
            return null;
        }
        return origin(url.toExternalForm());
    }

    static Path origin(String externalForm) {
        Path container = SourcePaths.container(externalForm);
        if (container != null) return container;

        if (externalForm != null && externalForm.startsWith("jij:")) return null;
        try {
            String text = externalForm;
            boolean union = text.startsWith("union:");
            for (String prefix : new String[]{"jar:", "union:", "file:"}) {
                if (text.startsWith(prefix)) {
                    text = text.substring(prefix.length());
                }
            }
            int bang = text.indexOf('!');
            if (bang >= 0) {
                text = text.substring(0, bang);
            }
            text = URLDecoder.decode(text.replace("+", "%2B"), StandardCharsets.UTF_8);
            if (union) {
                text = text.replaceFirst("#\\d+/?$", "");
            }
            if (text.matches("^/+[A-Za-z]:.*")) {
                text = text.replaceFirst("^/+", "");
            }
            return canonical(Path.of(text));
        } catch (IllegalArgumentException failure) {
            throw new IllegalStateException("Cannot resolve class source " + externalForm, failure);
        }
    }

    private static Path canonical(Path path) {
        return SourcePaths.canonical(path);
    }
}

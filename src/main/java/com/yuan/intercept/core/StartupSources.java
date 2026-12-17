package com.yuan.intercept.core;

import java.io.File;
import java.io.IOException;
import java.lang.module.FindException;
import java.lang.module.ModuleFinder;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.regex.Pattern;


public final class StartupSources {
    private static final String[] CLASSPATH_PROPERTIES = {
            "java.class.path", "jdk.module.path", "legacyClassPath"
    };
    private static final Set<String> STANDARD_BOOT_MODULES = Set.of(
            "cpw.mods.bootstraplauncher", "cpw.mods.securejarhandler",
            "org.objectweb.asm", "org.objectweb.asm.tree", "org.objectweb.asm.commons",
            "org.objectweb.asm.util", "org.objectweb.asm.tree.analysis", "JarJarFileSystems");
    private static final Properties STARTUP_PROPERTIES = startupProperties();
    private static final Set<Path> CANDIDATES = capture(STARTUP_PROPERTIES);
    private static final Set<Path> TRUSTED = startupTrust(CANDIDATES, STARTUP_PROPERTIES);

    private StartupSources() { }


    public static Set<Path> candidates() { return CANDIDATES; }


    public static Set<Path> trusted() { return TRUSTED; }


    public static boolean bootModule(Module module) {
        if (module == null || !module.isNamed() || !STANDARD_BOOT_MODULES.contains(module.getName())) return false;
        ModuleLayer boot = ModuleLayer.boot();
        if (module.getLayer() != boot || boot.findModule(module.getName()).orElse(null) != module) return false;
        Path source = bootSource(module);
        return source != null && CANDIDATES.contains(source) && TRUSTED.contains(source);
    }


    public static boolean platform(Path file, String id) {
        return RuntimeOrigins.platform(file, id);
    }


    public static boolean platform(Path file, String id, Set<Path> candidates) {
        return SourcePaths.physical(file) && "minecraft".equals(id)
                && MinecraftClientSources.capture(candidates).contains(canonical(file));
    }


    public static Set<Path> capture(Properties properties) {
        Set<Path> files = new LinkedHashSet<>();
        for (String key : CLASSPATH_PROPERTIES) {
            for (String value : properties.getProperty(key, "").split(Pattern.quote(File.pathSeparator))) {
                Path entry = path(value);
                if (entry == null) continue;
                if (archive(entry)) {
                    files.add(entry);
                } else if (key.equals("jdk.module.path") && Files.isDirectory(entry)) {


                    try {
                        for (var module : ModuleFinder.of(entry).findAll()) {
                            URI location = module.location().orElse(null);
                            if (location == null || !"file".equalsIgnoreCase(location.getScheme())) continue;
                            Path file = canonical(Path.of(location));
                            if (archive(file)) files.add(file);
                        }
                    } catch (FindException | IllegalArgumentException | SecurityException unavailable) {

                    }
                }
            }
        }
        return Set.copyOf(files);
    }

    private static Set<Path> startupTrust(Set<Path> candidates, Properties properties) {
        Set<Path> selected = new LinkedHashSet<>();
        Path configured = path(properties.getProperty("libraryDirectory"));
        if (configured != null && Files.isDirectory(configured)) {
            for (Path file : candidates) {
                if (!file.equals(configured) && file.startsWith(configured)) selected.add(file);
            }
        }



        ModuleLayer boot = ModuleLayer.boot();
        for (String name : STANDARD_BOOT_MODULES) {
            Module module = boot.findModule(name).orElse(null);
            Path file = bootSource(module);
            if (file != null && candidates.contains(file)) selected.add(file);
        }
        return trust(selected);
    }

    private static Path bootSource(Module module) {
        ModuleLayer boot = ModuleLayer.boot();
        if (module == null || module.getLayer() != boot) return null;
        var resolved = boot.configuration().findModule(module.getName()).orElse(null);
        if (resolved == null || !module.getDescriptor().equals(resolved.reference().descriptor())) return null;
        URI location = resolved.reference().location().orElse(null);
        if (location == null || !"file".equalsIgnoreCase(location.getScheme())) return null;
        try {
            return canonical(Path.of(location));
        } catch (IllegalArgumentException | SecurityException unavailable) {
            return null;
        }
    }


    public static Set<Path> trust(Set<Path> candidates) {
        Set<Path> trusted = new LinkedHashSet<>();
        for (Path candidate : candidates) {
            if (!SourcePaths.physical(candidate)) continue;
            Path file = canonical(candidate);
            if (dependencyArchive(file)) trusted.add(file);
        }
        return Set.copyOf(trusted);
    }

    private static boolean archive(Path file) {
        if (!SourcePaths.physical(file) || !Files.isRegularFile(file)) return false;
        try (JarFile ignored = new JarFile(file.toFile(), false)) {
            return true;
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    private static boolean dependencyArchive(Path file) {
        if (!SourcePaths.physical(file) || !Files.isRegularFile(file)) return false;
        try (JarFile jar = new JarFile(file.toFile(), false)) {
            if (jar.getJarEntry("META-INF/mods.toml") != null
                    || jar.getJarEntry("META-INF/neoforge.mods.toml") != null
                    || jar.getJarEntry("fabric.mod.json") != null
                    || jar.getJarEntry("quilt.mod.json") != null
                    || jar.getJarEntry("mcmod.info") != null) return false;
            var manifest = jar.getManifest();
            if (manifest == null) return true;
            String type = manifest.getMainAttributes().getValue("FMLModType");
            if (type == null) return true;
            return switch (type.trim().toUpperCase(Locale.ROOT)) {
                case "LIBRARY", "GAMELIBRARY", "LANGPROVIDER", "FMLLANGPROVIDER" -> true;
                default -> false;
            };
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    private static Properties startupProperties() {
        Properties snapshot = new Properties();
        Properties current = System.getProperties();
        for (String key : CLASSPATH_PROPERTIES) snapshot.setProperty(key, current.getProperty(key, ""));
        snapshot.setProperty("libraryDirectory", current.getProperty("libraryDirectory", ""));
        return snapshot;
    }

    private static Path path(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return canonical(Path.of(value));
        } catch (InvalidPathException | SecurityException invalid) {
            return null;
        }
    }

    private static Path canonical(Path path) {
        return SourcePaths.canonical(path);
    }
}

package com.yuan.intercept.core;

import com.yuan.intercept.agent.NativeLock;

import java.io.InputStream;
import java.io.IOException;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.HashMap;
import java.util.Map;
import java.util.jar.JarFile;


public final class Restore {

    private Restore() {
    }

    public static void restoreMinecraft(Instrumentation inst) {
        Map<String, JarFile> cache = new HashMap<>();
        int ok = 0;
        int skip = 0;
        try {
            for (Class<?> type : inst.getAllLoadedClasses()) {
                if (type == null || !type.getName().startsWith("net.minecraft.") || !Policy.isSystem(type)) {
                    continue;
                }
                if (!inst.isModifiableClass(type)) {
                    skip++;
                    continue;
                }
                try {
                    byte[] pristine = pristine(type, cache);
                    NativeLock.enterOwn();
                    try {
                        inst.redefineClasses(new ClassDefinition(type, pristine));
                    } finally {
                        NativeLock.exitOwn();
                    }
                    ok++;
                } catch (Throwable failure) {
                    throw new IllegalStateException("Cannot restore " + type.getName(), failure);
                }
            }
        } finally {
            for (JarFile jar : cache.values()) {
                try {
                    jar.close();
                } catch (IOException failure) {
                    System.err.println("[intercept] Failed to close original jar: " + failure);
                }
            }
        }
        System.out.println("[intercept] restore ok=" + ok + " skip=" + skip);
    }

    private static byte[] pristine(Class<?> type, Map<String, JarFile> cache) throws IOException {
        ProtectionDomain domain = type.getProtectionDomain();
        CodeSource source = domain == null ? null : domain.getCodeSource();
        if (source == null || source.getLocation() == null) {
            throw new IOException("Missing CodeSource for " + type.getName());
        }
        Path location = Policy.origin(source.getLocation());
        if (location == null) {
            throw new IOException("Unsupported CodeSource: " + source.getLocation());
        }
        String path = location.toString();
        String entry = type.getName().replace('.', '/') + ".class";
        if (path.endsWith(".jar") || path.endsWith(".zip")) {
            JarFile jar = cache.get(path);
            if (jar == null) {
                jar = new JarFile(path);
                cache.put(path, jar);
            }
            var jarEntry = jar.getJarEntry(entry);
            if (jarEntry == null) {
                throw new IOException("Missing original class " + entry + " in " + path);
            }
            try (InputStream in = jar.getInputStream(jarEntry)) {
                return in.readAllBytes();
            }
        }
        return Files.readAllBytes(location.resolve(entry));
    }
}

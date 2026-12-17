package com.yuan.intercept.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.regex.Pattern;


public final class MinecraftClientSources {



    private static final long CLIENT_SIZE = 23028853L;
    private static final byte[] CLIENT_SHA256 = HexFormat.of().parseHex(
            "56b71336d2b4fdffd197f56595b0da93e32a946f78f382a299b8f4b92758bb0f");
    private static final Pattern VERSION_ID = Pattern.compile(
            "\\A\\s*\\{\\s*\"id\"\\s*:\\s*\"1\\.20\\.1\"\\s*,");
    private static final Set<Path> SOURCES = capture(StartupSources.candidates());

    private MinecraftClientSources() { }

    public static Set<Path> sources() { return SOURCES; }


    public static Set<Path> capture(Set<Path> candidates) {
        Set<Path> sources = new LinkedHashSet<>();
        for (Path candidate : candidates) {
            if (!SourcePaths.physical(candidate)) continue;
            Path file = SourcePaths.canonical(candidate);
            if (officialClient(file)) sources.add(file);
        }
        return Set.copyOf(sources);
    }

    private static boolean officialClient(Path file) {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) != CLIENT_SIZE) return false;
            MessageDigest digest = sha256();
            try (InputStream input = Files.newInputStream(file)) {
                byte[] buffer = new byte[65536];
                for (int count; (count = input.read(buffer)) != -1;) digest.update(buffer, 0, count);
            }
            if (!MessageDigest.isEqual(CLIENT_SHA256, digest.digest())) return false;
            try (JarFile jar = new JarFile(file.toFile(), false)) {
                var main = jar.getJarEntry("net/minecraft/client/main/Main.class");
                var version = jar.getJarEntry("version.json");
                if (main == null || main.isDirectory() || version == null || version.isDirectory()) return false;


                try (InputStream input = jar.getInputStream(version)) {
                    byte[] json = input.readNBytes(16385);
                    return json.length <= 16384
                            && VERSION_ID.matcher(new String(json, StandardCharsets.UTF_8)).find();
                }
            }
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError("The Java runtime must support SHA-256", impossible);
        }
    }
}

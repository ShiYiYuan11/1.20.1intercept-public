package com.yuan.intercept.core;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.ProviderNotFoundException;
import java.nio.file.spi.FileSystemProvider;
import java.util.Objects;


public final class SourcePaths {
    private SourcePaths() { }

    public static boolean physical(Path path) {
        return path != null && path.getClass().getClassLoader() == null
                && path.getClass().getModule() == Path.class.getModule()
                && path.getFileSystem() == FileSystems.getDefault();
    }

    public static Path canonical(Path path) {
        Objects.requireNonNull(path, "Missing source path");
        try {
            Path real = path.toRealPath();
            if (sameFilesystem(path, real)) return real;
        } catch (IOException | UnsupportedOperationException unavailable) {

        }
        Path absolute = path;
        try {
            Path candidate = path.toAbsolutePath();
            if (sameFilesystem(path, candidate)) absolute = candidate;
        } catch (UnsupportedOperationException unavailable) { }
        try {
            Path normalized = absolute.normalize();
            if (sameFilesystem(path, normalized)) return normalized;
        } catch (UnsupportedOperationException unavailable) { }
        return absolute;
    }

    private static boolean sameFilesystem(Path source, Path candidate) {
        return candidate != null && physical(source) == physical(candidate)
                && source.getFileSystem() == candidate.getFileSystem();
    }


    public static Path container(String external) {
        if (external == null) return null;
        final URI uri;
        try { uri = URI.create(external); }
        catch (IllegalArgumentException invalid) { return null; }
        String scheme = uri.getScheme();
        boolean union = "union".equals(scheme);
        boolean nested = "jij".equals(scheme);
        if (!union && !nested) return null;


        if (nested && uri.getRawSchemeSpecificPart().indexOf('~') >= 0) return null;
        String providerName = union ? "cpw.mods.niofs.union.UnionFileSystemProvider"
                : "net.minecraftforge.jarjar.nio.layzip.LayeredZipFileSystemProvider";
        String filesystemName = union ? "cpw.mods.niofs.union.UnionFileSystem"
                : "net.minecraftforge.jarjar.nio.pathfs.PathFileSystem";
        try {
            Class<?> providerType = Class.forName(providerName, false, SourcePaths.class.getClassLoader());
            Class<?> filesystemType = Class.forName(filesystemName, false, SourcePaths.class.getClassLoader());
            for (FileSystemProvider provider : FileSystemProvider.installedProviders()) {
                if (provider.getClass() != providerType) continue;
                Path resolved = provider.getPath(uri);
                FileSystem filesystem = resolved.getFileSystem();
                if (filesystem.getClass() != filesystemType) return null;
                if (union) {
                    Object primary = filesystemType.getMethod("getPrimaryPath").invoke(filesystem);
                    return primary instanceof Path path ? canonical(path) : null;
                }
                Path root = resolved.getRoot();
                return root == null ? null : canonical(root);
            }
            return null;
        } catch (ClassNotFoundException | FileSystemNotFoundException | ProviderNotFoundException
                 | IllegalArgumentException unavailable) {
            return null;
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Error error) throw error;
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Cannot resolve an existing archive source", cause);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot inspect the framework archive source", failure);
        }
    }
}

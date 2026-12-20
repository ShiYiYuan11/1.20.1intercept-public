package com.yuan.intercept.weave;

import com.yuan.intercept.core.Policy;
import com.yuan.intercept.core.Compatibility;
import com.yuan.intercept.core.ForgeOwnership;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.concurrent.atomic.AtomicReference;


public final class Transformer implements ClassFileTransformer {
    private static final AtomicReference<Throwable> FIRST_FAILURE = new AtomicReference<>();
    private static final java.util.Set<java.nio.file.Path> EXTERNAL_SOURCES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static void checkHealthy() {
        Throwable failure = FIRST_FAILURE.get();
        if (failure != null) {
            throw new IllegalStateException("intercept: class transformation failed", failure);
        }
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> redefined,
                            ProtectionDomain domain, byte[] bytes) {
        return transform(null, loader, className, redefined, domain, bytes);
    }

    @Override
    public byte[] transform(Module module, ClassLoader loader, String className, Class<?> redefined,
                            ProtectionDomain domain, byte[] bytes) {
        if (className == null || bytes == null) {
            return null;
        }
        try {
            if (Policy.isSystem(module, loader, className, domain) || Policy.isOwnDefinition(className, bytes)) {
                byte[] patched = Patches.apply(className, bytes, loader);
                if (!className.startsWith("com/yuan/intercept/")
                        && ForgeOwnership.role(module, null) == ForgeOwnership.Role.PLATFORM) {
                    try {
                    byte[] recovered = CallbackCalls.apply(className, patched != null ? patched : bytes);
                    if (recovered != null) patched = recovered;
                    byte[] calls = CallSites.apply(className, patched != null ? patched : bytes, loader);
                    if (calls != null) patched = calls;
                    } catch (Throwable compatibilityFailure) {
                        Compatibility.weavingFallback(compatibilityFailure, className);
                    }
                }
                java.util.Set<String> callbacks = CompatibilityHooks.methods(className);
                if (callbacks.isEmpty()) return patched;
                try {
                    byte[] compatible = AllTryCatch.applySelected(className, patched != null ? patched : bytes, loader, callbacks);
                    return compatible != null ? compatible : patched;
                } catch (Throwable compatibilityFailure) {
                    Compatibility.weavingFallback(compatibilityFailure, className);
                    return patched;
                }
            }
            java.nio.file.Path sourcePath = Policy.sourcePath(domain);
            if (sourcePath != null && EXTERNAL_SOURCES.add(sourcePath)) {
                System.out.println("[intercept] external source=" + sourcePath + " firstClass=" + className);
            }
            if (className.startsWith("net/minecraft/")) {
                System.out.println("[intercept] 伪造包名: " + className);
            }
            byte[] locked = Foreign.apply(className, bytes, loader);
            byte[] source = locked != null ? locked : bytes;
            byte[] supered = AllSuper.apply(className, source, loader, domain);
            byte[] out = supered != null ? supered : source;
            try {
                if (ForgeOwnership.role(module, null) == ForgeOwnership.Role.THIRD_PARTY) {
                    byte[] recovered = CallbackCalls.apply(className, out);
                    if (recovered != null) out = recovered;
                    byte[] calls = CallSites.apply(className, out, loader);
                    if (calls != null) out = calls;
                }
                byte[] compatible = AllTryCatch.apply(className, out, loader);
                return compatible != null ? compatible : out == bytes ? null : out;
            } catch (Throwable compatibilityFailure) {

                Compatibility.weavingFallback(compatibilityFailure, className);
                return out;
            }
        } catch (Throwable failure) {
            FIRST_FAILURE.compareAndSet(null, failure);
            System.err.println("[intercept] FATAL transform " + className + ": " + failure);
            failure.printStackTrace(System.err);


            return new byte[]{0, 0, 0, 0};
        }
    }
}

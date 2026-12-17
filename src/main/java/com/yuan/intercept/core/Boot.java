package com.yuan.intercept.core;

import com.yuan.intercept.agent.AgentHolder;
import com.yuan.intercept.agent.NativeLock;
import com.yuan.intercept.weave.Transformer;

import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import sun.reflect.ReflectionFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.ProtectionDomain;


public final class Boot {

    private static volatile boolean armed;
    private static Throwable bootFailure;

    private Boot() {
    }

    public static synchronized void arm(Instrumentation inst) {
        if (armed) {
            return;
        }
        if (bootFailure != null) {
            throw new IllegalStateException("intercept: previous startup failed", bootFailure);
        }
        try {
            if (inst == null) {
                throw new IllegalArgumentException("Missing Instrumentation");
            }
            Policy.initialize();
            ForgeOwnership.initialize();
            RuntimeOrigins.initialize();
            Compatibility.initialize();
            loadNative();
            int installed = NativeLock.install();
            if (installed <= 0) {
                throw new IllegalStateException("Native gate installation failed: " + installed);
            }
            System.out.println("[intercept] jvmti installed=" + installed
                    + " slots=" + NativeLock.slotCount());
            defineBootstrap("com.yuan.intercept.boot.BootGuard");
            defineBootstrap("com.yuan.intercept.boot.BootBridge$Callbacks");
            defineBootstrap("com.yuan.intercept.boot.BootBridge");


            Class<?> bridge = Class.forName("com.yuan.intercept.boot.BootBridge", true, null);
            Class<?> callbacks = Class.forName("com.yuan.intercept.boot.BootBridge$Callbacks", true, null);
            Object adapter = Class.forName("com.yuan.intercept.core.BridgeCallbacks", true,
                    Boot.class.getClassLoader()).getDeclaredConstructor().newInstance();
            bridge.getMethod("install", callbacks).invoke(null, adapter);
            Filters.initialize(trustedLookup());
            inst.addTransformer(new Transformer(), true);
            System.out.println("[intercept] transformer installed, loaded="
                + inst.getAllLoadedClasses().length);
            retransformEarly(inst);
            Restore.restoreMinecraft(inst);
            Transformer.checkHealthy();
            int sealed = NativeLock.seal();
            if (sealed <= 0) {
                throw new IllegalStateException("Native gate sealing failed: " + sealed);
            }
            System.out.println("[intercept] sealed=" + sealed);
            armed = true;
            System.out.println("[intercept] armed");
        } catch (Throwable failure) {
            bootFailure = failure;
            throw new IllegalStateException("intercept: startup failed", failure);
        }
    }

    public static Instrumentation instrumentation() {
        return AgentHolder.get();
    }

    public static boolean isArmed() { return armed; }







    private static void defineBootstrap(String binaryName) throws Throwable {
        byte[] bytes;
        String resource = "/intercept/bootstrap/" + binaryName.substring(binaryName.lastIndexOf('.') + 1) + ".bin";
        try (InputStream in = Boot.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing " + binaryName);
            }
            bytes = in.readAllBytes();
        }
        MethodHandles.Lookup trusted = trustedLookup();
        var define = trusted.findStatic(ClassLoader.class, "defineClass1",
                MethodType.methodType(Class.class, ClassLoader.class, String.class,
                        byte[].class, int.class, int.class, ProtectionDomain.class, String.class));
        define.invokeWithArguments(null, binaryName.replace('.', '/'), bytes, 0, bytes.length, null, null);
        System.out.println("[intercept] bootstrap defined " + binaryName);
    }

    private static MethodHandles.Lookup trustedLookup() throws ReflectiveOperationException {
        @SuppressWarnings("unchecked")
        Constructor<MethodHandles.Lookup> ctor =
                (Constructor<MethodHandles.Lookup>) (Constructor<?>) ReflectionFactory.getReflectionFactory()
                        .newConstructorForSerialization(MethodHandles.Lookup.class,
                                MethodHandles.Lookup.class.getDeclaredConstructor(Class.class, Class.class, int.class));
        return ctor.newInstance(Object.class, null, -1);
    }


    private static void retransformEarly(Instrumentation inst) {
        String[] early = {
                "cpw.mods.bootstraplauncher.BootstrapLauncher",
                "java.lang.Shutdown",
                "java.lang.Runtime",
                "java.lang.ProcessBuilder",
                "sun.instrument.InstrumentationImpl",
                "sun.tools.attach.HotSpotVirtualMachine",
                "java.lang.reflect.Field",
                "java.lang.reflect.Method",
                "java.lang.reflect.Constructor",
                "java.lang.invoke.MethodHandles",
                "java.lang.invoke.MethodHandles$Lookup",
                "sun.misc.Unsafe",
                "jdk.internal.misc.Unsafe",
        };
        for (String name : early) {
            for (Class<?> type : inst.getAllLoadedClasses()) {
                if (type == null || !name.equals(type.getName()) || !inst.isModifiableClass(type)) {
                    continue;
                }
                try {
                    NativeLock.enterOwn();
                    try {
                        inst.retransformClasses(type);
                    } finally {
                        NativeLock.exitOwn();
                    }
                    System.out.println("[intercept] retransformed " + name);
                } catch (Throwable failure) {
                    throw new IllegalStateException("Cannot patch loaded class " + name, failure);
                }
                break;
            }
        }
    }

    private static void loadNative() throws Exception {
        try (InputStream in = Boot.class.getResourceAsStream("/intercept/intercept_lock.dll")) {
            if (in == null) {
                throw new IllegalStateException("missing /intercept/intercept_lock.dll");
            }
            Path dir = Files.createTempDirectory("intercept-native");
            dir.toFile().deleteOnExit();
            Path dll = dir.resolve("intercept_lock.dll");
            Files.copy(in, dll, StandardCopyOption.REPLACE_EXISTING);
            System.load(dll.toAbsolutePath().toString());
        }
    }
}

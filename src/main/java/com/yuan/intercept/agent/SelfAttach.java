package com.yuan.intercept.agent;

import java.io.FileOutputStream;
import java.io.OutputStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;







public final class SelfAttach {

    private static volatile boolean done;

    private SelfAttach() {
    }

    public static synchronized void attach() throws Exception {
        if (done) {
            return;
        }
        Path jar = agentJar();
        Object function = function("com.sun.jna.Function");
        Object javaVm = currentJavaVm(function);
        int rc = attachAgent(function, javaVm, jar.toAbsolutePath().toString());
        if (rc != 0 || AgentHolder.get() == null) {
            throw new IllegalStateException("Agent_OnAttach failed: rc=" + rc);
        }
        done = true;
        System.out.println("[intercept] self attach rc=" + rc + " jar=" + jar);
    }

    private static Path agentJar() throws Exception {
        Manifest manifest = new Manifest();
        Attributes attributes = manifest.getMainAttributes();
        attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        attributes.put(new Attributes.Name("Agent-Class"), "com.yuan.intercept.agent.AgentEntry");
        attributes.put(new Attributes.Name("Can-Redefine-Classes"), "true");
        attributes.put(new Attributes.Name("Can-Retransform-Classes"), "true");
        Path jar = Files.createTempFile("intercept-selfattach", ".jar");
        jar.toFile().deleteOnExit();
        try (OutputStream out = new FileOutputStream(jar.toFile());
             JarOutputStream ignored = new JarOutputStream(out, manifest)) {

        }
        return jar;
    }

    private static Object function(String className) throws Exception {
        Class<?> type = null;
        for (ClassLoader loader : new ClassLoader[]{
                SelfAttach.class.getClassLoader(),
                ClassLoader.getSystemClassLoader(),
                Thread.currentThread().getContextClassLoader()}) {
            if (loader == null) {
                continue;
            }
            try {
                type = Class.forName(className, true, loader);
                break;
            } catch (ClassNotFoundException ignored) {

            }
        }
        if (type == null) {
            throw new IllegalStateException("JNA 不可用");
        }
        return type.getMethod("getFunction", String.class, String.class);
    }

    private static Object currentJavaVm(Object getFunction) throws Exception {
        Class<?> pointer = Class.forName("com.sun.jna.Pointer");
        Class<?> intByRef = Class.forName("com.sun.jna.ptr.IntByReference");
        Object jvm = ((Method) getFunction).invoke(null, "jvm", "JNI_GetCreatedJavaVMs");
        Object buffer = Array.newInstance(pointer, 1);
        Object count = intByRef.getConstructor(Integer.TYPE).newInstance(1);
        int rc = invokeInt(jvm, new Object[]{buffer, 1,
                intByRef.getMethod("getPointer").invoke(count)});
        if (rc != 0 || Array.get(buffer, 0) == null) {
            throw new IllegalStateException("JNI_GetCreatedJavaVMs rc=" + rc);
        }
        return Array.get(buffer, 0);
    }

    private static int attachAgent(Object getFunction, Object javaVm, String jarPath) throws Exception {
        Object attach = ((Method) getFunction).invoke(null, "instrument", "Agent_OnAttach");
        return invokeInt(attach, new Object[]{javaVm, jarPath, null});
    }

    private static int invokeInt(Object function, Object[] args) throws Exception {
        Method method = function.getClass().getMethod("invokeInt", Object[].class);
        return (Integer) method.invoke(function, new Object[]{args});
    }
}

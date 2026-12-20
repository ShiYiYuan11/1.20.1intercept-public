package com.yuan.intercept.boot;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Member;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.function.Consumer;
import java.util.stream.Stream;


public final class BootBridge {
    public interface Callbacks {
        boolean ready();
        void forgeFiles(Object loadingList);
        void forgeLayer(Object loadingList, ModuleLayer layer);
        void bootstrapLayer(ModuleLayer layer);
        void platformPaths(Object paths);
        void platformResources(Object resources, Object manager);
        boolean compatibilityFailure(Throwable failure, String context);
        java.lang.invoke.CallSite compatibilityCallSite(MethodHandles.Lookup caller, java.lang.invoke.MethodType type,
                int opcode, String owner, String name, String descriptor, String context) throws ReflectiveOperationException;
        void compatibilityMapForEach(Object entries, Object action, String context);
        void compatibilityIterableForEach(Object entries, Object action, String context);
        void compatibilityIteratorForEach(Object entries, Object action, String context);
        void compatibilityStreamForEach(Object entries, Object action, String context);
        void compatibilityStreamForEachOrdered(Object entries, Object action, String context);
        void ignoreFailure(Throwable failure, String context);
        void registryInitCache(Object state);
        boolean skipEmptyModFile(Object file);
        boolean isDisabledModFile(Object file);
        java.util.List<?> resourceModFiles(java.util.List<?> files);
        java.util.function.Supplier<?> creativeTabSupplier(Object registrar, String name, Object supplier);
        boolean creativeOutputAllowed(Object output);
        java.util.function.Supplier<?> creativeIcon(Object item);
        java.util.Collection<?> creativeEntries(Object registrar);
        java.util.Iterator<?> creativeIterator(Object entries);
        boolean forgeVersionAllowed(String id, String installed, String range);
        java.util.function.Supplier<String> compatibilityProtocol(Object supplier);
        boolean renderAllowed(Object entity, Object renderer);
        void compatibilityEvent(Object dispatcher, Object listener, Object event) throws Throwable;
        boolean instrumentationAllowed();
        boolean fieldAccessAllowed(Field field);
        boolean methodInvokeAllowed(Method method);
        boolean unreflectAllowed(Member member);
        boolean capabilityAccessAllowed(Class<?> type);
        boolean lookupAllowed(Class<?> type);
        Object checkedReflectiveValue(Object value) throws IllegalAccessException;
        MethodHandles.Lookup privateLookup(Class<?> type, MethodHandles.Lookup lookup) throws IllegalAccessException;
        Constructor<?> declaredConstructor(Class<?> type, Class<?>[] args) throws NoSuchMethodException;
        Constructor<?> constructor(Class<?> type, Class<?>[] args) throws NoSuchMethodException;
        Constructor<?>[] declaredConstructors(Class<?> type);
        Constructor<?>[] constructors(Class<?> type);
        Constructor<?> newSerializationConstructor(Object factory, Class<?> type, Constructor<?> ctor);
        Field declaredField(Class<?> type, String name) throws NoSuchFieldException;
        Field field(Class<?> type, String name) throws NoSuchFieldException;
        Field[] declaredFields(Class<?> type);
        Field[] fields(Class<?> type);
        Method declaredMethod(Class<?> type, String name, Class<?>[] args) throws NoSuchMethodException;
        Method method(Class<?> type, String name, Class<?>[] args) throws NoSuchMethodException;
        boolean eventAllowed(Object target);
        boolean eventAllowed(Object bus, Object target);
        Stream<Object> stream(ServiceLoader<?> loader, Consumer<ServiceConfigurationError> onError);
    }

    private static volatile Callbacks callbacks;
    private BootBridge() { }

    public static synchronized void install(Callbacks value) {
        if (callbacks != null) throw new IllegalStateException("Bridge already installed");
        callbacks = java.util.Objects.requireNonNull(value);
    }

    public static boolean ready() { return callbacks != null && callbacks.ready(); }
    public static void forgeFiles(Object loadingList) { callbacks.forgeFiles(loadingList); }
    public static void forgeLayer(Object loadingList, ModuleLayer layer) { callbacks.forgeLayer(loadingList, layer); }
    public static void bootstrapLayer(ModuleLayer layer) { callbacks.bootstrapLayer(layer); }
    public static void platformPaths(Object paths) { callbacks.platformPaths(paths); }
    public static void platformResources(Object resources, Object manager) { callbacks.platformResources(resources, manager); }
    public static boolean compatibilityFailure(Throwable failure, String context) { return callbacks.compatibilityFailure(failure, context); }
    public static java.lang.invoke.CallSite compatibilityCallSite(MethodHandles.Lookup caller, String name,
            java.lang.invoke.MethodType type, int opcode, String owner, String targetName, String descriptor,
            String context) throws ReflectiveOperationException {
        return callbacks.compatibilityCallSite(caller, type, opcode, owner, targetName, descriptor, context);
    }
    public static void compatibilityMapForEach(Object entries, Object action, String context) { callbacks.compatibilityMapForEach(entries, action, context); }
    public static void compatibilityIterableForEach(Object entries, Object action, String context) { callbacks.compatibilityIterableForEach(entries, action, context); }
    public static void compatibilityIteratorForEach(Object entries, Object action, String context) { callbacks.compatibilityIteratorForEach(entries, action, context); }
    public static void compatibilityStreamForEach(Object entries, Object action, String context) { callbacks.compatibilityStreamForEach(entries, action, context); }
    public static void compatibilityStreamForEachOrdered(Object entries, Object action, String context) { callbacks.compatibilityStreamForEachOrdered(entries, action, context); }
    public static void ignoreFailure(Throwable failure, String context) { callbacks.ignoreFailure(failure, context); }
    public static void registryInitCache(Object state) { callbacks.registryInitCache(state); }
    public static boolean skipEmptyModFile(Object file) { return callbacks.skipEmptyModFile(file); }
    public static boolean isDisabledModFile(Object file) { return callbacks.isDisabledModFile(file); }
    public static java.util.List<?> resourceModFiles(java.util.List<?> files) { return callbacks.resourceModFiles(files); }
    public static java.util.function.Supplier<?> creativeTabSupplier(Object registrar, String name, Object supplier) {
        return callbacks.creativeTabSupplier(registrar, name, supplier);
    }
    public static boolean creativeOutputAllowed(Object output) { return callbacks.creativeOutputAllowed(output); }
    public static java.util.function.Supplier<?> creativeIcon(Object item) { return callbacks.creativeIcon(item); }
    public static java.util.Collection<?> creativeEntries(Object registrar) { return callbacks.creativeEntries(registrar); }
    public static java.util.Iterator<?> creativeIterator(Object entries) { return callbacks.creativeIterator(entries); }
    public static boolean forgeVersionAllowed(String id, String installed, String range) { return callbacks.forgeVersionAllowed(id, installed, range); }
    public static java.util.function.Supplier<String> compatibilityProtocol(Object supplier) { return callbacks.compatibilityProtocol(supplier); }
    public static boolean renderAllowed(Object entity, Object renderer) { return callbacks.renderAllowed(entity, renderer); }
    public static void compatibilityEvent(Object dispatcher, Object listener, Object event) throws Throwable { callbacks.compatibilityEvent(dispatcher, listener, event); }
    public static boolean instrumentationAllowed() { return callbacks.instrumentationAllowed(); }
    public static boolean fieldAccessAllowed(Field field) { return callbacks.fieldAccessAllowed(field); }
    public static boolean methodInvokeAllowed(Method method) { return callbacks.methodInvokeAllowed(method); }
    public static boolean unreflectAllowed(Member member) { return callbacks.unreflectAllowed(member); }
    public static boolean capabilityAccessAllowed(Class<?> type) { return callbacks.capabilityAccessAllowed(type); }
    public static boolean lookupAllowed(Class<?> type) { return callbacks.lookupAllowed(type); }
    public static Object checkedReflectiveValue(Object value) throws IllegalAccessException { return callbacks.checkedReflectiveValue(value); }

    public static MethodHandles.Lookup privateLookup(Class<?> type, MethodHandles.Lookup lookup) throws IllegalAccessException {
        return callbacks.privateLookup(type, lookup);
    }
    public static Constructor<?> declaredConstructor(Class<?> type, Class<?>[] args) throws NoSuchMethodException {
        return callbacks.declaredConstructor(type, args);
    }
    public static Constructor<?> constructor(Class<?> type, Class<?>[] args) throws NoSuchMethodException {
        return callbacks.constructor(type, args);
    }
    public static Constructor<?>[] declaredConstructors(Class<?> type) { return callbacks.declaredConstructors(type); }
    public static Constructor<?>[] constructors(Class<?> type) { return callbacks.constructors(type); }
    public static Constructor<?> newSerializationConstructor(Object factory, Class<?> type, Constructor<?> ctor) {
        return callbacks.newSerializationConstructor(factory, type, ctor);
    }
    public static Field declaredField(Class<?> type, String name) throws NoSuchFieldException { return callbacks.declaredField(type, name); }
    public static Field field(Class<?> type, String name) throws NoSuchFieldException { return callbacks.field(type, name); }
    public static Field[] declaredFields(Class<?> type) { return callbacks.declaredFields(type); }
    public static Field[] fields(Class<?> type) { return callbacks.fields(type); }
    public static Method declaredMethod(Class<?> type, String name, Class<?>[] args) throws NoSuchMethodException {
        return callbacks.declaredMethod(type, name, args);
    }
    public static Method method(Class<?> type, String name, Class<?>[] args) throws NoSuchMethodException {
        return callbacks.method(type, name, args);
    }
    public static boolean eventAllowed(Object target) { return callbacks.eventAllowed(target); }
    public static boolean eventAllowed(Object bus, Object target) { return callbacks.eventAllowed(bus, target); }
    public static Stream<Object> stream(ServiceLoader<?> loader, Consumer<ServiceConfigurationError> onError) {
        return callbacks.stream(loader, onError);
    }
}

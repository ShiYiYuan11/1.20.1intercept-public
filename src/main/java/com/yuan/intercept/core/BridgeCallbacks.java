package com.yuan.intercept.core;

import com.yuan.intercept.boot.BootBridge;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Member;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.function.Consumer;
import java.util.stream.Stream;

final class BridgeCallbacks implements BootBridge.Callbacks {
    public boolean ready() { return Boot.isArmed(); }
    public void forgeFiles(Object loadingList) { ForgeOwnership.captureFiles(loadingList); }
    public void forgeLayer(Object loadingList, ModuleLayer layer) { ForgeOwnership.bindLayer(loadingList, layer); }
    public void bootstrapLayer(ModuleLayer layer) { RuntimeOrigins.captureBootstrap(layer); }
    public void platformPaths(Object paths) { RuntimeOrigins.capturePaths(paths); }
    public void platformResources(Object resources, Object manager) { RuntimeOrigins.captureResources(resources, manager); }
    public boolean compatibilityFailure(Throwable failure, String context) { return Compatibility.failure(failure, context); }
    public java.lang.invoke.CallSite compatibilityCallSite(MethodHandles.Lookup caller, java.lang.invoke.MethodType type,
            int opcode, String owner, String name, String descriptor, String context) throws ReflectiveOperationException {
        return Compatibility.symbolicCallSite(caller, type, opcode, owner, name, descriptor, context);
    }
    public void compatibilityMapForEach(Object entries, Object action, String context) { Compatibility.mapForEach(entries, action, context); }
    public void compatibilityIterableForEach(Object entries, Object action, String context) { Compatibility.iterableForEach(entries, action, context); }
    public void compatibilityIteratorForEach(Object entries, Object action, String context) { Compatibility.iteratorForEach(entries, action, context); }
    public void compatibilityStreamForEach(Object entries, Object action, String context) { Compatibility.streamForEach(entries, action, context, false); }
    public void compatibilityStreamForEachOrdered(Object entries, Object action, String context) { Compatibility.streamForEach(entries, action, context, true); }
    public void ignoreFailure(Throwable failure, String context) { Compatibility.ignoreFailure(failure, context); }
    public void registryInitCache(Object state) { Compatibility.registryInitCache(state); }
    public boolean skipEmptyModFile(Object file) { return Compatibility.skipEmptyModFile(file); }
    public boolean isDisabledModFile(Object file) { return Compatibility.isDisabledModFile(file); }
    public java.util.List<?> resourceModFiles(java.util.List<?> files) { return Compatibility.resourceModFiles(files); }
    public java.util.function.Supplier<?> creativeTabSupplier(Object registrar, String name, Object supplier) {
        return CreativeTabs.supplier(registrar, name, supplier);
    }
    public boolean creativeOutputAllowed(Object output) { return CreativeTabs.outputAllowed(output); }
    public java.util.function.Supplier<?> creativeIcon(Object item) { return CreativeTabs.icon(item); }
    public java.util.Collection<?> creativeEntries(Object registrar) { return CreativeTabs.entries(registrar); }
    public java.util.Iterator<?> creativeIterator(Object entries) { return CreativeTabs.iterator(entries); }
    public boolean forgeVersionAllowed(String id, String installed, String range) { return Compatibility.versionAllowed(id, installed, range); }
    public java.util.function.Supplier<String> compatibilityProtocol(Object supplier) { return Compatibility.protocolSupplier(supplier); }
    public boolean renderAllowed(Object entity, Object renderer) { return Guard.renderAllowed(entity, renderer); }
    public void compatibilityEvent(Object dispatcher, Object listener, Object event) throws Throwable { Compatibility.event(dispatcher, listener, event); }
    public boolean instrumentationAllowed() { return Guard.instrumentationAllowed(); }
    public boolean fieldAccessAllowed(Field field) { return Guard.fieldAccessAllowed(field); }
    public boolean methodInvokeAllowed(Method method) { return Guard.methodInvokeAllowed(method); }
    public boolean unreflectAllowed(Member member) { return Guard.unreflectAllowed(member); }
    public boolean capabilityAccessAllowed(Class<?> type) { return Guard.capabilityAccessAllowed(type); }
    public boolean lookupAllowed(Class<?> type) { return Guard.lookupAllowed(type); }
    public Object checkedReflectiveValue(Object value) throws IllegalAccessException { return Guard.checkedReflectiveValue(value); }
    public MethodHandles.Lookup privateLookup(Class<?> type, MethodHandles.Lookup lookup) throws IllegalAccessException {
        return Guard.privateLookup(type, lookup);
    }
    public Constructor<?> declaredConstructor(Class<?> type, Class<?>[] args) throws NoSuchMethodException {
        return Guard.declaredConstructor(type, args);
    }
    public Constructor<?> constructor(Class<?> type, Class<?>[] args) throws NoSuchMethodException { return Guard.constructor(type, args); }
    public Constructor<?>[] declaredConstructors(Class<?> type) { return Guard.declaredConstructors(type); }
    public Constructor<?>[] constructors(Class<?> type) { return Guard.constructors(type); }
    public Constructor<?> newSerializationConstructor(Object factory, Class<?> type, Constructor<?> ctor) {
        return Guard.newSerializationConstructor(factory, type, ctor);
    }
    public Field declaredField(Class<?> type, String name) throws NoSuchFieldException { return Guard.declaredField(type, name); }
    public Field field(Class<?> type, String name) throws NoSuchFieldException { return Guard.field(type, name); }
    public Field[] declaredFields(Class<?> type) { return Guard.declaredFields(type); }
    public Field[] fields(Class<?> type) { return Guard.fields(type); }
    public Method declaredMethod(Class<?> type, String name, Class<?>[] args) throws NoSuchMethodException {
        return Guard.declaredMethod(type, name, args);
    }
    public Method method(Class<?> type, String name, Class<?>[] args) throws NoSuchMethodException { return Guard.method(type, name, args); }
    public boolean eventAllowed(Object target) { return Guard.eventAllowed(target); }
    public boolean eventAllowed(Object bus, Object target) { return Guard.eventAllowed(bus, target); }
    public Stream<Object> stream(ServiceLoader<?> loader, Consumer<ServiceConfigurationError> onError) { return Filters.stream(loader, onError); }
}

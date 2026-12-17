package com.yuan.intercept.core;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.stream.Stream;
import java.util.function.Consumer;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;


public final class Filters {
    private static MethodHandle factoryMethod;

    public static synchronized void initialize(MethodHandles.Lookup trusted) throws ReflectiveOperationException {
        if (factoryMethod != null) throw new IllegalStateException("SPI filter already initialized");
        Class<?> provider = Class.forName("java.util.ServiceLoader$ProviderImpl", false, null);
        factoryMethod = trusted.findGetter(provider, "factoryMethod", Method.class)
                .asType(MethodType.methodType(Method.class, Object.class));
    }

    private static Class<?> owner(ServiceLoader.Provider<?> provider) {
        if (factoryMethod == null) throw new IllegalStateException("SPI filter not initialized");
        try {


            Method method = (Method) factoryMethod.invokeExact((Object) provider);
            return method == null ? provider.type() : method.getDeclaringClass();
        } catch (Throwable failure) {
            throw new IllegalStateException("Cannot inspect SPI provider source", failure);
        }
    }

    private Filters() {
    }

    public static Stream<Object> stream(ServiceLoader<?> loader) {
        return stream(loader, failure -> { throw failure; });
    }

    public static Stream<Object> stream(ServiceLoader<?> loader, Consumer<ServiceConfigurationError> onError) {
        List<Object> kept = new ArrayList<>();
        Iterator<? extends ServiceLoader.Provider<?>> iterator = loader.stream().iterator();
        while (true) {
            try {
                if (!iterator.hasNext()) {
                    break;
                }
                ServiceLoader.Provider<?> provider = iterator.next();
                if (Policy.isSystem(owner(provider))) {
                    Object instance = provider.get();
                    if (Policy.isSystem(instance.getClass())) {
                        kept.add(instance);
                    }
                }
            } catch (ServiceConfigurationError failure) {
                onError.accept(failure);
            }
        }
        return kept.stream();
    }
}

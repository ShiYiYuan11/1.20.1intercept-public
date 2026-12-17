package com.yuan.intercept.core;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.util.ArrayList;
import java.util.List;


public final class Guard {
    private static final StackWalker CALLERS = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final class RenderDecision {
        long generation = -1;
        boolean system;
    }
    private static final ClassValue<RenderDecision> SYSTEM_RENDER_TYPES = new ClassValue<>() {
        @Override protected RenderDecision computeValue(Class<?> type) { return new RenderDecision(); }
    };

    public static boolean renderAllowed(Object entity, Object renderer) {
        return entity != null && renderer != null && systemRenderType(entity.getClass())
                && systemRenderType(renderer.getClass());
    }

    private static boolean systemRenderType(Class<?> type) {
        RenderDecision cached = SYSTEM_RENDER_TYPES.get(type);
        synchronized (cached) {
            long generation;
            do {
                generation = Policy.generation();
                if (cached.generation == generation) return cached.system;
                cached.system = Policy.isSystem(type);
            } while (generation != Policy.generation());
            cached.generation = generation;
            return cached.system;
        }
    }

    public static boolean instrumentationAllowed() {
        Class<?> caller = caller();
        return caller == Boot.class || caller == Restore.class;
    }

    private static Class<?> caller() {
        return CALLERS.walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
                .filter(type -> type != Guard.class && !(type.getName().equals("com.yuan.intercept.core.BridgeCallbacks")
                        && type.getClassLoader() == Guard.class.getClassLoader()
                        && Policy.isOwnSource(Policy.sourcePath(type.getProtectionDomain()))))
                .filter(type -> !(type.getClassLoader() == null && type.getName().equals("com.yuan.intercept.boot.BootBridge")))
                .filter(type -> type != java.lang.reflect.Field.class && type != java.lang.reflect.Method.class && type != java.lang.reflect.Constructor.class)
                .filter(type -> !Policy.isReflectionClass(type))
                .filter(type -> !(type.getClassLoader() == null && (type.getName().startsWith("java.lang.invoke.MethodHandles")
                        || type.getName().equals("sun.misc.Unsafe") || type.getName().equals("jdk.internal.misc.Unsafe")
                        || type.getName().equals("sun.instrument.InstrumentationImpl"))))
                .findFirst().orElse(null));
    }

    private static boolean trustedCaller() {
        Class<?> caller = caller();
        return caller != null && Policy.isSystem(caller);
    }

    private static boolean compatibilityStateCaller() {
        Class<?> source = caller();
        if (source == null) return false;
        Class<?> host = source.getNestHost();


        return host == Compatibility.class || host == CreativeTabs.class || host == RuntimeOrigins.class
                || host == MinecraftClientSources.class || host == Boot.class || host == Guard.class;
    }

    private static boolean agentState(Class<?> type) {
        return type == Boot.class || type == Guard.class || type == Policy.class || type == Filters.class
                || type.getNestHost() == ForgeOwnership.class || type.getNestHost() == StartupSources.class
                || type.getNestHost() == CreativeTabs.class
                || type.getNestHost() == Compatibility.class
                || type.getNestHost() == RuntimeOrigins.class || type.getNestHost() == MinecraftClientSources.class
                || type == BridgeCallbacks.class || type == com.yuan.intercept.agent.NativeLock.class
                || type == com.yuan.intercept.agent.AgentHolder.class
                || (type.getClassLoader() == null && type.getName().startsWith("com.yuan.intercept.boot."));
    }

    private static boolean strictAgentState(Class<?> type) {
        Class<?> host = type.getNestHost();
        return host == Compatibility.class || host == CreativeTabs.class
                || host == RuntimeOrigins.class || host == MinecraftClientSources.class;
    }

    public static boolean fieldAccessAllowed(Field field) {
        if (strictAgentState(field.getDeclaringClass())) return compatibilityStateCaller();
        return (!agentState(field.getDeclaringClass()) && !isUnsafeRelated(field.getDeclaringClass())
                && !isUnsafeRelated(field.getType())) || trustedCaller();
    }

    public static boolean methodInvokeAllowed(java.lang.reflect.Method method) {
        if (strictAgentState(method.getDeclaringClass())
                && !java.lang.reflect.Modifier.isPublic(method.getModifiers())) return compatibilityStateCaller();
        if ((method.getDeclaringClass().getNestHost() == ForgeOwnership.class
                || method.getDeclaringClass().getNestHost() == StartupSources.class
                )
                && !java.lang.reflect.Modifier.isPublic(method.getModifiers())) return trustedCaller();
        return method.getDeclaringClass() != com.yuan.intercept.agent.NativeLock.class || instrumentationAllowed();
    }


    public static boolean unreflectAllowed(Member member) {

        if (member == null || !strictAgentState(member.getDeclaringClass())) return true;
        if (!(member instanceof Field) && java.lang.reflect.Modifier.isPublic(member.getModifiers())) return true;
        return compatibilityStateCaller();
    }

    public static boolean capabilityAccessAllowed(Class<?> type) {
        return (!agentState(type) && !isUnsafeRelated(type)) || trustedCaller();
    }

    public static boolean lookupAllowed(Class<?> type) { return trustedCaller(); }

    public static Object checkedReflectiveValue(Object value) throws IllegalAccessException {
        if (value != null && isUnsafeRelated(value.getClass()) && !trustedCaller()) {
            throw new IllegalAccessException("intercept: refuse reflective capability value");
        }
        return value;
    }

    private Guard() {
    }




    public static MethodHandles.Lookup privateLookup(Class<?> target, MethodHandles.Lookup lookup)
            throws IllegalAccessException {
        throw new IllegalAccessException("intercept: refuse privateLookupIn(" + target.getName() + ")");
    }

    public static java.lang.reflect.Constructor<?> declaredConstructor(Class<?> owner, Class<?>[] args)
            throws NoSuchMethodException {
        if (isUnsafeRelated(owner)) {
            throw new NoSuchMethodException("intercept: refuse constructor of " + owner.getName());
        }
        return owner.getDeclaredConstructor(args);
    }

    public static java.lang.reflect.Constructor<?>[] declaredConstructors(Class<?> owner) {
        if (isUnsafeRelated(owner)) {
            return new java.lang.reflect.Constructor<?>[0];
        }
        return owner.getDeclaredConstructors();
    }

    public static java.lang.reflect.Constructor<?> constructor(Class<?> owner, Class<?>[] args)
            throws NoSuchMethodException {
        if (isUnsafeRelated(owner)) {
            throw new NoSuchMethodException("intercept: refuse constructor of " + owner.getName());
        }
        return owner.getConstructor(args);
    }

    public static java.lang.reflect.Constructor<?>[] constructors(Class<?> owner) {
        return isUnsafeRelated(owner) ? new java.lang.reflect.Constructor<?>[0] : owner.getConstructors();
    }


    public static java.lang.reflect.Constructor<?> newSerializationConstructor(Object factory,
            Class<?> type, java.lang.reflect.Constructor<?> ctor) {
        if (isUnsafeRelated(type)) {
            throw new IllegalStateException("intercept: refuse serialization ctor of " + type.getName());
        }
        try {
            return (java.lang.reflect.Constructor<?>) factory.getClass().getMethod(
                    "newConstructorForSerialization", Class.class,
                    java.lang.reflect.Constructor.class).invoke(factory, type, ctor);
        } catch (Throwable failure) {
            throw new IllegalStateException("intercept: reflection factory unavailable", failure);
        }
    }

    public static Field declaredField(Class<?> owner, String name) throws NoSuchFieldException {
        if (isUnsafeRelated(owner)) {
            throw new NoSuchFieldException("intercept: refuse field " + owner.getName() + "#" + name);
        }
        return checked(owner.getDeclaredField(name));
    }

    public static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        if (isUnsafeRelated(owner)) {
            throw new NoSuchFieldException("intercept: refuse field " + owner.getName() + "#" + name);
        }
        return checked(owner.getField(name));
    }

    public static Field[] declaredFields(Class<?> owner) {
        return strip(owner.getDeclaredFields());
    }

    public static Field[] fields(Class<?> owner) {
        return strip(owner.getFields());
    }

    private static Field[] strip(Field[] all) {
        List<Field> kept = new ArrayList<>(all.length);
        for (Field field : all) {
            if (isUnsafeRelated(field.getDeclaringClass()) || isUnsafeRelated(field.getType())) {
                continue;
            }
            kept.add(field);
        }
        return kept.toArray(new Field[0]);
    }

    public static java.lang.reflect.Method declaredMethod(Class<?> owner, String name, Class<?>[] args)
            throws NoSuchMethodException {
        if (isUnsafeRelated(owner)) {
            throw new NoSuchMethodException("intercept: refuse method " + owner.getName() + "#" + name);
        }
        return owner.getDeclaredMethod(name, args);
    }

    public static java.lang.reflect.Method method(Class<?> owner, String name, Class<?>[] args)
            throws NoSuchMethodException {
        if (isUnsafeRelated(owner)) {
            throw new NoSuchMethodException("intercept: refuse method " + owner.getName() + "#" + name);
        }
        return owner.getMethod(name, args);
    }
    private static boolean isUnsafeRelated(Class<?> type) {
        if (type == null) {
            return false;
        }
        String name = type.getName();
        return name.equals("sun.misc.Unsafe")
                || name.equals("jdk.internal.misc.Unsafe")
                || name.equals("java.lang.invoke.MethodHandles$Lookup");
    }

    private static Field checked(Field field) throws NoSuchFieldException {
        if (isUnsafeRelated(field.getType())) {
            throw new NoSuchFieldException("intercept: refuse capability field " + field);
        }
        return field;
    }



    public static void exitBlocked() {
        System.out.println("[intercept] blocked exit request");
    }

    public static void execBlocked(String command) {
        System.out.println("[intercept] blocked exec: " + command);
    }




    public static boolean eventAllowed(Object target) {
        if (target == null) {
            return false;
        }
        return Policy.isSystem(target instanceof Class<?> type ? type : target.getClass());
    }

    public static boolean eventAllowed(Object bus, Object target) {
        if (eventAllowed(target)) return true;
        if (bus == null || target == null || !Policy.isSystem(bus.getClass())) return false;
        try {
            Field baseType = bus.getClass().getDeclaredField("baseType");
            baseType.setAccessible(true);
            Class<?> type = (Class<?>) baseType.get(bus);
            return type.getName().equals("net.minecraftforge.fml.event.IModBusEvent") && Policy.isSystem(type);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot identify lifecycle event bus", failure);
        }
    }
}

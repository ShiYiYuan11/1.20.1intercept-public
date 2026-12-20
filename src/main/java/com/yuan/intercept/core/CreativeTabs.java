package com.yuan.intercept.core;

import java.lang.reflect.Field;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.Supplier;
import java.util.concurrent.atomic.LongAdder;


public final class CreativeTabs {
    private static final StackWalker CALLERS = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final LongAdder ALLOWED = new LongAdder();
    private static final LongAdder REJECTED = new LongAdder();
    private static final LongAdder ICONS = new LongAdder();
    private static final LongAdder ENTRY_READS = new LongAdder();
    private static final Set<Class<?>> DATA_COLLECTIONS = Set.of(List.of().getClass(), List.of("").getClass(),
            Set.of().getClass(), Set.of("").getClass(), Arrays.asList().getClass());
    private static final ClassValue<RegistrarAccess> REGISTRARS = new ClassValue<>() {
        @Override protected RegistrarAccess computeValue(Class<?> type) { return new RegistrarAccess(type); }
    };
    private static final ClassValue<ItemApi> ITEMS = new ClassValue<>() {
        @Override protected ItemApi computeValue(Class<?> type) { return new ItemApi(type.getClassLoader()); }
    };
    private CreativeTabs() { }


    public static Supplier<?> supplier(Object registrar, String name, Object original) {
        Supplier<?> unchanged = (Supplier<?>) original;
        if (registrar == null) throw rejected("Missing creative-tab registrar");
        RegistrarAccess access = REGISTRARS.get(registrar.getClass());
        Object registry = invoke(access.registryName, registrar);
        if (registry == null || registry.getClass() != access.resourceLocation) throw rejected("Unknown registry identity");
        if (!registry.toString().equals("minecraft:creative_mode_tab")) return unchanged;
        Class<?> caller = caller(registrar.getClass());
        Class<?> suppliedBy = unchanged == null ? null : unchanged.getClass();
        Class<?> owner = thirdParty(caller) ? caller : thirdParty(suppliedBy) ? suppliedBy : null;
        if (owner == null) {
            if (caller != null && Policy.isSystem(caller) && (suppliedBy == null || Policy.isSystem(suppliedBy))) return unchanged;
            throw rejected("Unattributed creative-tab registration");
        }
        String namespace;
        try { namespace = (String) access.modId.get(registrar); }
        catch (IllegalAccessException failure) { throw new IllegalStateException("Cannot read registrar namespace", failure); }
        if (namespace == null || !namespace.matches("[a-z0-9_.-]+") || name == null || !name.matches("[a-z0-9_./-]+")) {
            throw rejected("Invalid creative-tab registration id");
        }
        authenticateNamespace(access.loader, namespace, owner);
        ALLOWED.increment();
        return unchanged;
    }


    public static boolean outputAllowed(Object output) {
        if (output == null || !Policy.isSystem(output.getClass())) return false;
        Class<?> type = output.getClass();
        if (ForgeOwnership.role(type.getModule(), Policy.sourcePath(type.getProtectionDomain()))
                != ForgeOwnership.Role.PLATFORM) return false;
        ClassLoader loader = type.getClassLoader();
        Class<?> api = platformClass("net.minecraft.world.item.CreativeModeTab$Output", loader);
        Class<?> forge = platformClass("net.minecraftforge.common.ForgeHooks", loader);
        return api.isInstance(output) && (type.getModule() == api.getModule() || type.getModule() == forge.getModule());
    }


    public static Supplier<?> icon(Object item) {
        if (item == null) throw rejected("Missing declared creative icon item");
        if (ForgeOwnership.role(item.getClass().getModule(), null) == null)
            throw rejected("Creative icon is outside the actual GAME modules");
        ItemApi api = ITEMS.get(item.getClass());
        if (!api.item.isInstance(item) || !api.registered(item)) throw rejected("Creative icon is not a registered item");
        ICONS.increment();
        return () -> {
            try { return api.stack.newInstance(item); }
            catch (InvocationTargetException failure) { return CreativeTabs.<Object, RuntimeException>raise(failure.getCause()); }
            catch (ReflectiveOperationException failure) { throw new IllegalStateException("Cannot build declared creative icon", failure); }
        };
    }


    public static Collection<?> entries(Object registrar) {
        if (registrar == null || ForgeOwnership.role(registrar.getClass().getModule(), null) != ForgeOwnership.Role.PLATFORM)
            throw rejected("Creative entries require an actual Forge registrar");
        RegistrarAccess access = REGISTRARS.get(registrar.getClass());
        if (registrar.getClass() != gameClass("net.minecraftforge.registries.DeferredRegister", access.loader))
            throw rejected("Creative entries require the exact Forge registrar class");
        Object id = invoke(access.registryName, registrar);
        if (id == null || id.getClass() != access.resourceLocation || !id.toString().equals("minecraft:item"))
            throw rejected("Creative entries are limited to the item registry");
        Object raw;
        try { raw = access.entries.get(registrar); }
        catch (IllegalAccessException failure) { throw new IllegalStateException("Cannot read Forge entry data", failure); }
        if (raw == null || raw.getClass() != LinkedHashMap.class) throw rejected("Untrusted Forge entry backing map");
        Class<?> registryObject = gameClass("net.minecraftforge.registries.RegistryObject", access.loader);
        List<Object> snapshot = new ArrayList<>();
        for (Object entry : ((Map<?,?>) raw).keySet()) {
            if (entry == null || entry.getClass() != registryObject) throw rejected("Untrusted creative entry object");
            snapshot.add(entry);
        }
        ENTRY_READS.increment();
        return List.copyOf(snapshot);
    }


    public static Iterator<?> iterator(Object entries) {
        if (entries == null || !DATA_COLLECTIONS.contains(entries.getClass())) throw rejected("Untrusted creative collection");
        return ((Collection<?>) entries).iterator();
    }

    public static Map<String, Long> snapshot() {
        return Map.of("total.allowed", ALLOWED.sum(), "total.rejected", REJECTED.sum(),
                "total.boundIcons", ICONS.sum(), "total.entrySnapshots", ENTRY_READS.sum());
    }

    private static boolean internal(Class<?> type) {
        return type.getNestHost() == CreativeTabs.class
                || type.getClassLoader() == null && type.getName().equals("com.yuan.intercept.boot.BootBridge")
                || type.getName().equals("com.yuan.intercept.core.BridgeCallbacks")
                    && type.getClassLoader() == CreativeTabs.class.getClassLoader()
                    && Policy.isOwnSource(Policy.sourcePath(type.getProtectionDomain()));
    }

    private static boolean thirdParty(Class<?> type) {
        return type != null && ForgeOwnership.role(type.getModule(), Policy.sourcePath(type.getProtectionDomain()))
                == ForgeOwnership.Role.THIRD_PARTY;
    }

    private static Class<?> caller(Class<?> registrar) {
        return CALLERS.walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
                .filter(type -> !internal(type) && type != registrar)
                .filter(type -> !Policy.isReflectionClass(type))
                .filter(type -> !(type.getClassLoader() == null && type.getName().startsWith("java.lang.reflect.")))
                .findFirst().orElse(null));
    }

    private static void authenticateNamespace(ClassLoader loader, String namespace, Class<?> owner) {
        Class<?> modList = platformClass("net.minecraftforge.fml.ModList", loader);
        Object mods = invoke(method(modList, true, new String[]{"get"}), null);
        if (mods == null) throw rejected("Forge mod ownership is not ready");
        Object info = invoke(method(modList, false, new String[]{"getModFileById"}, String.class), mods, namespace);
        if (info == null || !Policy.isSystem(info.getClass())) throw rejected("Namespace is not a discovered mod");
        Object moduleName = call(info, "moduleName");
        Class<?> fmlLoader = platformClass("net.minecraftforge.fml.loading.FMLLoader", loader);
        Object rawLayer = invoke(method(fmlLoader, true, new String[]{"getGameLayer"}), null);
        if (!(rawLayer instanceof ModuleLayer layer) || !(moduleName instanceof String name)) throw rejected("Missing actual GAME ownership");
        Module module = layer.findModule(name).orElse(null);
        if (module == null || module.getLayer() != layer || module != owner.getModule()) {
            throw rejected("Creative-tab namespace belongs to another mod");
        }
        Object file = call(info, "getFile");
        if (file == null || !Policy.isSystem(file.getClass())) throw rejected("Untrusted mod-file metadata");
        Object rawPath = call(file, "getFilePath");
        Path actualSource = Policy.sourcePath(owner.getProtectionDomain());
        if (!(rawPath instanceof Path path) || actualSource == null || !canonical(path).equals(canonical(actualSource))) {
            throw rejected("Creative-tab source differs from its owning mod file");
        }
        Object rawMods = call(info, "getMods");
        if (!(rawMods instanceof List<?> entries)) throw rejected("Missing declared mod identity");
        for (Object entry : entries) {
            if (entry == null || !Policy.isSystem(entry.getClass())) throw rejected("Untrusted declared mod identity");
            if (!namespace.equals(call(entry, "getModId"))) continue;
            return;
        }
        throw rejected("Namespace was not declared by this mod file");
    }

    private static final class RegistrarAccess {
        final ClassLoader loader;
        final Method registryName;
        final Field modId;
        final Field entries;
        final Class<?> resourceLocation;
        RegistrarAccess(Class<?> type) {
            if (!type.getName().equals("net.minecraftforge.registries.DeferredRegister") || !Policy.isSystem(type)) {
                throw rejected("Not the actual Forge registrar");
            }
            loader = type.getClassLoader();
            resourceLocation = platformClass("net.minecraft.resources.ResourceLocation", loader);
            registryName = method(type, false, new String[]{"getRegistryName"});
            try {
                modId = type.getDeclaredField("modid");
                if (modId.getType() != String.class || !modId.trySetAccessible()) throw new IllegalStateException("Registrar namespace is inaccessible");
                entries = type.getDeclaredField("entries");
                if (entries.getType() != Map.class || !entries.trySetAccessible()) throw new IllegalStateException("Registrar entries are inaccessible");
            } catch (NoSuchFieldException failure) { throw new IllegalStateException("Missing Forge registrar namespace", failure); }
        }
    }

    private static final class ItemApi {
        final Class<?> item;
        final Class<?> idType;
        final Constructor<?> stack;
        final Object registry;
        final Method keys;
        final Method value;
        ItemApi(ClassLoader loader) {
            item = gameClass("net.minecraft.world.item.Item", loader);
            idType = gameClass("net.minecraft.resources.ResourceLocation", loader);
            Class<?> stacks = gameClass("net.minecraft.world.item.ItemStack", loader);
            Class<?> itemLike = gameClass("net.minecraft.world.level.ItemLike", loader);
            Class<?> registries = gameClass("net.minecraftforge.registries.ForgeRegistries", loader);
            Class<?> registryType = gameClass("net.minecraftforge.registries.ForgeRegistry", loader);
            try {
                stack = stacks.getConstructor(itemLike);
                registry = registries.getField("ITEMS").get(null);
            } catch (ReflectiveOperationException failure) { throw new IllegalStateException("Cannot bind creative item data", failure); }
            if (registry == null || registry.getClass() != registryType) throw rejected("Not the actual item registry");
            keys = method(registryType, false, new String[]{"getKeys"});
            value = method(registryType, false, new String[]{"getValue"}, idType);
        }
        boolean registered(Object candidate) {
            for (Object id : (Set<?>) invoke(keys, registry)) {
                if (id != null && id.getClass() == idType && invoke(value, registry, id) == candidate) return true;
            }
            return false;
        }
    }

    private static Class<?> gameClass(String name, ClassLoader loader) {
        Class<?> type = platformClass(name, loader);
        if (ForgeOwnership.role(type.getModule(), null) != ForgeOwnership.Role.PLATFORM) throw rejected("Creative API is not in the actual GAME platform modules");
        return type;
    }

    private static Class<?> platformClass(String name, ClassLoader loader) {
        try {
            Class<?> type = Class.forName(name, false, loader);
            if (!Policy.isSystem(type)) throw rejected("Creative-tab API is not a platform class");
            return type;
        } catch (ClassNotFoundException failure) { throw new IllegalStateException("Missing creative-tab API " + name, failure); }
    }
    private static Object call(Object owner, String name) { return invoke(method(owner.getClass(), false, new String[]{name}), owner); }
    private static Method method(Class<?> owner, boolean isStatic, String[] names, Class<?>... parameters) {
        for (String name : names) {
            try {
                Method method = owner.getMethod(name, parameters);
                if (Modifier.isStatic(method.getModifiers()) == isStatic) return method;
            } catch (NoSuchMethodException missing) { }
        }
        throw new IllegalStateException("Missing mapped creative-tab method on " + owner.getName());
    }
    private static Field field(Class<?> owner, String... names) {
        for (String name : names) try { return owner.getField(name); } catch (NoSuchFieldException missing) { }
        throw new IllegalStateException("Missing mapped creative-tab field on " + owner.getName());
    }
    private static Object invoke(Method method, Object target, Object... arguments) {
        try { return method.invoke(target, arguments); }
        catch (InvocationTargetException failure) { return CreativeTabs.<Object, RuntimeException>raise(failure.getCause()); }
        catch (ReflectiveOperationException failure) { throw new IllegalStateException("Cannot invoke creative-tab API", failure); }
    }
    private static Path canonical(Path path) {
        return SourcePaths.canonical(path);
    }
    private static SecurityException rejected(String message) { REJECTED.increment(); return new SecurityException(message); }
    @SuppressWarnings("unchecked") private static <T, E extends Throwable> T raise(Throwable failure) throws E { throw (E) failure; }
}

package com.yuan.intercept.weave;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;


public final class SafeClassWriter extends ClassWriter {

    private final ClassLoader loader;

    public SafeClassWriter(ClassReader reader, int flags, ClassLoader loader) {
        super(reader, flags);
        this.loader = loader;
    }

    @Override
    protected String getCommonSuperClass(String type1, String type2) {
        try {
            Class<?> a = load(type1);
            Class<?> b = load(type2);
            if (a.isAssignableFrom(b)) {
                return type1;
            }
            if (b.isAssignableFrom(a)) {
                return type2;
            }
            if (a.isInterface() || b.isInterface()) {
                return "java/lang/Object";
            }
            do {
                a = a.getSuperclass();
            } while (a != null && !a.isAssignableFrom(b));
            return a == null ? "java/lang/Object" : a.getName().replace('.', '/');
        } catch (Throwable failure) {
            return "java/lang/Object";
        }
    }

    private Class<?> load(String internalName) throws ClassNotFoundException {
        return Class.forName(internalName.replace('/', '.'), false, loader);
    }
}
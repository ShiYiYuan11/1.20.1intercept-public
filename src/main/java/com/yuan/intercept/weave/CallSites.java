package com.yuan.intercept.weave;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;


final class CallSites {
    private record Metadata(Set<String> declared, Set<String> sensitive, Set<String> polymorphic,
                            String parent, List<String> interfaces, boolean unavailable) { }
    private static final Metadata NOT_BOOTSTRAP = new Metadata(Set.of(), Set.of(), Set.of(), null, List.of(), false);
    private static final Metadata UNAVAILABLE = new Metadata(Set.of(), Set.of(), Set.of(), null, List.of(), true);
    private static final ConcurrentHashMap<String, Metadata> BOOTSTRAP_METHODS = new ConcurrentHashMap<>();
    private static final java.util.Map<ClassLoader, ConcurrentHashMap<String, Boolean>> SIGNATURE_TYPES
            = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final Handle BOOTSTRAP = new Handle(Opcodes.H_INVOKESTATIC,
            "com/yuan/intercept/boot/BootBridge", "compatibilityCallSite",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                    + "ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/invoke/CallSite;", false);

    private CallSites() { }

    static byte[] apply(String owner, byte[] bytes) {
        return apply(owner, bytes, Thread.currentThread().getContextClassLoader());
    }

    static byte[] apply(String owner, byte[] bytes, ClassLoader loader) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES);
        if (!node.name.equals(owner) || (node.version & 0xffff) < Opcodes.V1_7) return null;
        boolean changed = false;
        for (MethodNode method : node.methods) {


            if (method.name.startsWith("<")) continue;
            java.util.IdentityHashMap<AbstractInsnNode, Integer> positions = new java.util.IdentityHashMap<>();
            int position = 0;
            for (AbstractInsnNode instruction : method.instructions) positions.put(instruction, position++);
            for (AbstractInsnNode instruction : method.instructions.toArray()) {
                if (!(instruction instanceof MethodInsnNode call) || !ordinary(call)) continue;
                boolean protectedByOriginalHandler = false;
                int index = positions.get(instruction);
                for (var handler : method.tryCatchBlocks) {
                    if (index >= positions.get(handler.start) && index < positions.get(handler.end)) {
                        protectedByOriginalHandler = true;
                        break;
                    }
                }


                if (protectedByOriginalHandler) continue;
                Type result = Type.getReturnType(call.desc);
                boolean discardedReference = (result.getSort() == Type.OBJECT || result.getSort() == Type.ARRAY)
                        && call.getNext() != null && call.getNext().getOpcode() == Opcodes.POP;
                if (!discardedReference && !visibleResult(owner, result, loader)) continue;
                if (discardedReference) result = Type.getType(Object.class);
                Type[] arguments = Type.getArgumentTypes(call.desc);



                for (int i = 0; i < arguments.length; i++) {
                    if (arguments[i].getSort() == Type.OBJECT || arguments[i].getSort() == Type.ARRAY) arguments[i] = Type.getType(Object.class);
                }
                String descriptor;
                if (call.getOpcode() != Opcodes.INVOKESTATIC) {
                    Type[] withReceiver = new Type[arguments.length + 1];
                    withReceiver[0] = Type.getType(Object.class);
                    System.arraycopy(arguments, 0, withReceiver, 1, arguments.length);
                    descriptor = Type.getMethodDescriptor(result, withReceiver);
                } else descriptor = Type.getMethodDescriptor(result, arguments);
                String context = "call:" + owner + '#' + method.name + method.desc
                        + "->" + call.owner + '#' + call.name + call.desc;
                method.instructions.set(call, new InvokeDynamicInsnNode(call.name, descriptor, BOOTSTRAP,
                        call.getOpcode(), call.owner, call.name, call.desc, context));
                changed = true;
            }
        }
        if (!changed) return null;


        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static boolean visibleResult(String caller, Type result, ClassLoader loader) {
        if (result.getSort() == Type.ARRAY) result = result.getElementType();
        if (result.getSort() != Type.OBJECT) return true;
        String name = result.getInternalName();
        if (caller.substring(0, Math.max(0, caller.lastIndexOf('/')))
                .equals(name.substring(0, Math.max(0, name.lastIndexOf('/'))))) return true;
        ConcurrentHashMap<String, Boolean> cache;
        synchronized (SIGNATURE_TYPES) { cache = SIGNATURE_TYPES.computeIfAbsent(loader, ignored -> new ConcurrentHashMap<>()); }
        return cache.computeIfAbsent(name, type -> {
            try (InputStream stream = loader == null ? ClassLoader.getSystemResourceAsStream(type + ".class")
                    : loader.getResourceAsStream(type + ".class")) {
                if (stream == null) return false;
                ClassReader reader = new ClassReader(stream);
                return reader.getClassName().equals(type) && (reader.getAccess() & Opcodes.ACC_PUBLIC) != 0;
            } catch (IOException unreadable) { return false; }
        });
    }

    private static boolean ordinary(MethodInsnNode call) {
        if (call.name.startsWith("<") || call.owner.startsWith("[")) return false;
        int slots = call.getOpcode() == Opcodes.INVOKESTATIC ? 0 : 1;
        for (Type argument : Type.getArgumentTypes(call.desc)) slots += argument.getSize();
        if (slots > 254) return false;


        if (call.owner.startsWith("com/yuan/intercept/")) return false;
        return !sensitive(call.owner, call.name, call.desc);
    }

    private static boolean sensitive(String owner, String name, String descriptor) {
        Metadata metadata = BOOTSTRAP_METHODS.computeIfAbsent(owner, CallSites::bootstrapMetadata);
        if (metadata.unavailable || metadata.polymorphic.contains(name)) return true;
        String method = name + descriptor;
        if (metadata.declared.contains(method)) return metadata.sensitive.contains(method);
        if (metadata.parent != null && sensitive(metadata.parent, name, descriptor)) return true;
        for (String parent : metadata.interfaces) if (sensitive(parent, name, descriptor)) return true;
        return false;
    }

    private static Metadata bootstrapMetadata(String owner) {
        Class<?> type;
        try { type = Class.forName(owner.replace('/', '.'), false, null); }
        catch (ClassNotFoundException missing) { return NOT_BOOTSTRAP; }
        if (type.getClassLoader() != null) return NOT_BOOTSTRAP;
        try (InputStream stream = type.getResourceAsStream('/' + owner + ".class")) {
            if (stream == null) return UNAVAILABLE;
            ClassNode node = new ClassNode();
            new ClassReader(stream).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            if (!owner.equals(node.name)) return UNAVAILABLE;
            Set<String> declared = new HashSet<>(), sensitive = new HashSet<>(), polymorphic = new HashSet<>();
            for (MethodNode method : node.methods) {
                String key = method.name + method.desc;
                declared.add(key);
                java.util.ArrayList<org.objectweb.asm.tree.AnnotationNode> annotations = new java.util.ArrayList<>();
                if (method.visibleAnnotations != null) annotations.addAll(method.visibleAnnotations);
                if (method.invisibleAnnotations != null) annotations.addAll(method.invisibleAnnotations);
                for (var annotation : annotations) {
                    if (annotation.desc.equals("Ljdk/internal/reflect/CallerSensitive;")
                            || annotation.desc.equals("Lsun/reflect/CallerSensitive;")) sensitive.add(key);
                    if (annotation.desc.equals("Ljava/lang/invoke/MethodHandle$PolymorphicSignature;")) polymorphic.add(method.name);
                }
            }
            return new Metadata(Set.copyOf(declared), Set.copyOf(sensitive), Set.copyOf(polymorphic),
                    node.superName, List.copyOf(node.interfaces), false);
        } catch (IOException unreadable) {
            return UNAVAILABLE;
        }
    }
}

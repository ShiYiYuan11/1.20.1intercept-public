package com.yuan.intercept.weave;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.AnalyzerAdapter;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;


public final class AllTryCatch {
    private static final String BRIDGE = "com/yuan/intercept/boot/BootBridge";
    private static final String CALLBACK = "compatibilityFailure";
    private static final String CALLBACK_DESC = "(Ljava/lang/Throwable;Ljava/lang/String;)Z";
    private static final Object[] THROWABLE_STACK = {"java/lang/Throwable"};

    private AllTryCatch() { }

    public static byte[] apply(String className, byte[] bytes, ClassLoader loader) {
        return applyMethods(className, bytes, loader, null);
    }


    public static byte[] applySelected(String className, byte[] bytes, ClassLoader loader,
                                       java.util.Set<String> methodNames) {
        return applyMethods(className, bytes, loader, java.util.Objects.requireNonNull(methodNames, "methodNames"));
    }

    private static byte[] applyMethods(String className, byte[] bytes, ClassLoader loader,
                                       java.util.Set<String> methodNames) {
        ClassNode node = new ClassNode(Opcodes.ASM9);
        new ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES);
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if (methodNames != null && !methodNames.contains(method.name)
                    && !methodNames.contains(method.name + method.desc)) continue;
            if ((method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0
                    || method.instructions.size() == 0 || alreadyWrapped(method)) continue;
            AbstractInsnNode initialization = "<init>".equals(method.name)
                    ? initialization(node.name, method) : null;
            LabelNode start = new LabelNode();
            if (initialization == null) method.instructions.insert(start);
            else method.instructions.insert(initialization, start);
            LabelNode end = new LabelNode();
            LabelNode handler = new LabelNode();
            LabelNode rethrow = new LabelNode();
            method.instructions.add(end);
            method.instructions.add(handler);




            method.instructions.add(handlerFrame());
            for (String fatal : new String[]{"java/lang/ThreadDeath", "java/lang/VirtualMachineError",
                    "java/lang/VerifyError", "java/lang/ClassFormatError"}) {
                method.instructions.add(new InsnNode(Opcodes.DUP));
                method.instructions.add(new TypeInsnNode(Opcodes.INSTANCEOF, fatal));
                method.instructions.add(new JumpInsnNode(Opcodes.IFNE, rethrow));
            }
            method.instructions.add(new InsnNode(Opcodes.DUP));
            method.instructions.add(new LdcInsnNode(node.name + '#' + method.name + method.desc));
            method.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, CALLBACK, CALLBACK_DESC, false));
            method.instructions.add(new JumpInsnNode(Opcodes.IFEQ, rethrow));
            method.instructions.add(new InsnNode(Opcodes.POP));
            defaultReturn(method.instructions, Type.getReturnType(method.desc));
            method.instructions.add(rethrow);
            method.instructions.add(handlerFrame());
            method.instructions.add(new InsnNode(Opcodes.ATHROW));


            method.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, "java/lang/Throwable"));
            changed = true;
        }
        if (!changed) return null;
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static FrameNode handlerFrame() {
        return new FrameNode(Opcodes.F_NEW, 0, new Object[0], 1, THROWABLE_STACK);
    }

    private static boolean alreadyWrapped(MethodNode method) {
        for (AbstractInsnNode instruction : method.instructions) {
            if (instruction instanceof MethodInsnNode call && BRIDGE.equals(call.owner)
                    && CALLBACK.equals(call.name) && CALLBACK_DESC.equals(call.desc)) return true;
        }
        return false;
    }

    private static AbstractInsnNode initialization(String owner, MethodNode method) {
        ConstructorTracker tracker = new ConstructorTracker(owner, method);
        for (AbstractInsnNode instruction : method.instructions) {
            tracker.current = instruction;




            if (tracker.initialization != null && instruction.getOpcode() >= 0
                    && (containsUninitializedThis(tracker.locals) || containsUninitializedThis(tracker.stack))) {
                throw new IllegalArgumentException("Nonlinear constructor initialization: " + owner + method.desc);
            }
            instruction.accept(tracker);
        }
        if (tracker.initialization == null) {
            throw new IllegalArgumentException("Constructor has no initialized-this path: " + owner + method.desc);
        }
        return tracker.initialization;
    }

    private static boolean containsUninitializedThis(java.util.List<Object> values) {
        return values != null && values.contains(Opcodes.UNINITIALIZED_THIS);
    }

    private static final class ConstructorTracker extends AnalyzerAdapter {
        private AbstractInsnNode current;
        private AbstractInsnNode initialization;

        ConstructorTracker(String owner, MethodNode method) {
            super(Opcodes.ASM9, owner, method.access, method.name, method.desc, null);
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            if (opcode == Opcodes.INVOKESPECIAL && "<init>".equals(name) && stack != null) {
                int slots = 1;
                for (Type argument : Type.getArgumentTypes(descriptor)) slots += argument.getSize();
                int receiver = stack.size() - slots;
                if (receiver >= 0 && Opcodes.UNINITIALIZED_THIS.equals(stack.get(receiver))) {
                    if (initialization != null) throw new IllegalArgumentException("Multiple initialized-this paths");
                    initialization = current;
                }
            }
            super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
        }
    }

    private static void defaultReturn(InsnList code, Type result) {
        switch (result.getSort()) {
            case Type.VOID -> { }
            case Type.LONG -> code.add(new InsnNode(Opcodes.LCONST_0));
            case Type.DOUBLE -> code.add(new InsnNode(Opcodes.DCONST_0));
            case Type.FLOAT -> code.add(new InsnNode(Opcodes.FCONST_0));
            case Type.ARRAY -> {
                code.add(new InsnNode(Opcodes.ICONST_0));
                Type component = Type.getType(result.getDescriptor().substring(1));
                if (component.getSort() == Type.OBJECT || component.getSort() == Type.ARRAY) {
                    code.add(new TypeInsnNode(Opcodes.ANEWARRAY, component.getInternalName()));
                } else {
                    int kind = switch (component.getSort()) {
                        case Type.BOOLEAN -> Opcodes.T_BOOLEAN;
                        case Type.BYTE -> Opcodes.T_BYTE;
                        case Type.CHAR -> Opcodes.T_CHAR;
                        case Type.SHORT -> Opcodes.T_SHORT;
                        case Type.INT -> Opcodes.T_INT;
                        case Type.FLOAT -> Opcodes.T_FLOAT;
                        case Type.LONG -> Opcodes.T_LONG;
                        case Type.DOUBLE -> Opcodes.T_DOUBLE;
                        default -> throw new IllegalArgumentException("Invalid array component " + component);
                    };
                    code.add(new IntInsnNode(Opcodes.NEWARRAY, kind));
                }
            }
            case Type.OBJECT -> emptyReference(code, result.getInternalName());
            default -> code.add(new InsnNode(Opcodes.ICONST_0));
        }
        code.add(new InsnNode(result.getOpcode(Opcodes.IRETURN)));
    }

    private static void emptyReference(InsnList code, String type) {
        switch (type) {
            case "java/lang/Iterable", "java/util/Collection", "java/util/List" ->
                    call(code, "java/util/Collections", "emptyList", "()Ljava/util/List;");
            case "java/util/Set" -> call(code, "java/util/Collections", "emptySet", "()Ljava/util/Set;");
            case "java/util/SortedSet", "java/util/NavigableSet" ->
                    call(code, "java/util/Collections", "emptyNavigableSet", "()Ljava/util/NavigableSet;");
            case "java/util/Map" -> call(code, "java/util/Collections", "emptyMap", "()Ljava/util/Map;");
            case "java/util/SortedMap", "java/util/NavigableMap" ->
                    call(code, "java/util/Collections", "emptyNavigableMap", "()Ljava/util/NavigableMap;");
            case "java/util/Optional", "java/util/OptionalInt", "java/util/OptionalLong", "java/util/OptionalDouble" ->
                    call(code, type, "empty", "()L" + type + ';');
            case "java/util/stream/Stream", "java/util/stream/IntStream", "java/util/stream/LongStream",
                    "java/util/stream/DoubleStream" ->
                    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, type, "empty", "()L" + type + ';', true));
            case "java/util/concurrent/CompletableFuture", "java/util/concurrent/CompletionStage", "java/util/concurrent/Future" -> {
                code.add(new InsnNode(Opcodes.ACONST_NULL));
                call(code, "java/util/concurrent/CompletableFuture", "completedFuture",
                        "(Ljava/lang/Object;)Ljava/util/concurrent/CompletableFuture;");
            }
            case "java/util/ArrayList", "java/util/HashMap", "java/util/HashSet", "java/util/LinkedHashMap",
                    "java/util/LinkedHashSet", "java/util/LinkedList", "java/util/TreeMap", "java/util/TreeSet",
                    "java/util/ArrayDeque" -> {
                code.add(new TypeInsnNode(Opcodes.NEW, type));
                code.add(new InsnNode(Opcodes.DUP));
                code.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, type, "<init>", "()V", false));
            }
            case "java/util/Queue", "java/util/Deque" -> {
                code.add(new TypeInsnNode(Opcodes.NEW, "java/util/ArrayDeque"));
                code.add(new InsnNode(Opcodes.DUP));
                code.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/util/ArrayDeque", "<init>", "()V", false));
            }
            default -> code.add(new InsnNode(Opcodes.ACONST_NULL));
        }
    }

    private static void call(InsnList code, String owner, String name, String descriptor) {
        code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, owner, name, descriptor, false));
    }
}

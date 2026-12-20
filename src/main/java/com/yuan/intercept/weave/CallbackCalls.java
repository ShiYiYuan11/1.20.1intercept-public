package com.yuan.intercept.weave;

import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;


final class CallbackCalls {
    private CallbackCalls() { }

    static byte[] apply(String owner, byte[] bytes) {
        ClassNode node=new ClassNode();new ClassReader(bytes).accept(node,ClassReader.EXPAND_FRAMES);
        if(!node.name.equals(owner))return null;
        boolean changed=false;
        for(MethodNode method:node.methods)for(AbstractInsnNode instruction:method.instructions.toArray()) {
            if(!(instruction instanceof MethodInsnNode call)
                    || (call.getOpcode()!=Opcodes.INVOKEINTERFACE && call.getOpcode()!=Opcodes.INVOKEVIRTUAL)
                    || !java.util.Set.of("forEach","forEachRemaining","forEachOrdered").contains(call.name))continue;
            String hook=null;
            if(call.name.equals("forEach") && call.desc.equals("(Ljava/util/function/BiConsumer;)V") && bootstrapType(call.owner,Map.class))hook="compatibilityMapForEach";
            else if(call.desc.equals("(Ljava/util/function/Consumer;)V")) {
                if(call.name.equals("forEach") && bootstrapType(call.owner,Iterable.class))hook="compatibilityIterableForEach";
                else if(call.name.equals("forEachRemaining") && bootstrapType(call.owner,java.util.Iterator.class))hook="compatibilityIteratorForEach";
                else if(bootstrapType(call.owner,java.util.stream.Stream.class))hook=call.name.equals("forEachOrdered")
                        ? "compatibilityStreamForEachOrdered" : call.name.equals("forEach") ? "compatibilityStreamForEach" : null;
            }
            if(hook==null)continue;
            method.instructions.insertBefore(call,new LdcInsnNode("batch:"+owner+'#'+method.name+method.desc));
            method.instructions.set(call,new MethodInsnNode(Opcodes.INVOKESTATIC,"com/yuan/intercept/boot/BootBridge",hook,
                    "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;)V",false));
            changed=true;
        }
        if(!changed)return null;
        ClassWriter writer=new ClassWriter(ClassWriter.COMPUTE_MAXS);node.accept(writer);return writer.toByteArray();
    }

    private static boolean bootstrapType(String owner,Class<?> contract) {
        if(!owner.startsWith("java/"))return false;
        try{return contract.isAssignableFrom(Class.forName(owner.replace('/','.'),false,null));}
        catch(ClassNotFoundException missing){return false;}
    }
}

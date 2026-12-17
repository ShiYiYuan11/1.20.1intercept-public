package com.yuan.intercept.weave;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;


public final class CompatibilityPatches {
    private static final String MOD_SORTER = "net/minecraftforge/fml/loading/ModSorter";
    private static final String MOD_VERSION = "net/minecraftforge/forgespi/language/IModInfo$ModVersion";
    private static final String BRIDGE = "com/yuan/intercept/boot/BootBridge";
    private static final String VERSION_METHOD = "(L" + MOD_VERSION + ";Ljava/util/Map;)Z";
    private static final String ALLOWED_METHOD = "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Z";

    private CompatibilityPatches() { }

    public static byte[] apply(String className, byte[] bytes, ClassLoader loader) {
        if (!MOD_SORTER.equals(className)) return null;
        ClassNode node = new ClassNode(Opcodes.ASM9);
        new ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES);
        if (!apply(node)) return null;


        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    public static boolean apply(ClassNode node) {
        if (!MOD_SORTER.equals(node.name)) return false;
        for (MethodNode method : node.methods) {
            if (!method.name.equals("modVersionNotContained") || !method.desc.equals(VERSION_METHOD)
                    || (method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) continue;
            for (var instruction : method.instructions.toArray()) {
                if (instruction instanceof MethodInsnNode call && call.owner.equals(BRIDGE)
                        && call.name.equals("forgeVersionAllowed") && call.desc.equals(ALLOWED_METHOD)) return false;
            }
            boolean changed = false;
            for (var instruction : method.instructions.toArray()) {
                if (instruction.getOpcode() != Opcodes.IRETURN) continue;
                LabelNode result = new LabelNode();
                InsnList filter = new InsnList();


                filter.add(new InsnNode(Opcodes.DUP));
                filter.add(new JumpInsnNode(Opcodes.IFEQ, result));
                filter.add(new InsnNode(Opcodes.POP));
                filter.add(new VarInsnNode(Opcodes.ALOAD, 1));
                filter.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, MOD_VERSION,
                        "getModId", "()Ljava/lang/String;", true));
                filter.add(new VarInsnNode(Opcodes.ALOAD, 2));
                filter.add(new LdcInsnNode("forge"));
                filter.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/Map", "get",
                        "(Ljava/lang/Object;)Ljava/lang/Object;", true));
                filter.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/String", "valueOf",
                        "(Ljava/lang/Object;)Ljava/lang/String;", false));
                filter.add(new VarInsnNode(Opcodes.ALOAD, 1));
                filter.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, MOD_VERSION, "getVersionRange",
                        "()Lorg/apache/maven/artifact/versioning/VersionRange;", true));
                filter.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/String", "valueOf",
                        "(Ljava/lang/Object;)Ljava/lang/String;", false));
                filter.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "forgeVersionAllowed", ALLOWED_METHOD, false));
                filter.add(new InsnNode(Opcodes.ICONST_1));
                filter.add(new InsnNode(Opcodes.IXOR));
                filter.add(result);
                filter.add(new FrameNode(Opcodes.F_NEW, 3,
                        new Object[] {MOD_SORTER, MOD_VERSION, "java/util/Map"},
                        1, new Object[] {Opcodes.INTEGER}));
                method.instructions.insertBefore(instruction, filter);
                changed = true;
            }
            return changed;
        }
        return false;
    }







    public static boolean allowForgeVersion(String modId, String installed, String range) {
        if (!"forge".equals(modId)) return false;
        List<BigInteger> actual = numericVersion(installed);
        if (actual == null || actual.get(0).signum() <= 0 || range == null) return false;
        BigInteger major = actual.get(0);
        String spec = range.trim();
        if (spec.isEmpty()) return false;
        if (spec.charAt(0) != '[' && spec.charAt(0) != '(') {
            List<BigInteger> version = numericVersion(spec);
            return version != null && version.get(0).equals(major);
        }
        boolean sameMajor = false;
        int offset = 0;
        while (offset < spec.length()) {
            char open = spec.charAt(offset++);
            if (open != '[' && open != '(') return false;
            int end = offset;
            while (end < spec.length() && spec.charAt(end) != ']' && spec.charAt(end) != ')') end++;
            if (end == spec.length()) return false;
            char close = spec.charAt(end);
            String interval = spec.substring(offset, end);
            int comma = interval.indexOf(',');
            if (comma < 0) {
                List<BigInteger> exact = numericVersion(interval);
                if (open != '[' || close != ']' || exact == null) return false;
                sameMajor |= exact.get(0).equals(major);
            } else {
                if (interval.indexOf(',', comma + 1) >= 0) return false;
                String lowerText = interval.substring(0, comma).trim();
                String upperText = interval.substring(comma + 1).trim();
                List<BigInteger> lower = lowerText.isEmpty() ? null : numericVersion(lowerText);
                List<BigInteger> upper = upperText.isEmpty() ? null : numericVersion(upperText);
                if ((!lowerText.isEmpty() && lower == null) || (!upperText.isEmpty() && upper == null)
                        || (lower == null && open != '(') || (upper == null && close != ')')
                        || (lower == null && upper == null)) return false;
                if (lower != null && upper != null) {
                    int ordering = compare(lower, upper);
                    if (ordering > 0 || (ordering == 0 && (open != '[' || close != ']'))) return false;
                }



                boolean startsBeforeNextMajor = lower == null || lower.get(0).compareTo(major) <= 0;
                int upperVsFloor = upper == null ? 1 : compare(upper, List.of(major));
                boolean endsAtOrAfterMajor = upperVsFloor > 0 || (upperVsFloor == 0 && close == ']');
                sameMajor |= startsBeforeNextMajor && endsAtOrAfterMajor;
            }
            offset = end + 1;
            while (offset < spec.length() && Character.isWhitespace(spec.charAt(offset))) offset++;
            if (offset < spec.length()) {
                if (spec.charAt(offset++) != ',') return false;
                while (offset < spec.length() && Character.isWhitespace(spec.charAt(offset))) offset++;
                if (offset == spec.length()) return false;
            }
        }
        return sameMajor;
    }

    private static List<BigInteger> numericVersion(String version) {
        if (version == null) return null;
        String value = version.trim();



        if (value.isEmpty() || value.length() > 256) return null;
        List<BigInteger> parts = new ArrayList<>();
        int start = 0;
        for (int index = 0; index <= value.length(); index++) {
            if (index == value.length() || value.charAt(index) == '.') {
                if (index == start) return null;
                parts.add(new BigInteger(value.substring(start, index)));
                start = index + 1;
            } else if (value.charAt(index) < '0' || value.charAt(index) > '9') return null;
        }
        return parts;
    }

    private static int compare(List<BigInteger> left, List<BigInteger> right) {
        for (int index = 0; index < Math.max(left.size(), right.size()); index++) {
            BigInteger a = index < left.size() ? left.get(index) : BigInteger.ZERO;
            BigInteger b = index < right.size() ? right.get(index) : BigInteger.ZERO;
            int result = a.compareTo(b);
            if (result != 0) return result;
        }
        return 0;
    }
}

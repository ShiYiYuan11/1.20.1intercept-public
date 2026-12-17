package com.yuan.intercept.agent;


public final class NativeLock {

    private NativeLock() {
    }


    public static int install() { requireOwner(); return install0(); }
    private static native int install0();


    public static int seal() { requireOwner(); return seal0(); }
    private static native int seal0();

    public static int unseal() { requireOwner(); return unseal0(); }
    private static native int unseal0();

    public static int audit() { requireOwner(); return audit0(); }
    private static native int audit0();

    public static void enterOwn() { requireOwner(); enterOwn0(); }
    private static native void enterOwn0();

    public static void exitOwn() { requireOwner(); exitOwn0(); }
    private static native void exitOwn0();

    private static void requireOwner() {
        Class<?> owner = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
                .map(StackWalker.StackFrame::getDeclaringClass).filter(type -> type != NativeLock.class).findFirst().orElse(null));
        if (owner != com.yuan.intercept.core.Boot.class && owner != com.yuan.intercept.core.Restore.class) {
            throw new SecurityException("intercept: native control is agent-owned");
        }
    }

    public static native long[] stats();

    public static native int slotCount();

    public static native int legacyEntryPresent();
}

package com.yuan.intercept.boot;


public final class BootGuard {

    private BootGuard() {
    }

    public static void exitBlocked() {
        System.out.println("[intercept] blocked exit request");
    }

    public static void execBlocked(String command) {
        System.out.println("[intercept] blocked exec: " + command);
    }
}
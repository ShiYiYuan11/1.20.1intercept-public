package com.yuan.intercept.agent;

import java.lang.instrument.Instrumentation;


public final class AgentHolder {

    private static volatile Instrumentation inst;

    private AgentHolder() {
    }

    public static void set(Instrumentation instrumentation) {
        inst = instrumentation;
    }

    public static Instrumentation get() {
        return inst;
    }
}
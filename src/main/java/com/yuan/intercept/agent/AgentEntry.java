package com.yuan.intercept.agent;

import com.yuan.intercept.core.Boot;

import java.lang.instrument.Instrumentation;


public final class AgentEntry {

    private AgentEntry() {
    }

    public static void premain(String args, Instrumentation inst) {
        start(inst);
    }

    public static void agentmain(String args, Instrumentation inst) {
        start(inst);
    }

    private static synchronized void start(Instrumentation inst) {
        AgentHolder.set(inst);
        Boot.arm(inst);
    }
}
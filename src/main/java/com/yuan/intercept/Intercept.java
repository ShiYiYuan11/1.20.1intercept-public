package com.yuan.intercept;

import com.yuan.intercept.agent.SelfAttach;
import net.minecraftforge.fml.common.Mod;







@Mod(Intercept.MODID)
public class Intercept {

    public static final String MODID = "intercept";

    static {
        if (!agentReady()) {
            try {
                SelfAttach.attach();
            } catch (Throwable failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
        if (!agentReady()) {
            throw new IllegalStateException("intercept: agent did not finish startup");
        }
    }

    private static boolean agentReady() {
        try {
            Class<?> bridge = Class.forName("com.yuan.intercept.boot.BootBridge", true, null);
            return (Boolean) bridge.getMethod("ready").invoke(null);
        } catch (ClassNotFoundException notAttached) {
            return false;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot read bootstrap agent state", failure);
        }
    }

    public Intercept() {
    }
}

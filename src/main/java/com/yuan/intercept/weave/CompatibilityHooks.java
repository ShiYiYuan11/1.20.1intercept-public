package com.yuan.intercept.weave;

import java.util.Set;


final class CompatibilityHooks {
    private CompatibilityHooks() { }

    static Set<String> methods(String owner) {
        return switch (owner) {
            case "net/minecraft/client/renderer/entity/EntityRenderDispatcher" -> Set.of("render", "m_114384_");
            case "net/minecraft/world/level/Level" -> Set.of("guardEntityTick", "m_46653_");
            case "net/minecraft/client/gui/screens/Screen" -> Set.of("wrapScreenError", "m_96579_");
            case "net/minecraft/server/MinecraftServer" -> Set.of("resetStatusCache");
            case "net/minecraft/client/renderer/texture/TextureManager" -> Set.of("close");
            case "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase" -> Set.of("initCache", "m_60611_");
            default -> Set.of();
        };
    }
}

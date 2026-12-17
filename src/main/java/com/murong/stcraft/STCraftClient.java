package com.murong.stcraft;

import com.murong.stcraft.client.ClientPayloads;
import com.murong.stcraft.client.CompanionRenderer;
import com.murong.stcraft.client.SkinCache;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import com.murong.stcraft.client.CompanionInventoryScreen;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = STCraft.MODID, dist = Dist.CLIENT)
public class STCraftClient {

    public STCraftClient(IEventBus modBus) {
        modBus.addListener(STCraftClient::onRenderers);
        modBus.addListener((RegisterMenuScreensEvent e) -> e.register(STCraft.COMPANION_MENU.get(), CompanionInventoryScreen::new));
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> {
            SkinCache.reset();
            ClientPayloads.reset();
        });
    }

    private static void onRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(STCraft.COMPANION.get(), CompanionRenderer::new);
    }
}

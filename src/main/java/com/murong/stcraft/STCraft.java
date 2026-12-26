package com.murong.stcraft;

import com.murong.stcraft.client.ClientPayloads;
import com.murong.stcraft.entity.CompanionEntity;
import com.murong.stcraft.entity.CompanionMenu;
import com.murong.stcraft.entity.Graveyard;
import com.murong.stcraft.group.GroupChatService;
import com.murong.stcraft.group.GroupCommands;
import com.murong.stcraft.network.*;
import com.murong.stcraft.tavern.*;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.item.ItemTossEvent;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.slf4j.Logger;

import java.util.List;

import com.mojang.logging.LogUtils;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

@Mod(STCraft.MODID)
public class STCraft
{
    public static final String MODID = "stcraft";
    public static final Logger LOGGER = LogUtils.getLogger();

    public static final DeferredRegister<EntityType<?>> ENTITIES =
            DeferredRegister.create(Registries.ENTITY_TYPE, MODID);

    public static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, MODID);
    public static final DeferredHolder<MenuType<?>, MenuType<CompanionMenu>> COMPANION_MENU =
            MENUS.register("companion", () -> IMenuTypeExtension.create(CompanionMenu::new));

    public static final DeferredHolder<EntityType<?>, EntityType<CompanionEntity>> COMPANION =
            ENTITIES.register("companion", () ->
                    EntityType.Builder.of(CompanionEntity::new, MobCategory.CREATURE)
                            .sized(0.6F, 1.8F)
                            .clientTrackingRange(10)
                            .build(MODID + ":companion"));

    public STCraft(IEventBus modEventBus, ModContainer modContainer)
    {
        modEventBus.addListener(this::commonSetup);
        ENTITIES.register(modEventBus);
        MENUS.register(modEventBus);
        modEventBus.addListener(STCraft::onAttributes);

        modEventBus.addListener((RegisterPayloadHandlersEvent e) -> {
            var r = e.registrar("6");
            r.playToServer(SetSkinPayload.TYPE, SetSkinPayload.CODEC, SetSkinPayload::handle);
            r.playToServer(ChatSendPayload.TYPE, ChatSendPayload.CODEC, ChatService::handleSend);
            r.playToServer(ChatActionPayload.TYPE, ChatActionPayload.CODEC, ChatService::handleAction);
            r.playToClient(OpenChatPayload.TYPE, OpenChatPayload.CODEC, ClientPayloads::handleOpen);
            r.playToClient(ChatHistoryPayload.TYPE, ChatHistoryPayload.CODEC, ClientPayloads::handleHistory);
            r.playToClient(ChatReplyPayload.TYPE, ChatReplyPayload.CODEC, ClientPayloads::handleReply);
            r.playToClient(ChatDeltaPayload.TYPE, ChatDeltaPayload.CODEC, ClientPayloads::handleDelta);
            r.playToServer(ChatStatePayload.TYPE, ChatStatePayload.CODEC, ChatService::handleState);
            r.playToServer(SkinRequestPayload.TYPE, SkinRequestPayload.CODEC, SkinRequestPayload::handle);
            r.playToClient(AffinityPayload.TYPE, AffinityPayload.CODEC, ClientPayloads::handleAffinity);
            r.playToClient(SkinDataPayload.TYPE, SkinDataPayload.CODEC, ClientPayloads::handleSkin);

            r.playToClient(OpenGroupChatPayload.TYPE, OpenGroupChatPayload.CODEC, ClientPayloads::handleOpenGroup);
            r.playToClient(GroupChatHistoryPayload.TYPE, GroupChatHistoryPayload.CODEC, ClientPayloads::handleGroupHistory);
            r.playToClient(GroupMembersPayload.TYPE, GroupMembersPayload.CODEC, ClientPayloads::handleGroupMembers);
            r.playToClient(GroupChatReplyPayload.TYPE, GroupChatReplyPayload.CODEC, ClientPayloads::handleGroupReply);
            r.playToClient(GroupChatDeltaPayload.TYPE, GroupChatDeltaPayload.CODEC, ClientPayloads::handleGroupDelta);
            r.playToServer(GroupChatSendPayload.TYPE, GroupChatSendPayload.CODEC, GroupChatService::handleGuiSend);
            r.playToServer(GroupChatActionPayload.TYPE, GroupChatActionPayload.CODEC, GroupChatService::handleGuiAction);
            r.playToServer(GroupChatStatePayload.TYPE, GroupChatStatePayload.CODEC, GroupChatService::handleGuiState);
        });

        NeoForge.EVENT_BUS.register(this);
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent e) -> {
            TavernCommands.register(e.getDispatcher());
            CharacterCommands.register(e.getDispatcher());
            PersonaCommands.register(e.getDispatcher());
            GroupCommands.register(e.getDispatcher());
        });
        NeoForge.EVENT_BUS.addListener((PlayerEvent.Clone e) -> {
            String v = e.getOriginal().getPersistentData().getString(PersonaService.KEY);
            if (!v.isEmpty()) e.getEntity().getPersistentData().putString(PersonaService.KEY, v);
            String vn = e.getOriginal().getPersistentData().getString(PersonaService.NAME_KEY);
            if (!vn.isEmpty()) e.getEntity().getPersistentData().putString(PersonaService.NAME_KEY, vn);
        });
        NeoForge.EVENT_BUS.addListener((LivingDropsEvent e) -> {
            if (e.getSource().getEntity() instanceof CompanionEntity c) e.getDrops().forEach(c::markLoot);
        });
        NeoForge.EVENT_BUS.addListener((LivingDeathEvent e) -> {
            LivingEntity victim = e.getEntity();
            if (victim instanceof ServerPlayer sp && sp.server != null) {
                for (ServerLevel lvl : sp.server.getAllLevels()) {
                    for (CompanionEntity c : lvl.getEntities(COMPANION.get(), LivingEntity::isAlive)) {
                        c.onPlayerDeath(sp);
                    }
                }
                Graveyard.get(sp.server).onPlayerDeath(sp.getUUID());
            }
            if (victim.level() instanceof ServerLevel sl && !(victim instanceof CompanionEntity)) {
                var killer = e.getSource().getEntity();
                for (CompanionEntity c : sl.getEntitiesOfClass(CompanionEntity.class,
                        victim.getBoundingBox().inflate(32.0), LivingEntity::isAlive)) {
                    if (c != killer && c.wasFighting(victim)) {
                        c.onAssistedKill(victim);
                    }
                }
            }
        });
        NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickBlock e) -> {
            if (e.getEntity().isSecondaryUseActive()) return;
            Level level = e.getLevel();
            BlockPos pos = e.getPos();
            BlockState state = level.getBlockState(pos);
            if (!(state.getBlock() instanceof BedBlock) || !state.getValue(BedBlock.OCCUPIED)) return;
            BlockPos head = state.getValue(BedBlock.PART) == BedPart.HEAD
                    ? pos : pos.relative(state.getValue(BedBlock.FACING));
            List<CompanionEntity> sleeping = level.getEntitiesOfClass(CompanionEntity.class, new AABB(head).inflate(1.0),
                    c -> c.isSleeping() && head.equals(c.getSleepingPos().orElse(null)));
            if (!sleeping.isEmpty()) {
                if (!level.isClientSide) sleeping.forEach(CompanionEntity::wake);
                e.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide));
                e.setCanceled(true);
            }
        });
        NeoForge.EVENT_BUS.addListener(ChatService::handleMention);
        NeoForge.EVENT_BUS.addListener((ItemTossEvent e) -> CompanionEntity.markGift(e.getPlayer(), e.getEntity()));
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post e) -> {
            MinecraftServer s = e.getServer();
            if (s.getTickCount() % 20 == 0) Graveyard.get(s).tick(s);
            GroupChatService.onServerTick(s);
        });

        modContainer.registerConfig(ModConfig.Type.COMMON, Config.SPEC);
    }

    private static void onAttributes(EntityAttributeCreationEvent event)
    {
        event.put(COMPANION.get(), CompanionEntity.createAttributes().build());
    }

    public static ResourceLocation id(String path)
    {
        return ResourceLocation.fromNamespaceAndPath(MODID, path);
    }

    private void commonSetup(FMLCommonSetupEvent event)
    {
        LOGGER.info("HELLO FROM COMMON SETUP");
    }

    @SubscribeEvent
    public void onServerStarting(ServerStartingEvent event)
    {
        LOGGER.info("HELLO from server starting");
    }
}

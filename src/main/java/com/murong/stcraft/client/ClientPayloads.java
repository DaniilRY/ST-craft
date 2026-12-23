package com.murong.stcraft.client;

import com.murong.stcraft.network.*;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.HashMap;
import java.util.Map;

public final class ClientPayloads
{
    private static final Map<Integer, Integer> AFFINITIES = new HashMap<>();

    private ClientPayloads() {}

    public static int getAffinity(int entityId) { return AFFINITIES.getOrDefault(entityId, 0); }
    public static void setAffinityLocal(int entityId, int value) { AFFINITIES.put(entityId, value); }
    public static void reset() { AFFINITIES.clear(); }

    private static CompanionChatScreen activeChat(Minecraft mc, int entityId)
    {
        if (mc.screen instanceof CompanionChatScreen cs && cs.entityId() == entityId) return cs;
        if (mc.screen instanceof CompanionSkinScreen ss && ss.parentChat() != null && ss.parentChat().entityId() == entityId) {
            return ss.parentChat();
        }
        return null;
    }

    public static void handleOpen(OpenChatPayload p, IPayloadContext ctx)
    {
        ctx.enqueueWork(() -> Minecraft.getInstance().setScreen(
                new CompanionChatScreen(p.entityId(), p.name(), p.userName(), p.history())));
    }

    public static void handleHistory(ChatHistoryPayload p, IPayloadContext ctx)
    {
        ctx.enqueueWork(() -> {
            CompanionChatScreen cs = activeChat(Minecraft.getInstance(), p.entityId());
            if (cs != null) cs.setHistory(p.history(), p.waiting());
        });
    }

    public static void handleAffinity(AffinityPayload p, IPayloadContext ctx)
    {
        ctx.enqueueWork(() -> {
            AFFINITIES.put(p.entityId(), p.value());
            Minecraft mc = Minecraft.getInstance();
            if (mc.screen instanceof CompanionSkinScreen ss && ss.entityId() == p.entityId())
            {
                ss.setAffinity(p.value());
            }
            CompanionChatScreen cs = activeChat(mc, p.entityId());
            if (cs != null) cs.setAffinity(p.value());
        });
    }

    public static void handleSkin(SkinDataPayload p, IPayloadContext ctx)
    {
        ctx.enqueueWork(() -> SkinCache.receive(p.skin(), p.data()));
    }

    public static void handleDelta(ChatDeltaPayload p, IPayloadContext ctx)
    {
        ctx.enqueueWork(() -> {
            CompanionChatScreen cs = activeChat(Minecraft.getInstance(), p.entityId());
            if (cs != null) cs.appendDelta(p.text());
        });
    }

    public static void handleReply(ChatReplyPayload p, IPayloadContext ctx)
    {
        ctx.enqueueWork(() -> {
            Minecraft mc = Minecraft.getInstance();
            ChatLine line = p.line();
            CompanionChatScreen cs = activeChat(mc, p.entityId());
            if (cs != null)
            {
                cs.add(line);
            }
            else if (mc.player != null)
            {
                if (line.role() == ChatLine.COMPANION)
                {
                    Entity e = mc.level == null ? null : mc.level.getEntity(p.entityId());
                    String name = e != null ? e.getName().getString() : "?";
                    mc.player.sendSystemMessage(Component.literal("<" + name + "> " + line.text()));
                }

                else if (line.role() == ChatLine.SYSTEM)
                {
                    mc.player.sendSystemMessage(Component.translatable(line.text(), line.args().toArray()).withStyle(ChatFormatting.GRAY));
                }

                else if (line.role() == ChatLine.INFO)
                {
                    mc.player.sendSystemMessage(Component.translatable(line.text(), line.args().toArray()).withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.ITALIC));
                }

                else if (line.role() == ChatLine.ERROR)
                {
                    mc.player.sendSystemMessage(Component.translatable("stcraft.chat.error", Component.translatable(line.text(), line.args().toArray())).withStyle(ChatFormatting.RED));
                }
            }
        });
    }
}
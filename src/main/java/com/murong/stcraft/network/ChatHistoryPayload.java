package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import java.util.List;

public record ChatHistoryPayload(int entityId, List<ChatLine> history, boolean waiting) implements CustomPacketPayload
{
    public static final Type<ChatHistoryPayload> TYPE = new Type<>(STCraft.id("chat_history"));
    public static final StreamCodec<RegistryFriendlyByteBuf, ChatHistoryPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, ChatHistoryPayload::entityId,
            ChatLine.CODEC.apply(ByteBufCodecs.list()), ChatHistoryPayload::history,
            ByteBufCodecs.BOOL, ChatHistoryPayload::waiting,
            ChatHistoryPayload::new);

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

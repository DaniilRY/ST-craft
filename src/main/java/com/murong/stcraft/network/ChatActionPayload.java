package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public record ChatActionPayload(int entityId, int action) implements CustomPacketPayload
{
    public static final int REGENERATE = 0, DELETE_LAST = 1;

    public static final Type<ChatActionPayload> TYPE = new Type<>(STCraft.id("chat_action"));
    public static final StreamCodec<RegistryFriendlyByteBuf, ChatActionPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, ChatActionPayload::entityId,
            ByteBufCodecs.VAR_INT, ChatActionPayload::action,
            ChatActionPayload::new);

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

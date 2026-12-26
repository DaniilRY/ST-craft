package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public record GroupChatStatePayload(boolean open) implements CustomPacketPayload
{
    public static final Type<GroupChatStatePayload> TYPE = new Type<>(STCraft.id("group_chat_state"));
    public static final StreamCodec<RegistryFriendlyByteBuf, GroupChatStatePayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.BOOL, GroupChatStatePayload::open,
            GroupChatStatePayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

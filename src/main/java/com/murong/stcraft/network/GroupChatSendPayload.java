package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public record GroupChatSendPayload(String text, boolean radio) implements CustomPacketPayload
{
    public static final Type<GroupChatSendPayload> TYPE = new Type<>(STCraft.id("group_chat_send"));
    public static final StreamCodec<RegistryFriendlyByteBuf, GroupChatSendPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, GroupChatSendPayload::text,
            ByteBufCodecs.BOOL, GroupChatSendPayload::radio,
            GroupChatSendPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public record GroupChatDeltaPayload(String groupName, String speaker, String text) implements CustomPacketPayload
{
    public static final Type<GroupChatDeltaPayload> TYPE = new Type<>(STCraft.id("group_chat_delta"));
    public static final StreamCodec<RegistryFriendlyByteBuf, GroupChatDeltaPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, GroupChatDeltaPayload::groupName,
            ByteBufCodecs.STRING_UTF8, GroupChatDeltaPayload::speaker,
            ByteBufCodecs.STRING_UTF8, GroupChatDeltaPayload::text,
            GroupChatDeltaPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

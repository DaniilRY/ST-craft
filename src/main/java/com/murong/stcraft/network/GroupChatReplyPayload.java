package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public record GroupChatReplyPayload(
        String groupName,
        GroupChatLine line,
        boolean moreWaiting,
        String nextThinkingSpeaker
) implements CustomPacketPayload
{
    public static final Type<GroupChatReplyPayload> TYPE = new Type<>(STCraft.id("group_chat_reply"));
    public static final StreamCodec<RegistryFriendlyByteBuf, GroupChatReplyPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, GroupChatReplyPayload::groupName,
            GroupChatLine.CODEC, GroupChatReplyPayload::line,
            ByteBufCodecs.BOOL, GroupChatReplyPayload::moreWaiting,
            ByteBufCodecs.STRING_UTF8, GroupChatReplyPayload::nextThinkingSpeaker,
            GroupChatReplyPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

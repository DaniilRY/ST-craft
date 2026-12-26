package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public record GroupChatActionPayload(int action, boolean radio) implements CustomPacketPayload
{
    public static final int REGENERATE = 0, DELETE_LAST = 1, TOGGLE_AUTO = 2;

    public static final Type<GroupChatActionPayload> TYPE = new Type<>(STCraft.id("group_chat_action"));
    public static final StreamCodec<RegistryFriendlyByteBuf, GroupChatActionPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, GroupChatActionPayload::action,
            ByteBufCodecs.BOOL, GroupChatActionPayload::radio,
            GroupChatActionPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

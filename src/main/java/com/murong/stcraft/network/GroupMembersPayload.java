package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import java.util.List;

public record GroupMembersPayload(String groupName, List<GroupMemberInfo> members) implements CustomPacketPayload
{
    public static final Type<GroupMembersPayload> TYPE = new Type<>(STCraft.id("group_members"));
    public static final StreamCodec<RegistryFriendlyByteBuf, GroupMembersPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, GroupMembersPayload::groupName,
            GroupMemberInfo.CODEC.apply(ByteBufCodecs.list()), GroupMembersPayload::members,
            GroupMembersPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

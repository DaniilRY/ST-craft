package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import java.util.List;

public record OpenGroupChatPayload(
        String groupName,
        String userName,
        List<GroupMemberInfo> members,
        boolean radioMode,
        boolean autoMode,
        int autoDelaySeconds,
        boolean waiting,
        String thinkingSpeaker,
        List<GroupChatLine> history
) implements CustomPacketPayload
{
    public static final Type<OpenGroupChatPayload> TYPE = new Type<>(STCraft.id("open_group_chat"));
    private static final StreamCodec<RegistryFriendlyByteBuf, List<GroupMemberInfo>> MEMBER_LIST =
            GroupMemberInfo.CODEC.apply(ByteBufCodecs.list()).cast();
    private static final StreamCodec<RegistryFriendlyByteBuf, List<GroupChatLine>> LINE_LIST =
            GroupChatLine.CODEC.apply(ByteBufCodecs.list()).cast();

    public static final StreamCodec<RegistryFriendlyByteBuf, OpenGroupChatPayload> CODEC = StreamCodec.of(
            (buf, p) -> {
                ByteBufCodecs.STRING_UTF8.encode(buf, p.groupName());
                ByteBufCodecs.STRING_UTF8.encode(buf, p.userName());
                MEMBER_LIST.encode(buf, p.members());
                ByteBufCodecs.BOOL.encode(buf, p.radioMode());
                ByteBufCodecs.BOOL.encode(buf, p.autoMode());
                ByteBufCodecs.VAR_INT.encode(buf, p.autoDelaySeconds());
                ByteBufCodecs.BOOL.encode(buf, p.waiting());
                ByteBufCodecs.STRING_UTF8.encode(buf, p.thinkingSpeaker());
                LINE_LIST.encode(buf, p.history());
            },
            buf -> new OpenGroupChatPayload(
                    ByteBufCodecs.STRING_UTF8.decode(buf),
                    ByteBufCodecs.STRING_UTF8.decode(buf),
                    MEMBER_LIST.decode(buf),
                    ByteBufCodecs.BOOL.decode(buf),
                    ByteBufCodecs.BOOL.decode(buf),
                    ByteBufCodecs.VAR_INT.decode(buf),
                    ByteBufCodecs.BOOL.decode(buf),
                    ByteBufCodecs.STRING_UTF8.decode(buf),
                    LINE_LIST.decode(buf)
            )
    );

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}

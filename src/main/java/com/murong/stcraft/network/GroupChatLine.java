package com.murong.stcraft.network;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

import java.util.List;

public record GroupChatLine(int role, String speaker, String text, List<String> args)
{
    public GroupChatLine(int role, String speaker, String text)
    {
        this(role, speaker, text, List.of());
    }

    public static GroupChatLine fromNotice(ChatLine line)
    {
        return new GroupChatLine(line.role(), "", line.text(), line.args());
    }

    public static final StreamCodec<ByteBuf, GroupChatLine> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, GroupChatLine::role,
            ByteBufCodecs.STRING_UTF8, GroupChatLine::speaker,
            ByteBufCodecs.STRING_UTF8, GroupChatLine::text,
            ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list()), GroupChatLine::args,
            GroupChatLine::new);
}

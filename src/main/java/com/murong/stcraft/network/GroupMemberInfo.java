package com.murong.stcraft.network;

import io.netty.buffer.ByteBuf;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

public record GroupMemberInfo(String name, int status, int distanceBlocks)
{
    public static final int ALIVE_NEAR = 0;
    public static final int ALIVE_FAR = 1;
    public static final int MUTED = 2;
    public static final int DEAD_OR_MISSING = 3;

    public static final StreamCodec<ByteBuf, GroupMemberInfo> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, GroupMemberInfo::name,
            ByteBufCodecs.VAR_INT, GroupMemberInfo::status,
            ByteBufCodecs.VAR_INT, GroupMemberInfo::distanceBlocks,
            GroupMemberInfo::new);

    /**
     * Форматирование участника без лишних ключей локализации:
     * белый (+ дистанция) = жив, серый зачёркнутый = в муте, тёмно-красный = мёртв / нет в мире.
     */
    public MutableComponent formatComponent()
    {
        if (status == MUTED) {
            return Component.literal(name).withStyle(ChatFormatting.GRAY, ChatFormatting.STRIKETHROUGH);
        }
        if (status == DEAD_OR_MISSING) {
            return Component.literal(name).withStyle(ChatFormatting.RED);
        }
        MutableComponent c = Component.literal(name).withStyle(ChatFormatting.WHITE);
        if (distanceBlocks >= 0) {
            ChatFormatting dc = status == ALIVE_NEAR ? ChatFormatting.GREEN : ChatFormatting.YELLOW;
            c.append(Component.literal(" (" + distanceBlocks + "m)").withStyle(dc));
        }
        return c;
    }
}

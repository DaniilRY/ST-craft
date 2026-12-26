package com.murong.stcraft.network;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

import java.util.List;

/**
 * Единое минималистичное форматирование реплик для индивидуального чата, группового чата и @упоминаний:
 * "Имя: текст" (цветной только ник, *курсив* серым курсивом, **жирный** жирным, без лишних префиксов).
 */
public final class ChatFormat
{
    private ChatFormat() {}

    public static MutableComponent speaker(String name, ChatFormatting nameColor, Component body)
    {
        return Component.empty()
                .append(Component.literal(name).withStyle(nameColor))
                .append(Component.literal(": ").withStyle(ChatFormatting.WHITE))
                .append(body);
    }

    public static MutableComponent speakerMarkdown(String name, ChatFormatting nameColor, String text)
    {
        return speaker(name, nameColor, markdown(text));
    }

    /** Разметка *курсив* и **жирный**, аналогичная CompanionChatScreen. */
    public static MutableComponent markdown(String s)
    {
        MutableComponent out = Component.empty();
        if (s == null || s.isEmpty()) return out;
        StringBuilder buf = new StringBuilder();
        boolean italic = false, bold = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '*') {
                flush(out, buf, italic, bold);
                if (i + 1 < s.length() && s.charAt(i + 1) == '*') {
                    bold = !bold;
                    i++;
                } else {
                    italic = !italic;
                }
            } else {
                buf.append(ch);
            }
        }
        flush(out, buf, italic, bold);
        return out;
    }

    private static void flush(MutableComponent out, StringBuilder buf, boolean italic, boolean bold)
    {
        if (buf.isEmpty()) return;
        Style st = Style.EMPTY.withItalic(italic).withBold(bold);
        if (italic) st = st.withColor(ChatFormatting.GRAY);
        else st = st.withColor(ChatFormatting.WHITE);
        out.append(Component.literal(buf.toString()).withStyle(st));
        buf.setLength(0);
    }

    public static MutableComponent systemNotice(String key, List<String> args)
    {
        return Component.literal("— ")
                .append(Component.translatable(key, args.toArray()))
                .append(" —")
                .withStyle(ChatFormatting.GREEN, ChatFormatting.ITALIC);
    }

    public static MutableComponent infoNotice(String key, List<String> args)
    {
        return Component.literal("— ")
                .append(Component.translatable(key, args.toArray()))
                .append(" —")
                .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.ITALIC);
    }

    public static MutableComponent errorNotice(String key, List<String> args)
    {
        return Component.translatable("stcraft.chat.error",
                Component.translatable(key, args.toArray())).withStyle(ChatFormatting.RED);
    }
}

package com.murong.stcraft.entity;

import net.minecraft.network.chat.Component;

/** Уровни отношения персонажа к игроку по шкале от -10 до 10. */
public enum Relation
{
    HOSTILE("hostile", 0xFFE03030,
            "You are hostile to {{user}} and ready to attack them: you are angry, do not trust them and refuse their requests. A sincere apology may soften you a little."),
    WARY("wary", 0xFFFF8C1A,
            "You dislike and distrust {{user}}: be curt. You may agree to simple things like waiting or following, but you never give away your things."),
    NEUTRAL("neutral", 0xFFFFE030,
            "{{user}} is just an acquaintance: be polite but reserved and agree to reasonable requests."),
    WARM("warm", 0xFF9BE63A,
            "You like {{user}}: be friendly and willing to help."),
    FRIENDLY("friendly", 0xFF2EAD3B,
            "{{user}} is your close friend: be warm, open and glad to help.");

    public static final int MIN = AffinityRules.MIN, MAX = AffinityRules.MAX, WARY_FLOOR = AffinityRules.WARY_MIN;

    private final String id;
    public final int color;
    public final String prompt;

    Relation(String id, int color, String prompt)
    {
        this.id = id;
        this.color = color;
        this.prompt = prompt;
    }

    public static Relation of(int value)
    {
        return AffinityRules.relationOf(value);
    }

    public Component title()
    {
        return Component.translatable("stcraft.relation." + id);
    }
}

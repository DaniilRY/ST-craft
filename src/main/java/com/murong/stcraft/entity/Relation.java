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

    public static final int MIN = -10, MAX = 10, WARY_FLOOR = -6;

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
        if (value <= -7) return HOSTILE;
        if (value <= -3) return WARY;
        if (value <= 2) return NEUTRAL;
        if (value <= 6) return WARM;
        return FRIENDLY;
    }

    public Component title()
    {
        return Component.translatable("stcraft.relation." + id);
    }

    /** Согласится ли он выполнить команду модели при таком отношении. */
    public boolean allows(String marker)
    {
        boolean give = marker.regionMatches(true, 0, "[GIVE:", 0, 6);
        return switch (this) {
            case HOSTILE -> !give && !marker.equals("[FOLLOW]") && !marker.equals("[STAY]") && !marker.equals("[HOME]");
            case WARY -> !give && !marker.equals("[HOME]");
            default -> true;
        };
    }
}

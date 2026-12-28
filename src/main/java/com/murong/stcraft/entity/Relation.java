package com.murong.stcraft.entity;

import net.minecraft.network.chat.Component;

/** Уровни отношения персонажа к игроку по шкале от -10 до 10. */
public enum Relation
{
    HOSTILE("hostile", 0xFFE03030,
            "Current disposition toward {{user}}: Hostile. {{user}} has provoked or wronged you; you deeply distrust them, refuse gameplay favors ([FOLLOW], [GIVE], etc.), and express anger or hostility in {{char}}'s authentic voice. A sincere apology or meaningful amends may gradually soften your stance."),
    WARY("wary", 0xFFFF8C1A,
            "Current disposition toward {{user}}: Wary and distrustful. Express suspicion, tension, or distance in {{char}}'s natural temperament (do not flatten your personality). You may reluctantly accept simple movement requests ([STAY], [FOLLOW]) when reasonable, but refuse to hand over your gear ([GIVE])."),
    NEUTRAL("neutral", 0xFFFFE030,
            "Current disposition toward {{user}}: Neutral baseline (unless your character card, World Info / Lorebook, or chat history already establishes a specific bond, rivalry, or history with {{user}}, in which case honor that lore). Express yourself fully in {{char}}'s true temperament and speech style—never act bland, stiff, or indifferent. Cooperate with reasonable gameplay requests when in character."),
    WARM("warm", 0xFF9BE63A,
            "Current disposition toward {{user}}: Favorable. You trust or feel positively toward {{user}} and are willing to help them, expressing camaraderie, respect, or warmth strictly in {{char}}'s own characteristic style."),
    FRIENDLY("friendly", 0xFF2EAD3B,
            "Current disposition toward {{user}}: Deeply bonded and high trust. {{user}} means a great deal to you (as a close friend, trusted ally, or family, fitting your story); stand by them and speak openly while keeping {{char}}'s authentic personality.");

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

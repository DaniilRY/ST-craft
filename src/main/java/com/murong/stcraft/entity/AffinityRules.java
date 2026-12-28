package com.murong.stcraft.entity;

import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;

/**
 * Единый свод правил отношений персонажа к игроку: диапазон шкалы, границы уровней,
 * очки за действия, дневные лимиты и скорость прощения.
 */
public final class AffinityRules
{
    private AffinityRules() {}

    // Диапазон шкалы отношений
    public static final int MIN = -10;
    public static final int MAX = 10;
    public static final int DEFAULT = 0;

    // Границы уровней отношений (включительно)
    public static final int HOSTILE_MAX = -7;   // -10 .. -7 : Вражда
    public static final int WARY_MIN = -6;      //  -6 .. -3 : Недоверие
    public static final int WARY_MAX = -3;
    public static final int NEUTRAL_MIN = -2;   //  -2 ..  2 : Нейтралитет
    public static final int NEUTRAL_MAX = 2;
    public static final int WARM_MIN = 3;       //   3 ..  6 : Приятельство
    public static final int WARM_MAX = 6;
    public static final int FRIENDLY_MIN = 7;   //   7 .. 10 : Дружба

    /** Порог, при котором персонаж открыто нападает на игрока (пока не разагрится). */
    public static final int AGGRO_THRESHOLD = MIN;

    // Очки за действия
    public static final int CHAT_LIKE_GAIN = 1;
    public static final int CHAT_DISLIKE_PENALTY = -1;
    public static final int CHAT_MAX_SHIFT = 10;     // максимальный разовый сдвиг через [AFFINITY:±N]
    public static final int LORE_SHIFT_MIN = 2;      // порог кардинального сюжетного сдвига по лору
    public static final int GIFT_COMMON_GAIN = 1;
    public static final int GIFT_RARE_GAIN = 2;
    public static final int HIT_PENALTY = -1;
    public static final long HIT_COOLDOWN_TICKS = 40L; // не чаще раза в 2 секунды
    public static final int KILL_PENALTY = -3;

    // Дневные лимиты прироста (на один игровой день = 24000 тиков)
    public static final long DAY_TICKS = 24000L;
    public static final int CHAT_DAILY_LIMIT = 3;
    public static final int LORE_DAILY_POSITIVE_LIMIT = 10; // суммарный дневной бюджет крупных сюжетных плюсов (>= +2)
    public static final int GIFT_DAILY_LIMIT = 3;

    // Скорость прощения враждебности: +1 каждые 5 минут (6000 тиков) вплоть до WARY_MIN (-6)
    public static final int FORGIVE_TICKS = 6000;
    public static final int FORGIVE_CEILING = WARY_MIN;

    public static int clamp(int value)
    {
        return Mth.clamp(value, MIN, MAX);
    }

    public static Relation relationOf(int value)
    {
        if (value <= HOSTILE_MAX) return Relation.HOSTILE;
        if (value <= WARY_MAX) return Relation.WARY;
        if (value <= NEUTRAL_MAX) return Relation.NEUTRAL;
        if (value <= WARM_MAX) return Relation.WARM;
        return Relation.FRIENDLY;
    }

    /** Сколько очков отношения приносит подаренный предмет (0, если подарок бесполезен или вреден). */
    public static int giftPoints(ItemStack s)
    {
        if (s.isEmpty()) return 0;
        if (s.is(Items.ROTTEN_FLESH) || s.is(Items.SPIDER_EYE) || s.is(Items.POISONOUS_POTATO) || s.is(Items.PUFFERFISH)) {
            return 0;
        }
        if (s.is(Items.DIAMOND) || s.is(Items.EMERALD) || s.is(Items.GOLD_INGOT) || s.is(Items.NETHERITE_INGOT)
                || s.getRarity() != Rarity.COMMON) {
            return GIFT_RARE_GAIN;
        }
        return s.has(DataComponents.FOOD) || CompanionEntity.slotFor(s) != null ? GIFT_COMMON_GAIN : 0;
    }
}

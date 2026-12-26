package com.murong.stcraft;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class Tuning
{
    private Tuning() {}

    public static final double FOLLOW_START = 5.0;
    public static final double FOLLOW_STOP = 2.5;
    public static final double RUN_DISTANCE = 8.0;
    public static final double TELEPORT_DISTANCE = 20.0;
    public static final int HOME_RADIUS = 12;

    public static final double COMBAT_LEASH = 10.0;
    public static final int REGEN_DELAY_TICKS = 5;
    public static final int GIFT_RANGE = 5; // за подарком и своим дропом идёт не дальше
    public static final double PICKUP_NEAR = 2.0; // просто брошенное берёт только в этом радиусе
    public static final double GIFT_ADDRESS_RANGE = 6.0; // откуда можно бросить вещь "ему"
    public static final double HOSTILE_RANGE = 12.0; // с какого расстояния нападает на врага
    public static double mentionRange() { return get(Config.CHAT_RANGE); } // как далеко слышит обращение @имя //64
    public static final int COMBAT_MEMORY_TICKS = 3600; // 3 минуты помнит недавний бой и убитых врагов
    public static final int MAX_COMBAT_RECORDS = 16;

    private static <T> T get(ModConfigSpec.ConfigValue<T> val)
    {
        return Config.SPEC.isLoaded() ? val.get() : val.getDefault();
    }

    public static int respawnSeconds() { return get(Config.RESPAWN_SECONDS); }

    // Tavern
    public static String tavernUrl()
    {
        String url = get(Config.TAVERN_URL).trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        return url;
    }

    public static int tavernTimeoutSeconds() { return get(Config.TIMEOUT_SECONDS); }
    public static boolean streaming() { return get(Config.STREAMING); }
    public static int minReplyTokens() { return get(Config.MIN_REPLY_TOKENS); }

    // Chat
    public static int historyMax() { return get(Config.HISTORY_MAX); }
    public static int promptHistory() { return get(Config.PROMPT_HISTORY); }
    public static int chatInputMax() { return get(Config.CHAT_INPUT_MAX); }
    public static double chatRange() { return get(Config.CHAT_RANGE); }

    // Prompts
    public static final String CHAT_HINT = "This is a conversation inside Minecraft: {{char}} is a companion standing next to {{user}} in the game world. Keep replies short, 1-3 sentences, and stay in character.";
    public static final String GROUP_CHAT_HINT = "This is a group conversation inside Minecraft between {{user}} and companions (%s). Write ONLY {{char}}'s own reply (1-3 sentences, in character). Never write lines or actions on behalf of {{user}} or other companions, and do not prefix your reply with \"{{char}}:\".";
    public static final String RADIO_CHAT_HINT = "This is a group conversation over radio (walkie-talkie) inside Minecraft between {{user}} and companions (%s). You may be far away from {{user}}. Write ONLY {{char}}'s own reply over the radio (1-3 sentences, in character). Never write lines on behalf of {{user}} or other companions, and do not prefix your reply with \"{{char}}:\".";
    public static final String RADIO_FAR_NOTE = "Note: you are currently far away from {{user}} (%s), communicating by radio, so you cannot physically hand over items ([GIVE:...]) right now.";
    public static final String AUTO_MODE_NUDGE = "[Continue the group conversation naturally as {{char}} in 1-2 short sentences, reacting to the latest remarks in character. Write ONLY as {{char}} and do not prefix with your name.]";
    public static final String MARKER_HINT = "You can walk. First answer what {{user}} said, in character. Only when {{user}} talks about where you should be, add one service tag at the very end of your reply: [FOLLOW] if you agree to follow {{user}}; [STAY] if you agree to stand still here and wait; [FREE] if {{user}} releases you and you agree to wander around the place where you were released; [GOHOME] if {{user}} tells you to go home and you agree. If {{user}} tells you that this place is your home and you accept it, add [HOME]. If {{user}} asks you to hand over something from your gear and you agree, add [GIVE:item_id:count] using the exact id from your gear list, for example [GIVE:minecraft:arrow:16] for sixteen arrows. If {{user}} names no amount, or asks for all of it, write [GIVE:item_id] without a count: it hands over everything you have of that item. Never offer more than your gear list shows. You have your own will: if you do not like the request or the situation, refuse in character and add no tag. You may also decide to stop following on your own. Never mention the tags. Example: \"Sure, lead the way. [FOLLOW]\"";
    public static final String REACTION_HINT = "Separately from the tags above, you may change your relationship score with {{user}} by adding [AFFINITY:+N] or [AFFINITY:-N] at the very end of your reply when {{user}}'s words genuinely affect how you feel: use +1 or -1 for ordinary kindness, care, rudeness or threats; use a larger shift (+2 to +10, or -2 to -10) ONLY when {{user}} reveals, touches upon, or violates something deeply tied to your lore, backstory, beliefs, secrets, goals, or personal triggers from your character description or world info. Most normal messages should have no affinity tag at all.";
    public static final String STATE_FOLLOWING = "Current state: you are following {{user}}.";
    public static final String STATE_FOLLOWING_OTHER = "Current state: you are currently accompanying %s and busy with them (you are NOT following {{user}}). You can chat with {{user}}, but if {{user}} asks you to follow them, stay here, wander freely, go home, or change your home, tell them in character that you are busy accompanying %s right now, and do NOT add [FOLLOW], [STAY], [FREE], [GOHOME], or [HOME].";
    public static final String STATE_STAYING = "Current state: you are standing still here and waiting.";
    public static final String STATE_FREE = "Current state: you are free: you wander around the place where you were released and follow no one.";
}

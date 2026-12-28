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
    public static final double NEARBY_THREAT_RANGE = 24.0; // радиус оценки опасных мобов вокруг для контекста модели
    public static final double NEARBY_BOSS_RANGE = 64.0; // радиус обнаружения боссов для контекста модели
    public static final double NEARBY_COMPANION_RANGE = 24.0; // радиус обнаружения других компаньонов поблизости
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
    public static boolean adaptiveReplyLength() { return get(Config.ADAPTIVE_REPLY_LENGTH); }

    // Prompts
    public static final String CHAT_HINT = "This conversation takes place inside a Minecraft world where {{char}} stands next to {{user}}, but {{char}}'s personality, memories, speech style, worldview, and emotional depth come strictly from their character card and World Info / Lorebook. Match reply length to the moment: keep casual travel chatter or quick action acknowledgments concise (1-3 sentences), but when the conversation touches plot revelations, personal history, lore, mysteries, arguments, or strong emotions, write a fuller, natural response (several sentences or 1-3 paragraphs) with genuine reasoning, emotional weight, and character voice.";
    public static final String CHAT_HINT_SHORT = "This is a conversation inside Minecraft: {{char}} is a companion standing next to {{user}} in the game world. Keep replies short, 1-3 sentences, and stay in character.";

    public static final String GROUP_CHAT_HINT = "This is a group conversation inside a Minecraft world between {{user}} and companions (%s). Write ONLY {{char}}'s own reply, faithful to {{char}}'s personality, speech style, and lore. Keep casual remarks concise (1-3 sentences), but give a fuller, thoughtful response when reacting to plot revelations, lore, debates, or emotional moments. Never write lines or actions on behalf of {{user}} or other companions, and do not prefix your reply with \"{{char}}:\".";
    public static final String GROUP_CHAT_HINT_SHORT = "This is a group conversation inside Minecraft between {{user}} and companions (%s). Write ONLY {{char}}'s own reply (1-3 sentences, in character). Never write lines or actions on behalf of {{user}} or other companions, and do not prefix your reply with \"{{char}}:\".";

    public static final String RADIO_CHAT_HINT = "This is a group conversation over radio (walkie-talkie) inside a Minecraft world between {{user}} and companions (%s). You may be far away from {{user}}. Write ONLY {{char}}'s own reply over the radio, faithful to {{char}}'s personality and lore (concise for routine chatter, fuller and expressive for plot or emotional moments). Never write lines on behalf of {{user}} or other companions, and do not prefix your reply with \"{{char}}:\".";
    public static final String RADIO_CHAT_HINT_SHORT = "This is a group conversation over radio (walkie-talkie) inside Minecraft between {{user}} and companions (%s). You may be far away from {{user}}. Write ONLY {{char}}'s own reply over the radio (1-3 sentences, in character). Never write lines on behalf of {{user}} or other companions, and do not prefix your reply with \"{{char}}:\".";

    public static final String RADIO_FAR_NOTE = "Note: you are currently far away from {{user}} (%s), communicating by radio, so you cannot physically hand over items ([GIVE:...]) right now.";
    public static final String AUTO_MODE_NUDGE = "[Continue the group conversation naturally as {{char}}, reacting to the latest remarks in {{char}}'s authentic voice (1-3 sentences for light banter, or longer if unpacking an active plot or emotional topic). Write ONLY as {{char}} and do not prefix with your name.]";

    public static final String MARKER_HINT = "Gameplay actions: you can move and hand over items in the game world. First respond to {{user}} in character. Only when {{user}} explicitly asks about your movement or home, append one service tag at the very end of your reply: [FOLLOW] if you agree to follow {{user}}; [STAY] if you agree to stand still here and wait; [FREE] if {{user}} releases you and you agree to wander freely nearby; [GOHOME] if {{user}} tells you to go home and you agree; [HOME] if {{user}} tells you this place is your home and you accept. If {{user}} asks you to hand over an item from your gear and you agree, append [GIVE:item_id:count] using the exact id from your gear list (e.g. [GIVE:minecraft:arrow:16]), or [GIVE:item_id] without count to hand over all of it. Never offer more than your gear list shows. You have your own will: if a request conflicts with your personality, situation, or trust level, refuse in character and add no tag. Never mention service tags aloud.";
    public static final String WORLD_CONTEXT_NOTE = "Treat biome, weather, time of day, health, and ordinary gear strictly as silent background awareness (use them only for immediate combat, severe wounds, or direct gameplay requests). Do NOT make filler small talk about the weather, biome, or time of day, and never let Minecraft scenery distract from ongoing plot, lore, or personal conversation.";
    public static final String REACTION_HINT = "Relationship tags: separately from action tags, append [AFFINITY:+N] or [AFFINITY:-N] (where N is 1 to 10) at the very end of your reply whenever {{user}}'s words or actions genuinely shift how you feel toward them. Use +1 or -1 for notable kindness, empathy, rudeness, or threats; use a significant shift (+2 to +10, or -2 to -10) whenever {{user}} reveals, touches upon, honors, or violates something tied to your lore, past, loved ones, kinship, secrets, core beliefs, or personal triggers.";
    public static final String POST_HISTORY_REMINDER = "[Roleplay & Tag Check for {{char}}:\n"
            + "1. Plot & Lore Focus: React directly to the substance and subtext of {{user}}'s latest message. Cross-check {{user}}'s claims and notable items against {{char}}'s own identity, abilities, memories, and World Info / Lorebook (respecting {{char}}'s actual POV—do not assume unrevealed facts, and when {{user}} DOES reveal a major truth, contradiction, shared power, or connection to your past, confront and unpack it with {{char}}'s full emotional and logical reaction instead of brushing it off or changing the subject).\n"
            + "2. Voice & Depth: Stay unmistakably in {{char}}'s personality and speech style.%s\n"
            + "3. Fresh Tag Evaluation: Service tags are stripped from saved chat history, so evaluate them fresh for THIS reply. Append movement/item tags ([FOLLOW], [STAY], [FREE], [GOHOME], [HOME], [GIVE:...]) only if requested and accepted. If {{user}}'s message meaningfully affects your trust, emotional bond, kinship, respect, or hostility—especially on lore or personal revelations—append [AFFINITY:+N] or [AFFINITY:-N] at the very end.]";
    public static final String POST_HISTORY_DEPTH_ADAPTIVE = " Keep casual banter brief, but write a thorough, expressive response with reasoning and emotion when addressing plot, lore, or personal conflict.";
    public static final String POST_HISTORY_DEPTH_SHORT = " Keep your reply concise (1-3 sentences).";

    public static String chatHint() {
        return adaptiveReplyLength() ? CHAT_HINT : CHAT_HINT_SHORT;
    }

    public static String groupChatHint() {
        return adaptiveReplyLength() ? GROUP_CHAT_HINT : GROUP_CHAT_HINT_SHORT;
    }

    public static String radioChatHint() {
        return adaptiveReplyLength() ? RADIO_CHAT_HINT : RADIO_CHAT_HINT_SHORT;
    }

    public static String postHistoryReminder() {
        return POST_HISTORY_REMINDER.formatted(
                adaptiveReplyLength() ? POST_HISTORY_DEPTH_ADAPTIVE : POST_HISTORY_DEPTH_SHORT);
    }
    public static final String STATE_FOLLOWING = "Current state: you are following {{user}}.";
    public static final String STATE_FOLLOWING_OTHER = "Current state: you are currently accompanying %s and busy with them (you are NOT following {{user}}). You can chat with {{user}}, but if {{user}} asks you to follow them, stay here, wander freely, go home, or change your home, tell them in character that you are busy accompanying %s right now, and do NOT add [FOLLOW], [STAY], [FREE], [GOHOME], or [HOME].";
    public static final String STATE_STAYING = "Current state: you are standing still here and waiting.";
    public static final String STATE_FREE = "Current state: you are free: you wander around the place where you were released and follow no one.";
}

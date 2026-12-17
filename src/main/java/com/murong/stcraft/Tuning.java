package com.murong.stcraft;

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
    public static final int RESPAWN_SECONDS = Config.RESPAWN_SECONDS.get();
    public static final int GIFT_RANGE = 5; // за подарком и своим дропом идёт не дальше
    public static final double PICKUP_NEAR = 2.0; // просто брошенное берёт только в этом радиусе
    public static final double GIFT_ADDRESS_RANGE = 6.0; // откуда можно бросить вещь "ему"
    public static final double HOSTILE_RANGE = 12.0; // с какого расстояния нападает на врага
    public static final int FORGIVE_TICKS = 6000; // +1 к плохому отношению раз в 5 минут
    public static final double MENTION_RANGE = 64.0; // как далеко слышит обращение @имя

    // Tavern
    public static final String TAVERN_URL = Config.TAVERN_URL.get(); // Адрес SillyTavern
    public static final int TAVERN_TIMEOUT_SECONDS = Config.TIMEOUT_SECONDS.get(); // Сколько секунд ждать ответа Таверны, прежде чем сообщить об ошибке
    public static final int MIN_REPLY_TOKENS = Config.MIN_REPLY_TOKENS.get(); // Нижняя граница max_tokens: чтобы модели с рассуждениями не тратили весь лимит и успевали ответить

    // Chat
    public static final int HISTORY_MAX = Config.HISTORY_MAX.get(); // Сколько сообщений хранится в ленте для каждой пары игрок и компаньон
    public static final int PROMPT_HISTORY = Config.PROMPT_HISTORY.get(); // Сколько последних реплик уходит модели с каждым запросом
    public static final int CHAT_INPUT_MAX = Config.CHAT_INPUT_MAX.get(); // Максимальная длина одного сообщения игрока в символах
    public static final double CHAT_RANGE = Config.CHAT_RANGE.get(); // Как далеко от игрока может быть компаньон, чтобы сообщения из чата доходили до него

    // Prompts
    public static final String CHAT_HINT = "This is a conversation inside Minecraft: {{char}} is a companion standing next to {{user}} in the game world. Keep replies short, 1-3 sentences, and stay in character.";
    //public static final String MARKER_HINT = "You can walk. First answer what {{user}} said, in character. Only when {{user}} talks about where you should be, add one service tag at the very end of your reply: [FOLLOW] if you agree to follow {{user}}; [STAY] if you agree to stand still here and wait; [FREE] if {{user}} releases you and you agree to wander around the place where you were released; [GOHOME] if {{user}} tells you to go home and you agree. If {{user}} tells you that this place is your home and you accept it, add [HOME]. If {{user}} asks you to hand over something from your gear and you agree, add [GIVE:item_id] using the exact id from your gear list, for example [GIVE:minecraft:iron_sword]. You have your own will: if you do not like the request or the situation, refuse in character and add no tag. You may also decide to stop following on your own. Never mention the tags. Example: \"Sure, lead the way. [FOLLOW]\"";
    public static final String MARKER_HINT = "You can walk. First answer what {{user}} said, in character. Only when {{user}} talks about where you should be, add one service tag at the very end of your reply: [FOLLOW] if you agree to follow {{user}}; [STAY] if you agree to stand still here and wait; [FREE] if {{user}} releases you and you agree to wander around the place where you were released; [GOHOME] if {{user}} tells you to go home and you agree. If {{user}} tells you that this place is your home and you accept it, add [HOME]. If {{user}} asks you to hand over something from your gear and you agree, add [GIVE:item_id:count] using the exact id from your gear list, for example [GIVE:minecraft:arrow:16] for sixteen arrows. If {{user}} names no amount, or asks for all of it, write [GIVE:item_id] without a count: it hands over everything you have of that item. Never offer more than your gear list shows. You have your own will: if you do not like the request or the situation, refuse in character and add no tag. You may also decide to stop following on your own. Never mention the tags. Example: \"Sure, lead the way. [FOLLOW]\"";
    public static final String REACTION_HINT = "Separately from the tags above: if {{user}}'s last message is kind, caring or a sincere compliment, add [LIKE] at the end of your reply; if it is rude, insulting or threatening, add [DISLIKE]; otherwise add neither.";
    public static final String STATE_FOLLOWING = "Current state: you are following {{user}}.";
    public static final String STATE_STAYING = "Current state: you are standing still here and waiting.";
    public static final String STATE_FREE = "Current state: you are free: you wander around the place where you were released and follow no one.";
}

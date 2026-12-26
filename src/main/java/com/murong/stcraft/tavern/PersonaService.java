package com.murong.stcraft.tavern;

import net.minecraft.server.level.ServerPlayer;

public final class PersonaService {
    private PersonaService() {}

    public static final String KEY = "stcraft_persona";
    public static final String NAME_KEY = "stcraft_persona_name";

    public static String selected(ServerPlayer sp)
    {
        return sp.getPersistentData().getString(KEY);
    }

    public static String displayName(ServerPlayer sp)
    {
        String cached = sp.getPersistentData().getString(NAME_KEY);
        return cached == null || cached.isBlank() ? sp.getGameProfile().getName() : cached;
    }

    public static void cacheName(ServerPlayer sp, String personaName)
    {
        if (personaName == null || personaName.isBlank() || personaName.equals(sp.getGameProfile().getName())) {
            sp.getPersistentData().remove(NAME_KEY);
        } else {
            sp.getPersistentData().putString(NAME_KEY, personaName);
        }
    }

    public static Persona pick(TavernClient.Settings st, String selected, String nick)
    {
        return st.persona(selected).orElse(new Persona("", nick, ""));
    }
}
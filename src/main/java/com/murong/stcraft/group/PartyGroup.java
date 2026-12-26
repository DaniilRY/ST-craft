package com.murong.stcraft.group;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

import java.util.*;

/**
 * Модель группового чата по схеме «один игрок — несколько персонажей».
 */
public final class PartyGroup
{
    private final String name;
    private UUID activePlayer;
    private String activePlayerName = "";
    private final LinkedHashSet<String> members = new LinkedHashSet<>();
    private final LinkedHashSet<String> mutedMembers = new LinkedHashSet<>();
    private final Map<String, String> memberNames = new LinkedHashMap<>();

    private String tavernGroupId = "";
    private String tavernChatId = "";
    private int autoDelaySeconds = 5;
    private boolean allowSelfResponses = false;

    // Runtime-состояние (не сохраняется в NBT, чтобы после рестарта сервера генерация не шла сама без игрока)
    private boolean autoModeEnabled = false;
    private boolean autoRadioMode = false;
    private long nextAutoTickGameTime = 0L;
    private boolean generating = false;
    private int guiOpenTicks = 0;

    public PartyGroup(String name, String tavernChatId)
    {
        this.name = name.trim();
        this.tavernChatId = tavernChatId == null ? "" : tavernChatId.trim();
    }

    public String name() { return name; }
    public String key() { return normalizeKey(name); }

    public static String normalizeKey(String raw)
    {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    public UUID activePlayer() { return activePlayer; }
    public String activePlayerName() { return activePlayerName; }
    public boolean hasPlayer() { return activePlayer != null; }

    public void setActivePlayer(UUID playerUuid, String playerName)
    {
        this.activePlayer = playerUuid;
        this.activePlayerName = playerName == null ? "" : playerName;
        if (playerUuid == null) {
            this.autoModeEnabled = false;
            this.guiOpenTicks = 0;
        }
    }

    public Set<String> members() { return Collections.unmodifiableSet(members); }
    public Set<String> mutedMembers() { return Collections.unmodifiableSet(mutedMembers); }

    public boolean hasMember(String avatar) { return members.contains(avatar); }
    public boolean isMuted(String avatar) { return mutedMembers.contains(avatar); }

    public String displayNameOf(String avatar)
    {
        String n = memberNames.get(avatar);
        if (n != null && !n.isBlank()) return n;
        if (avatar == null) return "?";
        return avatar.endsWith(".png") ? avatar.substring(0, avatar.length() - 4) : avatar;
    }

    public boolean addMember(String avatar, String displayName)
    {
        if (avatar == null || avatar.isBlank()) return false;
        if (displayName != null && !displayName.isBlank()) {
            memberNames.put(avatar, displayName.trim());
        }
        return members.add(avatar);
    }

    public boolean removeMember(String avatar)
    {
        if (avatar == null || avatar.isBlank()) return false;
        mutedMembers.remove(avatar);
        memberNames.remove(avatar);
        return members.remove(avatar);
    }

    public void updateMemberName(String avatar, String displayName)
    {
        if (avatar != null && !avatar.isBlank() && displayName != null && !displayName.isBlank()) {
            memberNames.put(avatar, displayName.trim());
        }
    }

    public boolean mute(String avatar)
    {
        if (!members.contains(avatar)) return false;
        return mutedMembers.add(avatar);
    }

    public boolean unmute(String avatar)
    {
        return mutedMembers.remove(avatar);
    }

    public void syncMembersFromTavern(Collection<String> tavernMembers, Collection<String> tavernDisabled, Map<String, String> knownNames)
    {
        if (tavernMembers != null && !tavernMembers.isEmpty()) {
            for (String av : tavernMembers) {
                if (av != null && !av.isBlank()) {
                    members.add(av);
                    String kn = knownNames.get(av);
                    if (kn != null && !kn.isBlank()) memberNames.put(av, kn);
                }
            }
        }
        if (tavernDisabled != null) {
            mutedMembers.clear();
            for (String av : tavernDisabled) {
                if (members.contains(av)) mutedMembers.add(av);
            }
        }
    }

    /** Ищет участника группы по имени карточки или первому слову имени. */
    public String findMemberAvatarByName(String query)
    {
        if (query == null || query.isBlank()) return null;
        String q = stripQuotes(query.trim());
        if (q.isEmpty()) return null;

        for (String av : members) {
            if (displayNameOf(av).equalsIgnoreCase(q) || av.equalsIgnoreCase(q)) return av;
        }
        String partial = null;
        for (String av : members) {
            String dn = displayNameOf(av);
            String first = dn.split("\\s+", 2)[0];
            if (first.equalsIgnoreCase(q) || dn.toLowerCase(Locale.ROOT).startsWith(q.toLowerCase(Locale.ROOT))) {
                if (partial != null) return null; // неоднозначно
                partial = av;
            }
        }
        return partial;
    }

    private static String stripQuotes(String s)
    {
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    public String tavernGroupId() { return tavernGroupId; }
    public void setTavernGroupId(String id) { this.tavernGroupId = id == null ? "" : id.trim(); }

    public String tavernChatId() { return tavernChatId; }
    public void setTavernChatId(String chatId) { this.tavernChatId = chatId == null ? "" : chatId.trim(); }

    public int autoDelaySeconds() { return autoDelaySeconds; }
    public void setAutoDelaySeconds(int sec) { this.autoDelaySeconds = Math.max(1, Math.min(999, sec)); }

    public boolean allowSelfResponses() { return allowSelfResponses; }
    public void setAllowSelfResponses(boolean allow) { this.allowSelfResponses = allow; }

    public boolean isAutoModeEnabled() { return autoModeEnabled; }
    public boolean isAutoRadioMode() { return autoRadioMode; }

    public void setAutoMode(boolean enabled, boolean radio, long currentGameTime)
    {
        this.autoModeEnabled = enabled;
        this.autoRadioMode = radio;
        if (enabled) {
            scheduleNextAutoTick(currentGameTime);
        }
    }

    public void scheduleNextAutoTick(long currentGameTime)
    {
        this.nextAutoTickGameTime = currentGameTime + (long) autoDelaySeconds * 20L;
    }

    public long nextAutoTickGameTime() { return nextAutoTickGameTime; }

    public boolean isGenerating() { return generating; }
    public void setGenerating(boolean generating) { this.generating = generating; }

    public boolean isGuiOpen() { return guiOpenTicks > 0; }

    public void setGuiOpen(boolean open)
    {
        this.guiOpenTicks = open ? 60 : 0;
    }

    public void tickGui()
    {
        if (guiOpenTicks > 0) guiOpenTicks--;
    }

    public CompoundTag save()
    {
        CompoundTag tag = new CompoundTag();
        tag.putString("Name", name);
        if (activePlayer != null) {
            tag.putUUID("ActivePlayer", activePlayer);
            tag.putString("ActivePlayerName", activePlayerName);
        }
        tag.putString("TavernGroupId", tavernGroupId);
        tag.putString("TavernChatId", tavernChatId);
        tag.putInt("AutoDelay", autoDelaySeconds);
        tag.putBoolean("AllowSelf", allowSelfResponses);

        ListTag mList = new ListTag();
        for (String m : members) mList.add(StringTag.valueOf(m));
        tag.put("Members", mList);

        ListTag dList = new ListTag();
        for (String d : mutedMembers) dList.add(StringTag.valueOf(d));
        tag.put("Muted", dList);

        CompoundTag names = new CompoundTag();
        memberNames.forEach((av, dn) -> {
            if (av != null && !av.isBlank() && dn != null && !dn.isBlank()) {
                names.putString(av, dn);
            }
        });
        tag.put("MemberNames", names);
        return tag;
    }

    public static PartyGroup load(CompoundTag tag)
    {
        String name = tag.getString("Name").trim();
        String chatId = tag.getString("TavernChatId").trim();
        PartyGroup g = new PartyGroup(name, chatId);
        if (tag.hasUUID("ActivePlayer")) {
            g.activePlayer = tag.getUUID("ActivePlayer");
            g.activePlayerName = tag.getString("ActivePlayerName");
        }
        g.tavernGroupId = tag.getString("TavernGroupId").trim();
        g.autoDelaySeconds = Math.max(1, tag.contains("AutoDelay") ? tag.getInt("AutoDelay") : 5);
        g.allowSelfResponses = tag.getBoolean("AllowSelf");

        CompoundTag names = tag.getCompound("MemberNames");
        for (String k : names.getAllKeys()) {
            String dn = names.getString(k);
            if (!dn.isBlank()) g.memberNames.put(k, dn);
        }
        for (Tag t : tag.getList("Members", Tag.TAG_STRING)) {
            String av = t.getAsString();
            if (!av.isBlank()) g.members.add(av);
        }
        for (Tag t : tag.getList("Muted", Tag.TAG_STRING)) {
            String av = t.getAsString();
            if (g.members.contains(av)) g.mutedMembers.add(av);
        }
        return g;
    }
}

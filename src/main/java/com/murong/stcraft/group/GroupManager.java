package com.murong.stcraft.group;

import com.murong.stcraft.entity.Graveyard;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.LevelResource;

import java.util.*;

/**
 * Персистентное хранилище групповых чатов мира ("stcraft_groups").
 * Обеспечивает инварианты:
 * - один игрок состоит максимум в одном групповом чате одновременно;
 * - присоединиться к чату можно только если в нём сейчас нет игрока.
 */
public class GroupManager extends SavedData
{
    private final Map<String, PartyGroup> groups = new LinkedHashMap<>();

    public static GroupManager get(MinecraftServer server)
    {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(GroupManager::new, GroupManager::load), "stcraft_groups");
    }

    private static GroupManager load(CompoundTag tag, HolderLookup.Provider registries)
    {
        GroupManager gm = new GroupManager();
        Set<UUID> assignedPlayers = new HashSet<>();
        for (Tag t : tag.getList("Groups", Tag.TAG_COMPOUND)) {
            PartyGroup g = PartyGroup.load((CompoundTag) t);
            if (g.name().isEmpty()) continue;
            // Защита инварианта: игрок не может числиться сразу в двух группах
            if (g.activePlayer() != null && !assignedPlayers.add(g.activePlayer())) {
                g.setActivePlayer(null, "");
            }
            gm.groups.put(g.key(), g);
        }
        return gm;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries)
    {
        ListTag list = new ListTag();
        for (PartyGroup g : groups.values()) {
            list.add(g.save());
        }
        tag.put("Groups", list);
        return tag;
    }

    public Collection<PartyGroup> allGroups()
    {
        return Collections.unmodifiableCollection(groups.values());
    }

    public PartyGroup getByName(String name)
    {
        return groups.get(PartyGroup.normalizeKey(name));
    }

    public PartyGroup getPlayerGroup(UUID playerId)
    {
        if (playerId == null) return null;
        for (PartyGroup g : groups.values()) {
            if (playerId.equals(g.activePlayer())) return g;
        }
        return null;
    }

    public PartyGroup createGroup(ServerPlayer creator, String rawName)
    {
        String cleanName = stripQuotes(rawName == null ? "" : rawName.trim());
        String key = PartyGroup.normalizeKey(cleanName);
        if (cleanName.isEmpty() || groups.containsKey(key)) return null;

        String chatId = buildGroupChatFileName(creator.server, cleanName);
        PartyGroup group = new PartyGroup(cleanName, chatId);
        group.setActivePlayer(creator.getUUID(), creator.getGameProfile().getName());
        groups.put(key, group);
        setDirty();
        return group;
    }

    public PartyGroup importTavernGroup(
            String name,
            String tavernGroupId,
            String tavernChatId,
            Collection<String> members,
            Collection<String> muted,
            Map<String, String> knownNames,
            int autoDelay,
            boolean allowSelf
    ) {
        String cleanName = stripQuotes(name == null ? "" : name.trim());
        String key = PartyGroup.normalizeKey(cleanName);
        if (cleanName.isEmpty()) return null;
        PartyGroup existing = groups.get(key);
        if (existing != null) return existing;

        PartyGroup g = new PartyGroup(cleanName, tavernChatId);
        g.setTavernGroupId(tavernGroupId);
        g.setAutoDelaySeconds(autoDelay);
        g.setAllowSelfResponses(allowSelf);
        g.syncMembersFromTavern(members, muted, knownNames);
        groups.put(key, g);
        setDirty();
        return g;
    }

    public boolean joinGroup(ServerPlayer player, PartyGroup group)
    {
        if (player == null || group == null) return false;
        if (getPlayerGroup(player.getUUID()) != null) return false;
        if (group.hasPlayer()) return false;
        group.setActivePlayer(player.getUUID(), player.getGameProfile().getName());
        setDirty();
        return true;
    }

    public boolean leaveGroup(ServerPlayer player)
    {
        PartyGroup g = getPlayerGroup(player.getUUID());
        if (g == null) return false;
        g.setActivePlayer(null, "");
        setDirty();
        return true;
    }

    public PartyGroup removeGroup(String name)
    {
        PartyGroup removed = groups.remove(PartyGroup.normalizeKey(stripQuotes(name == null ? "" : name.trim())));
        if (removed != null) {
            removed.setAutoMode(false, false, 0L);
            setDirty();
        }
        return removed;
    }

    public void markDirty()
    {
        setDirty();
    }

    public static String stripQuotes(String s)
    {
        if (s == null) return "";
        String t = s.trim();
        if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            return t.substring(1, t.length() - 1).trim();
        }
        return t;
    }

    public static String buildGroupChatFileName(MinecraftServer srv, String groupName)
    {
        String world = "";
        String worldId = "";
        if (srv != null) {
            var root = srv.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
            if (root != null) world = root.toString();
            if (world.isBlank() || world.equals(".")) {
                world = srv.getWorldData().getLevelName();
            }
            worldId = Graveyard.get(srv).worldId();
        }
        String cleanWorld = sanitizeFilePart(world, "World", 45);
        String cleanGroup = sanitizeFilePart(groupName, "Group", 45);
        String worldPart = worldId.isBlank() ? cleanWorld : cleanWorld + " (" + worldId + ")";
        return "MC Group - " + worldPart + " - " + cleanGroup;
    }

    public static boolean belongsToOtherWorld(MinecraftServer srv, String chatId)
    {
        if (chatId == null || !chatId.startsWith("MC Group - ")) return false;
        String myWorldId = srv == null ? "" : Graveyard.get(srv).worldId();
        if (myWorldId.isBlank()) return false;
        return !chatId.contains("(" + myWorldId + ")");
    }

    private static String sanitizeFilePart(String s, String fallback, int maxLen)
    {
        if (s == null) return fallback;
        String c = s.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_")
                .replaceAll("\\s+", " ")
                .trim();
        while (c.endsWith(".")) c = c.substring(0, c.length() - 1).trim();
        if (c.isEmpty()) return fallback;
        return c.length() > maxLen ? c.substring(0, maxLen).trim() : c;
    }
}

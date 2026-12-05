package com.murong.stcraft.tavern;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.murong.stcraft.Config;
import com.murong.stcraft.Tuning;
import com.murong.stcraft.entity.CompanionEntity;
import com.murong.stcraft.network.*;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import java.util.regex.Pattern;

public final class ChatService
{
    private ChatService() {}

    private static final Pattern STOP = Pattern.compile("(?iu)(?<!\\p{L})(стой|стоять|останься|оставайся|жди|подожди|ждать|stay|stop|wait)(?!\\p{L})");
    private static final Pattern RELEASE = Pattern.compile("(?iu)(?<!\\p{L})(свободен|свободна|гуляй|иди гулять|можешь гулять|you are free|you're free)(?!\\p{L})");
    private static final Pattern GIVE_TAIL = Pattern.compile("(?iu)^(\\d+|all|\\*)$");

    private record Ctx(TavernCharacter ch, TavernClient.Settings st) {}

    private static CompletableFuture<Ctx> load(String avatar)
    {
        TavernClient t = TavernCommands.CLIENT;
        return t.getSettings().thenCompose(st -> t.getCharacter(avatar).thenApply(ch -> new Ctx(ch, st)));
    }

    private static void note(ServerPlayer sp, CompanionEntity c, ChatLine line)
    {
        c.addHistory(sp.getUUID(), line);
        tell(sp, c, line);
    }

    public static void open(ServerPlayer sp, CompanionEntity c)
    {
        UUID id = sp.getUUID();
        String sel = PersonaService.selected(sp);
        String nick = sp.getGameProfile().getName();
        load(c.getAvatar()).whenComplete((ctx, err) -> sp.getServer().execute(() -> {
            Persona pe = err == null ? PersonaService.pick(ctx.st(), sel, nick) : new Persona("", nick, "");
            if (err == null && c.history(id).isEmpty() && !ctx.ch().firstMes().isBlank())
            {
                c.addHistory(id, new ChatLine(ChatLine.COMPANION,
                        mac(ctx.ch().firstMes(), ctx.ch().name(), pe.name())));
            }
            PacketDistributor.sendToPlayer(sp, new OpenChatPayload(c.getId(), c.getName().getString(), pe.name(), List.copyOf(c.history(id))));
            if (err != null) tell(sp, c, errorLine(err));
        }));
    }

    private static void reject(ServerPlayer sp, int entityId, String key)
    {
        PacketDistributor.sendToPlayer(sp, new ChatReplyPayload(entityId, new ChatLine(ChatLine.ERROR, key)));
    }

    public static void handleSend(ChatSendPayload p, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer sp)) return;
            String text = p.text().trim();
            if (text.isEmpty() || text.length() > Tuning.CHAT_INPUT_MAX) return;
            if (!(sp.level().getEntity(p.entityId()) instanceof CompanionEntity c)
                    || c.distanceToSqr(sp) > Tuning.CHAT_RANGE * Tuning.CHAT_RANGE) {
                reject(sp, p.entityId(), "stcraft.chat.too_far");
                return;
            }
            if (c.isBusy()) {
                reject(sp, p.entityId(), "stcraft.chat.busy");
                return;
            }

            UUID id = sp.getUUID();
            String sel = PersonaService.selected(sp);
            String nick = sp.getGameProfile().getName();
            boolean stream = Config.STREAMING.get();

            ChatLine mine = new ChatLine(ChatLine.PLAYER, text);
            c.addHistory(id, mine);
            c.setBusy(true);

            if (!c.isStaying() && STOP.matcher(text).find())
            {
                c.stay();
                note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_staying",
                        List.of(c.getName().getString())));
            }
            else if (!c.isFree() && RELEASE.matcher(text).find())
            {
                c.release();
                note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_free",
                        List.of(c.getName().getString())));
            }
            int mode = c.getMode();

            String gear = c.describeGear();
            String world = c.describeWorld();
            String seen = c.describePlayer(sp);
            List<ChatLine> snapshot = List.copyOf(c.history(id));

            StringBuffer raw = new StringBuffer();
            MarkerFilter live = new MarkerFilter();
            Consumer<String> onDelta = stream ? d -> {
                raw.append(d);
                String safe = live.accept(d);
                if (!safe.isEmpty()) {
                    sp.getServer().execute(() ->
                            PacketDistributor.sendToPlayer(sp, new ChatDeltaPayload(c.getId(), safe)));
                }
            } : null;

            load(c.getAvatar())
                    .thenCompose(x -> {
                        Persona pe = PersonaService.pick(x.st(), sel, nick);
                        return TavernCommands.CLIENT.generate(
                                buildMessages(x.ch(), x.st(), pe, snapshot, mode, gear, world, seen),
                                x.ch().name(), pe.name(), x.st(), stream, onDelta);
                    })
                    .whenComplete((reply, err) -> sp.getServer().execute(() -> {
                        c.setBusy(false);
                        MarkerFilter f = new MarkerFilter();
                        String out = ((f.accept(err == null ? reply : raw.toString())) + f.finish()).trim();
                        com.murong.stcraft.STCraft.LOGGER.info("Reply raw: {}", err == null ? reply : raw.toString());
                        if (!out.isEmpty())
                        {
                            c.addHistory(id, new ChatLine(ChatLine.COMPANION, out));
                            tell(sp, c, new ChatLine(ChatLine.COMPANION, out));
                        }
                        else
                        {
                            c.history(id).removeIf(x -> x == mine);
                        }
                        if (err != null) tell(sp, c, errorLine(err));
                        else if (out.isEmpty() && f.marker() == null) {
                            tell(sp, c, new ChatLine(ChatLine.ERROR, "stcraft.chat.empty_reply"));
                        }
                        for (String m : f.markers()) applyMarker(sp, c, m);
                    }));
        });
    }

    public static void handleState(ChatStatePayload p, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer sp
                    && sp.level().getEntity(p.entityId()) instanceof CompanionEntity c
                    && c.distanceToSqr(sp) <= Tuning.CHAT_RANGE * Tuning.CHAT_RANGE) {
                c.setTalking(p.open());
            }
        });
    }

    private static void applyMarker(ServerPlayer sp, CompanionEntity c, String marker) {
        if (marker == null) return;
        List<String> name = List.of(c.getName().getString());
        if (marker.equals("[FOLLOW]")) {
            if (!(c.isFollowing() && sp.getUUID().equals(c.getFollowTarget()))) {
                c.follow(sp.getUUID());
                note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_following", name));
            }
        }
        else if (marker.equals("[STAY]"))
        {
            if (!c.isStaying()) {
                c.stay();
                note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_staying", name));
            }
        }
        else if (marker.equals("[FREE]"))
        {
            if (!c.isFree()) {
                c.release();
                note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_free", name));
            }
        }
        else if (marker.equals("[HOME]"))
        {
            c.setHome(c.blockPosition());
            note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.home_set", name));
        }
        else if (marker.regionMatches(true, 0, "[GIVE:", 0, 6))
        {
            giveFromMarker(sp, c, marker.substring(6, marker.length() - 1).trim());
        }
        else if (marker.equals("[GOHOME]"))
        {
            c.goHome();
            note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.going_home", name));
        }
    }

    /** [GIVE:id], [GIVE:id:N], [GIVE:id:all]. Без количества отдаётся всё, что есть. */
    private static void giveFromMarker(ServerPlayer sp, CompanionEntity c, String body)
    {
        int count = Integer.MAX_VALUE;
        int cut = body.lastIndexOf(':');
        if (cut > 0)
        {
            String tail = body.substring(cut + 1).trim();
            if (GIVE_TAIL.matcher(tail).matches())
            {
                body = body.substring(0, cut).trim();
                if (Character.isDigit(tail.charAt(0)))
                {
                    try { count = Integer.parseInt(tail); }
                    catch (NumberFormatException e) { count = Integer.MAX_VALUE; }
                }
            }
        }
        if (count <= 0) return;
        c.giveItem(sp, body, count);
    }

    private static ChatLine errorLine(Throwable t)
    {
        TavernException te = TavernException.of(t);
        return new ChatLine(ChatLine.ERROR, te.key(), te.args());
    }

    private static JsonArray buildMessages(TavernCharacter ch, TavernClient.Settings st, Persona pe, List<ChatLine> history, int mode, String gear, String world, String seen)
    {
        String user = pe.name();
        JsonArray arr = new JsonArray();
        arr.add(msg("system", mac(st.mainPrompt(), ch.name(), user)));

        StringBuilder card = new StringBuilder();
        if (!ch.description().isBlank()) card.append(ch.description()).append('\n');
        if (!ch.personality().isBlank()) card.append("{{char}}'s personality: ").append(ch.personality()).append('\n');
        if (!ch.scenario().isBlank()) card.append("Scenario: ").append(ch.scenario()).append('\n');
        if (!pe.description().isBlank()) card.append(pe.description()).append('\n');
        if (!card.isEmpty()) arr.add(msg("system", mac(card.toString().trim(), ch.name(), user)));

        arr.add(msg("system", mac(Tuning.CHAT_HINT, ch.name(), user)));
        String state = switch (mode) {
            case CompanionEntity.FOLLOW -> Tuning.STATE_FOLLOWING;
            case CompanionEntity.STAY -> Tuning.STATE_STAYING;
            default -> Tuning.STATE_FREE;
        };
        //arr.add(msg("system", mac(Tuning.MARKER_HINT + " " + state, ch.name(), user)));
        //arr.add(msg("system", mac(Tuning.MARKER_HINT + " " + state + " Your gear: " + gear + ".", ch.name(), user)));
        //arr.add(msg("system", mac(Tuning.MARKER_HINT + " " + state + " Your gear: " + gear + ". Surroundings: " + world + ". Mention the surroundings only when it is relevant.", ch.name(), user)));
        arr.add(msg("system", mac(Tuning.MARKER_HINT + " " + state + " Your gear: " + gear + ". Surroundings: " + world + ". " + seen + " Mention the surroundings and what {{user}} wears only when it is relevant.", ch.name(), user)));
        arr.add(msg("system", st.newChatPrompt()));

        List<ChatLine> talk = history.stream().filter(l -> l.role() == ChatLine.PLAYER || l.role() == ChatLine.COMPANION).toList();
        for (ChatLine l : talk.subList(Math.max(0, talk.size() - Tuning.PROMPT_HISTORY), talk.size()))
        {
            arr.add(msg(l.role() == ChatLine.PLAYER ? "user" : "assistant", l.text()));
        }
        return arr;
    }

    private static JsonObject msg(String role, String content) {
        JsonObject o = new JsonObject();
        o.addProperty("role", role);
        o.addProperty("content", content);
        return o;
    }

    private static String mac(String s, String ch, String user) {
        return s.replace("{{char}}", ch).replace("{{user}}", user);
    }

    private static void tell(ServerPlayer sp, CompanionEntity c, ChatLine line) {
        PacketDistributor.sendToPlayer(sp, new ChatReplyPayload(c.getId(), line));
    }
}
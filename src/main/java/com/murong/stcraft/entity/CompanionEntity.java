package com.murong.stcraft.entity;

import com.murong.stcraft.Tuning;
import com.murong.stcraft.network.AffinityPayload;
import com.murong.stcraft.network.ChatLine;
import net.neoforged.neoforge.network.PacketDistributor;
import com.murong.stcraft.tavern.ChatService;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.*;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.*;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ambient.Bat;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.ElderGuardian;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.piglin.PiglinBrute;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.common.Tags;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ThrownTrident;
import net.minecraft.world.item.*;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

import java.util.*;

import static com.murong.stcraft.Tuning.*;

public class CompanionEntity extends PathfinderMob
{
    public enum Style { MELEE, BOW, CROSSBOW, TRIDENT, THROWN }
    public static final int FREE = 0, STAY = 1, FOLLOW = 2;
    private static final EntityDataAccessor<String> AVATAR = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> SKIN = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);
    /** Название файла скина без .png: только для показа в настройках. */
    private static final EntityDataAccessor<String> SKIN_NAME = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Boolean> SLIM = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> CHILD = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> SHOOTING = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);

    private static final EntityDataAccessor<Integer> MODE = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Optional<UUID>> FOLLOW_UUID = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    private static final EntityDataAccessor<String> FOLLOW_NAME = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);
    public static final TicketType<ChunkPos> TICKET = TicketType.create("stcraft_companion", Comparator.comparingLong(ChunkPos::toLong), 40);
    private static final EntityDataAccessor<Boolean> INVULN = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> ATTACK_MOBS = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> RESPAWN = SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);

    public boolean isRespawnEnabled() { return entityData.get(RESPAWN); }
    public void setRespawnEnabled(boolean b) { entityData.set(RESPAWN, b); }

    public final SimpleContainer inventory = new SimpleContainer(27);
    private final LinkedHashSet<UUID> loot = new LinkedHashSet<>();

    public void markLoot(ItemEntity ie) {
        loot.add(ie.getUUID());
        while (loot.size() > 64) loot.remove(loot.iterator().next());
    }

    @Override
    protected void dropCustomDeathLoot(ServerLevel level, DamageSource source, boolean recentlyHit)
    {
        // вещи вернутся вместе с ним, если он возродится и включён keepInventory
        if (level.getGameRules().getBoolean(GameRules.RULE_KEEPINVENTORY) && isRespawnEnabled()) return;
        for (EquipmentSlot s : EquipmentSlot.values()) {
            ItemStack st = getItemBySlot(s);
            if (!st.isEmpty()) {
                spawnAtLocation(st.copy());
                setItemSlot(s, ItemStack.EMPTY);
            }
        }
        Containers.dropContents(level, blockPosition(), inventory);
        inventory.clearContent();
    }

    private BlockPos home = BlockPos.ZERO;
    private ResourceLocation homeDim;

    private BlockPos spot = BlockPos.ZERO;
    private ResourceLocation spotDim;
    private int goHomeTicks;

    private final Map<UUID, Integer> talkingPlayers = new HashMap<>();
    private int noSleepUntil;
    private BlockPos sleepTarget;

    // отношение к игрокам: своё для каждого
    private final Map<UUID, Integer> affinity = new HashMap<>();
    private final Map<UUID, Long> lastHit = new HashMap<>();
    private final Map<UUID, Long> grudge = new HashMap<>(); // с какого игрового времени отсчитывается остывание враждебности
    private final Set<UUID> aggro = new HashSet<>();         // на кого сейчас агрится при отношении <= AGGRO_THRESHOLD
    private final Map<UUID, int[]> daily = new HashMap<>(); // {день, прибавка за общение, за подарки}
    private static final String GIFT_FOR = "stcraftGiftFor", GIFT_COUNTED = "stcraftGiftCounted";

    public int getAffinity(UUID player) { return affinity.getOrDefault(player, AffinityRules.DEFAULT); }
    public Relation relation(UUID player) { return AffinityRules.relationOf(getAffinity(player)); }

    public void changeAffinity(ServerPlayer p, int delta) {
        UUID id = p.getUUID();
        int old = getAffinity(id);
        int now = AffinityRules.clamp(old + delta);
        if (delta < 0) {
            if (now < AffinityRules.FORGIVE_CEILING) grudge.put(id, level().getGameTime()); // новая обида: отсчёт заново
            if (now <= AffinityRules.AGGRO_THRESHOLD) aggro.add(id);
        }
        if (now > AffinityRules.AGGRO_THRESHOLD) {
            aggro.remove(id);
            if (getTarget() == p) setTarget(null);
        }
        if (now >= AffinityRules.FORGIVE_CEILING) grudge.remove(id);
        if (now == old) return;
        if (now == AffinityRules.DEFAULT) affinity.remove(id);
        else affinity.put(id, now);
        PacketDistributor.sendToPlayer(p, new AffinityPayload(getId(), now));
        if (AffinityRules.relationOf(now) == Relation.HOSTILE && isFollowing() && id.equals(getFollowTarget())) release();
    }

    public void setAffinity(ServerPlayer p, int value) {
        UUID id = p.getUUID();
        int old = getAffinity(id);
        int now = AffinityRules.clamp(value);
        if (now == old) return;
        if (now == AffinityRules.DEFAULT) affinity.remove(id);
        else affinity.put(id, now);
        if (now < AffinityRules.FORGIVE_CEILING) grudge.put(id, level().getGameTime());
        else grudge.remove(id);
        if (now <= AffinityRules.AGGRO_THRESHOLD) {
            aggro.add(id);
        } else {
            aggro.remove(id);
            if (getTarget() == p) setTarget(null);
        }
        PacketDistributor.sendToPlayer(p, new AffinityPayload(getId(), now));
        if (AffinityRules.relationOf(now) == Relation.HOSTILE && isFollowing() && id.equals(getFollowTarget())) release();
    }

    /** Прибавка за общение или подарок ограничена в день, чтобы отношение нельзя было накрутить. */
    private int[] dailyFor(UUID player) {
        int day = (int) (level().getGameTime() / AffinityRules.DAY_TICKS);
        int[] d = daily.computeIfAbsent(player, k -> new int[]{day, 0, 0, 0});
        if (d[0] != day || d.length < 4) {
            int[] fresh = new int[]{day, 0, 0, 0};
            daily.put(player, fresh);
            return fresh;
        }
        return d;
    }

    private void gain(ServerPlayer p, int amount, int slot, int limit) {
        int[] d = dailyFor(p.getUUID());
        int add = Math.min(amount, limit - d[slot]);
        if (add <= 0) return;
        d[slot] += add;
        changeAffinity(p, add);
    }

    /** Враждебность со временем спадает до неприязни (-6): +1 за каждые AffinityRules.FORGIVE_TICKS. */
    private void forgive() {
        if (!(level() instanceof ServerLevel sl)) return;
        long time = level().getGameTime();
        int stepTicks = AffinityRules.FORGIVE_TICKS;
        for (UUID id : List.copyOf(affinity.keySet())) {
            int value = getAffinity(id);
            if (value >= AffinityRules.FORGIVE_CEILING) {
                grudge.remove(id);
                aggro.remove(id);
                continue;
            }
            long since = grudge.computeIfAbsent(id, k -> time);
            int steps = (int) Math.min(AffinityRules.FORGIVE_CEILING - value, (time - since) / stepTicks);
            if (steps <= 0) continue;
            grudge.put(id, since + (long) steps * stepTicks);
            ServerPlayer p = sl.getServer().getPlayerList().getPlayer(id);
            if (p != null) changeAffinity(p, steps);
            else {
                int next = value + steps;
                affinity.put(id, next);
                if (next > AffinityRules.AGGRO_THRESHOLD) aggro.remove(id);
                if (next >= AffinityRules.FORGIVE_CEILING) grudge.remove(id);
            }
        }
    }

    /** Нападает ли он на этого игрока (только при отношении <= AGGRO_THRESHOLD, пока не разагрится). */
    public boolean isEnemy(LivingEntity e) {
        return e instanceof Player p && !p.isCreative() && !p.isSpectator()
                && getAffinity(p.getUUID()) <= AffinityRules.AGGRO_THRESHOLD && aggro.contains(p.getUUID());
    }

    /** После смерти игрока персонаж разагривается. */
    public void onPlayerDeath(ServerPlayer p) {
        aggro.remove(p.getUUID());
        if (getTarget() == p) setTarget(null);
    }

    private record CombatRecord(String label, boolean personalKill, long gameTime) {}

    private final Deque<CombatRecord> recentCombat = new ArrayDeque<>();
    private final Map<UUID, Long> engagedMobs = new HashMap<>();
    private String lastAttackerLabel = "";
    private long lastHurtByMobTime = -1L;

    public static String entityLabel(LivingEntity e) {
        if (e instanceof Player p) return "player " + p.getGameProfile().getName();
        ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
        String idName = key.getPath().replace('_', ' ');
        String localName = e.getType().getDescription().getString();
        String base = localName.equalsIgnoreCase(idName) ? idName : idName + " (" + localName + ")";
        if (e.hasCustomName() && e.getCustomName() != null) {
            return base + " \"" + e.getCustomName().getString() + "\"";
        }
        return base;
    }

    private void markEngaged(LivingEntity e) {
        if (e == null || e == this || level().isClientSide) return;
        engagedMobs.put(e.getUUID(), level().getGameTime());
        if (engagedMobs.size() > 32) pruneCombatMemory();
    }

    private void recordKill(LivingEntity victim, boolean personalKill) {
        if (victim == null || victim == this || level().isClientSide) return;
        engagedMobs.remove(victim.getUUID());
        recentCombat.addLast(new CombatRecord(entityLabel(victim), personalKill, level().getGameTime()));
        while (recentCombat.size() > MAX_COMBAT_RECORDS) recentCombat.removeFirst();
    }

    public boolean wasFighting(LivingEntity victim) {
        if (victim == null) return false;
        Long t = engagedMobs.get(victim.getUUID());
        return t != null && (level().getGameTime() - t) <= COMBAT_MEMORY_TICKS;
    }

    public void onAssistedKill(LivingEntity victim) {
        recordKill(victim, false);
    }

    private void pruneCombatMemory() {
        long now = level().getGameTime();
        while (!recentCombat.isEmpty() && now - recentCombat.peekFirst().gameTime() > COMBAT_MEMORY_TICKS) {
            recentCombat.removeFirst();
        }
        engagedMobs.entrySet().removeIf(e -> now - e.getValue() > COMBAT_MEMORY_TICKS);
        if (lastHurtByMobTime >= 0 && now - lastHurtByMobTime > COMBAT_MEMORY_TICKS) {
            lastHurtByMobTime = -1L;
            lastAttackerLabel = "";
        }
    }

    @Override
    public boolean doHurtTarget(Entity target) {
        boolean hit = super.doHurtTarget(target);
        if (hit && target instanceof LivingEntity le) markEngaged(le);
        return hit;
    }

    @Override
    public boolean killedEntity(ServerLevel level, LivingEntity victim) {
        if (victim instanceof ServerPlayer p) onPlayerDeath(p);
        recordKill(victim, true);
        return super.killedEntity(level, victim);
    }

    /**
     * Применяет изменение отношений по решению модели ([AFFINITY:±N] или [LIKE]/[DISLIKE]).
     * Обычные реплики (+1) ограничены небольшим дневным лимитом, крупные сюжетные сдвиги по лору (>= +2)
     * имеют отдельный дневной бюджет очков (до полной шкалы), а ухудшение отношений (< 0) не ограничено.
     * Возвращает фактически применённую разницу.
     */
    public int applyChatAffinity(ServerPlayer p, int rawDelta) {
        int delta = Mth.clamp(rawDelta, -AffinityRules.CHAT_MAX_SHIFT, AffinityRules.CHAT_MAX_SHIFT);
        if (delta == 0) return 0;
        int before = getAffinity(p.getUUID());
        if (delta < 0) {
            changeAffinity(p, delta);
        } else if (delta >= AffinityRules.LORE_SHIFT_MIN) {
            gain(p, delta, 3, AffinityRules.LORE_DAILY_POSITIVE_LIMIT);
        } else {
            gain(p, delta, 1, AffinityRules.CHAT_DAILY_LIMIT);
        }
        return getAffinity(p.getUUID()) - before;
    }

    public void chatReaction(ServerPlayer p, boolean good) {
        applyChatAffinity(p, good ? AffinityRules.CHAT_LIKE_GAIN : AffinityRules.CHAT_DISLIKE_PENALTY);
    }

    private void rewardGift(ItemEntity ie) {
        if (!isGiftForMe(ie) || ie.getPersistentData().getBoolean(GIFT_COUNTED)) return;
        if (!(ie.getOwner() instanceof ServerPlayer sp)) return;
        ie.getPersistentData().putBoolean(GIFT_COUNTED, true);
        int value = AffinityRules.giftPoints(ie.getItem());
        if (value > 0) gain(sp, value, 2, AffinityRules.GIFT_DAILY_LIMIT);
    }

    private boolean isGiftForMe(ItemEntity ie) {
        return ie.getPersistentData().hasUUID(GIFT_FOR) && ie.getPersistentData().getUUID(GIFT_FOR).equals(getUUID());
    }

    /** Игрок бросил вещь: если он смотрит на персонажа рядом, это подарок именно ему. */
    public static void markGift(Player player, ItemEntity item) {
        if (player.level().isClientSide) return;
        Vec3 look = player.getViewVector(1.0F).multiply(1, 0, 1).normalize();
        CompanionEntity best = null;
        double bestDot = 0.8; // примерно 37 градусов в каждую сторону
        for (CompanionEntity c : player.level().getEntitiesOfClass(CompanionEntity.class,
                player.getBoundingBox().inflate(GIFT_ADDRESS_RANGE))) {
            if (c.distanceToSqr(player) > GIFT_ADDRESS_RANGE * GIFT_ADDRESS_RANGE || !player.hasLineOfSight(c)) continue;
            double dot = look.dot(c.position().subtract(player.position()).multiply(1, 0, 1).normalize());
            if (dot > bestDot) { bestDot = dot; best = c; }
        }
        if (best != null) item.getPersistentData().putUUID(GIFT_FOR, best.getUUID());
    }

    public BlockPos getSpot() { return spot; }
    public BlockPos getSleepTarget() { return sleepTarget; }
    public void setSleepTarget(BlockPos pos) { sleepTarget = pos; }
    public boolean mayTrySleep() { return tickCount >= noSleepUntil; }

    /** Разбудить и некоторое время не укладываться снова. */
    public void wake() {
        if (isSleeping()) {
            stopSleeping();
            noSleepUntil = tickCount + 600;
        }
    }
    private int otherLevelChecks;
    private int hurtCooldown;

    public String getSkinSource() { return entityData.get(SKIN); }
    public void setSkinSource(String s) { entityData.set(SKIN, s); }
    public String getSkinName() { return entityData.get(SKIN_NAME); }
    public void setSkinName(String s) { entityData.set(SKIN_NAME, s); }
    public boolean isSlim() { return entityData.get(SLIM); }
    public void setSlim(boolean slim) { entityData.set(SLIM, slim); }
    public void setChild(boolean child) { entityData.set(CHILD, child); }

    @Override
    public boolean isBaby() { return entityData.get(CHILD); }

    public int getMode() { return entityData.get(MODE); }
    public boolean isFollowing() { return getMode() == FOLLOW; }
    public boolean isStaying() { return getMode() == STAY; }
    public boolean isFree() { return getMode() == FREE; }
    public UUID getFollowTarget() { return entityData.get(FOLLOW_UUID).orElse(null); }
    public String getFollowName() { return entityData.get(FOLLOW_NAME); }

    /** Следует ли персонаж сейчас за другим игроком (не за указанным). */
    public boolean isFollowingOther(Player p) {
        return p != null && isFollowingOther(p.getUUID());
    }

    public boolean isFollowingOther(UUID playerId) {
        UUID ft = getFollowTarget();
        return isFollowing() && ft != null && !ft.equals(playerId);
    }

    /** Может ли этот игрок менять режим передвижения персонажа ([FOLLOW], [STAY], [FREE], [GOHOME]). */
    public boolean canControlMovement(ServerPlayer sp) {
        return !isFollowingOther(sp);
    }

    /** Определяет имя игрока, которого сейчас сопровождает персонаж (для UI и системного промпта). */
    public String resolveFollowName(MinecraftServer server) {
        String current = getFollowName();
        if (!current.isBlank()) return current;
        UUID ft = getFollowTarget();
        if (ft == null) return "";
        if (server != null) {
            ServerPlayer online = server.getPlayerList().getPlayer(ft);
            if (online != null) {
                String n = online.getGameProfile().getName();
                entityData.set(FOLLOW_NAME, n);
                return n;
            }
            if (server.getProfileCache() != null) {
                var gp = server.getProfileCache().get(ft);
                if (gp.isPresent() && gp.get().getName() != null && !gp.get().getName().isBlank()) {
                    String n = gp.get().getName();
                    entityData.set(FOLLOW_NAME, n);
                    return n;
                }
            }
        }
        return "another player";
    }

    public boolean isFriendlyInvulnerable() { return entityData.get(INVULN); }
    public void setFriendlyInvulnerable(boolean b) { entityData.set(INVULN, b); }

    public boolean isAttackingMobs() { return entityData.get(ATTACK_MOBS); }
    public void setAttackMobs(boolean b) { entityData.set(ATTACK_MOBS, b); }

    public boolean isShooting() { return entityData.get(SHOOTING); }
    public void setShooting(boolean b) { entityData.set(SHOOTING, b); }

    public boolean isInSpotLevel()
    {
        return spotDim == null || spotDim.equals(level().dimension().location());
    }

    /** По просьбе игрока: через 3 секунды телепортируется домой. */
    public void goHome()
    {
        wake();
        entityData.set(FOLLOW_UUID, Optional.empty());
        entityData.set(FOLLOW_NAME, "");
        entityData.set(MODE, FREE);
        goHomeTicks = 60;
        updateRestriction();
    }

    public void follow(ServerPlayer player)
    {
        follow(player.getUUID(), player.getGameProfile().getName());
    }

    public void follow(UUID player)
    {
        Player p = level().getPlayerByUUID(player);
        follow(player, p != null ? p.getGameProfile().getName() : "");
    }

    public void follow(UUID player, String playerName)
    {
        wake();
        entityData.set(FOLLOW_UUID, Optional.ofNullable(player));
        entityData.set(FOLLOW_NAME, playerName == null ? "" : playerName);
        entityData.set(MODE, player != null ? FOLLOW : FREE);
        goHomeTicks = 0;
        setTarget(null);
        updateRestriction();
    }

    public void stay()
    {
        wake();
        entityData.set(FOLLOW_UUID, Optional.empty());
        entityData.set(FOLLOW_NAME, "");
        entityData.set(MODE, STAY);
        goHomeTicks = 0;
        spot = blockPosition();
        spotDim = level().dimension().location();
        setTarget(null);
        getNavigation().stop();
        updateRestriction();
    }

    public void release() {
        wake();
        entityData.set(FOLLOW_UUID, Optional.empty());
        entityData.set(FOLLOW_NAME, "");
        entityData.set(MODE, FREE);
        goHomeTicks = 0;
        spot = blockPosition();
        spotDim = level().dimension().location();
        updateRestriction();
    }

    /** Должен ли персонаж сейчас стоять на месте ради открытого диалога (посторонний игрок не может заморозить движение за лидером). */
    public boolean isTalking() {
        if (talkingPlayers.isEmpty()) return false;
        if (!isFollowing()) return true;
        UUID ft = getFollowTarget();
        if (ft != null && talkingPlayers.containsKey(ft)) return true;
        Player leader = followPlayer();
        return leader == null || distanceToSqr(leader) <= FOLLOW_START * FOLLOW_START;
    }

    /** На кого смотреть во время открытого окна чата. */
    public Player talkingPlayer() {
        if (talkingPlayers.isEmpty()) return null;
        UUID ft = getFollowTarget();
        if (ft != null && talkingPlayers.containsKey(ft)) {
            Player leader = level().getPlayerByUUID(ft);
            if (leader != null && distanceToSqr(leader) <= 256.0) return leader;
        }
        Player best = null;
        double bestDist = 256.0;
        for (UUID id : talkingPlayers.keySet()) {
            Player p = level().getPlayerByUUID(id);
            if (p == null) continue;
            double d = distanceToSqr(p);
            if (d <= bestDist) {
                bestDist = d;
                best = p;
            }
        }
        return best;
    }

    public void setTalking(UUID player, boolean open) {
        if (player == null) return;
        if (open) {
            if (!isFollowingOther(player)) wake();
            talkingPlayers.put(player, 60);
        } else {
            talkingPlayers.remove(player);
        }
    }

    public CompanionEntity(EntityType<? extends CompanionEntity> type, Level level)
    {
        super(type, level);
        ((GroundPathNavigation) getNavigation()).setCanOpenDoors(true);
        getNavigation().setCanFloat(true);
        setPathfindingMalus(PathType.LAVA, -1.0F);          // лава непроходима
        setPathfindingMalus(PathType.DAMAGE_FIRE, -1.0F);   // огонь, костёр
        setPathfindingMalus(PathType.DANGER_FIRE, 16.0F);   // рядом с огнём
        setPathfindingMalus(PathType.DAMAGE_OTHER, 16.0F);  // кактус, ягодные кусты
    }

    public static AttributeSupplier.Builder createAttributes()
    {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0)
                .add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.ATTACK_DAMAGE, 1.0)
                .add(Attributes.FOLLOW_RANGE, 32.0);
    }

    @Override
    protected void registerGoals() {
        CompanionGoals.OpenPassages passages = new CompanionGoals.OpenPassages(this);
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(0, new CompanionGoals.Escape(this, 1.4));
        goalSelector.addGoal(1, new CompanionGoals.Ranged(this));
        goalSelector.addGoal(1, new CompanionGoals.Climb(this, passages));
        goalSelector.addGoal(2, new CompanionGoals.Melee(this));
        goalSelector.addGoal(3, new CompanionGoals.Talk(this));
        goalSelector.addGoal(4, passages);
        goalSelector.addGoal(4, new CompanionGoals.Fetch(this));
        goalSelector.addGoal(5, new CompanionGoals.Sleep(this));
        goalSelector.addGoal(6, new CompanionGoals.Follow(this));
        goalSelector.addGoal(7, new OpenDoorGoal(this, true));
        goalSelector.addGoal(8, new CompanionGoals.ReturnHome(this, 1.0));
        goalSelector.addGoal(9, new CompanionGoals.Stroll(this, 0.8));
        goalSelector.addGoal(10, new LookAtPlayerGoal(this, Player.class, 8.0F));
        goalSelector.addGoal(11, new RandomLookAroundGoal(this));

        targetSelector.addGoal(1, new HurtByTargetGoal(this, Player.class, CompanionEntity.class));
        targetSelector.addGoal(2, new CompanionGoals.DefendFriends(this));
        targetSelector.addGoal(3, new CompanionGoals.AttackHostiles(this));
        targetSelector.addGoal(4, new CompanionGoals.AttackEnemies(this));
    }

    private final Map<UUID, String> chatFiles = new HashMap<>();
    private final Map<UUID, List<ChatLine>> legacyHistories = new HashMap<>();
    private boolean busy;

    public String getOrCreateChatFile(ServerPlayer sp) {
        return chatFiles.computeIfAbsent(sp.getUUID(), k -> buildChatFileName(sp));
    }

    public List<ChatLine> peekLegacyHistory(UUID player) {
        List<ChatLine> h = legacyHistories.get(player);
        return h == null || h.isEmpty() ? List.of() : List.copyOf(h);
    }

    public void clearLegacyHistory(UUID player) {
        legacyHistories.remove(player);
    }

    private static String buildChatFileName(ServerPlayer sp) {
        String world = "";
        String worldId = "";
        MinecraftServer srv = sp.server;
        if (srv != null) {
            var root = srv.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
            if (root != null) world = root.toString();
            if (world.isBlank() || world.equals(".")) {
                world = srv.getWorldData().getLevelName();
            }
            worldId = Graveyard.get(srv).worldId();
        }
        String cleanWorld = sanitizeFilePart(world, "World", 50);
        String cleanPlayer = sanitizeFilePart(sp.getGameProfile().getName(), sp.getStringUUID(), 40);
        String worldPart = worldId.isBlank() ? cleanWorld : cleanWorld + " (" + worldId + ")";
        return "MC - " + worldPart + " - " + cleanPlayer;
    }

    private static String sanitizeFilePart(String s, String fallback, int maxLen) {
        if (s == null) return fallback;
        String c = s.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_")
                .replaceAll("\\s+", " ")
                .trim();
        while (c.endsWith(".")) c = c.substring(0, c.length() - 1).trim();
        if (c.isEmpty()) return fallback;
        return c.length() > maxLen ? c.substring(0, maxLen).trim() : c;
    }

    public boolean isBusy() { return busy; }
    public void setBusy(boolean b) { busy = b; }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(AVATAR, "");
        builder.define(SKIN, "");
        builder.define(SKIN_NAME, "");
        builder.define(SLIM, false);
        builder.define(CHILD, false);
        builder.define(MODE, FREE);
        builder.define(FOLLOW_UUID, Optional.empty());
        builder.define(FOLLOW_NAME, "");
        builder.define(INVULN, false);
        builder.define(ATTACK_MOBS, false);
        builder.define(RESPAWN, false);
        builder.define(SHOOTING, false);
    }

    public String getAvatar() { return entityData.get(AVATAR); }
    public BlockPos getHome() { return home; }

    public void bind(String avatar, String name)
    {
        entityData.set(AVATAR, avatar);
        setCustomName(Component.literal(name));
        setCustomNameVisible(true);
        setPersistenceRequired();
        home = blockPosition();
        homeDim = level().dimension().location();
        spot = home;
        spotDim = homeDim;
    }

    @Override
    public boolean removeWhenFarAway(double distance)
    {
        return false;
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag)
    {
        super.addAdditionalSaveData(tag);
        tag.putString("Avatar", getAvatar());
        tag.putLong("Home", home.asLong());
        if (homeDim != null) tag.putString("homeDim", homeDim.toString());
        tag.putLong("Spot", spot.asLong());
        if (spotDim != null) tag.putString("SpotDim", spotDim.toString());
        tag.putString("Skin", getSkinSource());
        tag.putString("SkinName", getSkinName());
        tag.putBoolean("Slim", isSlim());
        tag.putBoolean("Child", isBaby());
        tag.putInt("Mode", getMode());
        tag.putBoolean("Invuln", isFriendlyInvulnerable());
        tag.putBoolean("AttackMobs", isAttackingMobs());
        tag.putBoolean("Respawn", isRespawnEnabled());
        if (homeDim != null) tag.putString("HomeDim", homeDim.toString());
        UUID ft = getFollowTarget();
        if (ft != null) {
            tag.putUUID("Follow", ft);
            if (!getFollowName().isBlank()) tag.putString("FollowName", getFollowName());
        }

        CompoundTag files = new CompoundTag();
        chatFiles.forEach((id, name) -> {
            if (name != null && !name.isBlank()) files.putString(id.toString(), name);
        });
        tag.put("ChatFiles", files);

        if (!legacyHistories.isEmpty())
        {
            CompoundTag chats = new CompoundTag();
            for (var e : legacyHistories.entrySet())
            {
                ListTag list = new ListTag();
                for (ChatLine l : e.getValue())
                {
                    CompoundTag t = new CompoundTag();
                    t.putInt("r", l.role());
                    t.putString("t", l.text());

                    if (!l.args().isEmpty())
                    {
                        ListTag a = new ListTag();
                        for (String s : l.args()) a.add(StringTag.valueOf(s));
                        t.put("a", a);
                    }
                    list.add(t);
                }
                chats.put(e.getKey().toString(), list);
            }
            tag.put("Chats", chats);
        }

        CompoundTag relations = new CompoundTag();
        affinity.forEach((id, v) -> relations.putInt(id.toString(), v));
        tag.put("Affinity", relations);

        CompoundTag grudges = new CompoundTag();
        grudge.forEach((id, v) -> grudges.putLong(id.toString(), v));
        tag.put("Grudge", grudges);

        ListTag aggroTag = new ListTag();
        for (UUID id : aggro) aggroTag.add(StringTag.valueOf(id.toString()));
        tag.put("Aggro", aggroTag);

        CompoundTag inv = new CompoundTag();
        ContainerHelper.saveAllItems(inv, inventory.getItems(), registryAccess());
        tag.put("Inventory", inv);

        if (!level().isClientSide && level().getServer() != null && !getAvatar().isEmpty() && !isDeadOrDying()) {
            Graveyard.get(level().getServer()).register(getAvatar(), getUUID(),
                    level().dimension().location().toString(), blockPosition());
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag)
    {
        super.readAdditionalSaveData(tag);
        entityData.set(AVATAR, tag.getString("Avatar"));
        home = BlockPos.of(tag.getLong("Home"));
        homeDim = tag.contains("homeDim") ? ResourceLocation.parse(tag.getString("homeDim")) : homeDim;
        spot = tag.contains("Spot") ? BlockPos.of(tag.getLong("Spot")) : home;
        spotDim = tag.contains("SpotDim") ? ResourceLocation.parse(tag.getString("SpotDim")) : homeDim;
        entityData.set(SKIN, tag.getString("Skin"));
        entityData.set(SKIN_NAME, tag.getString("SkinName"));
        entityData.set(SLIM, tag.getBoolean("Slim"));
        entityData.set(CHILD, tag.getBoolean("Child"));

        UUID loadedFollow = tag.hasUUID("Follow") ? tag.getUUID("Follow") : null;
        entityData.set(FOLLOW_UUID, Optional.ofNullable(loadedFollow));
        entityData.set(FOLLOW_NAME, loadedFollow != null ? tag.getString("FollowName") : "");
        entityData.set(MODE, tag.contains("Mode") ? tag.getInt("Mode") : (loadedFollow != null ? FOLLOW : FREE));
        entityData.set(INVULN, tag.getBoolean("Invuln"));
        entityData.set(ATTACK_MOBS, tag.getBoolean("AttackMobs"));
        entityData.set(RESPAWN, !tag.contains("Respawn") || tag.getBoolean("Respawn"));

        if (tag.contains("HomeDim")) homeDim = ResourceLocation.parse(tag.getString("HomeDim"));

        affinity.clear();
        CompoundTag relations = tag.getCompound("Affinity");
        for (String key : relations.getAllKeys()) affinity.put(UUID.fromString(key), relations.getInt(key));

        grudge.clear();
        CompoundTag grudges = tag.getCompound("Grudge");
        for (String key : grudges.getAllKeys()) grudge.put(UUID.fromString(key), grudges.getLong(key));

        aggro.clear();
        for (Tag t : tag.getList("Aggro", Tag.TAG_STRING)) aggro.add(UUID.fromString(t.getAsString()));

        chatFiles.clear();
        CompoundTag files = tag.getCompound("ChatFiles");
        for (String key : files.getAllKeys())
        {
            String name = files.getString(key);
            if (!name.isBlank()) chatFiles.put(UUID.fromString(key), name);
        }

        legacyHistories.clear();
        if (tag.contains("Chats", Tag.TAG_COMPOUND))
        {
            CompoundTag chats = tag.getCompound("Chats");
            for (String key : chats.getAllKeys())
            {
                List<ChatLine> h = new ArrayList<>();
                for (Tag t : chats.getList(key, Tag.TAG_COMPOUND))
                {
                    CompoundTag ct = (CompoundTag) t;
                    ListTag a = ct.getList("a", Tag.TAG_STRING);
                    List<String> args = new ArrayList<>();
                    for (int i = 0; i < a.size(); i++) args.add(a.getString(i));
                    h.add(new ChatLine(ct.getInt("r"), ct.getString("t"), args));
                }
                if (!h.isEmpty()) legacyHistories.put(UUID.fromString(key), h);
            }
        }

        ContainerHelper.loadAllItems(tag.getCompound("Inventory"), inventory.getItems(), registryAccess());
    }

    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (player.isShiftKeyDown() && !player.getItemInHand(hand).is(Items.NAME_TAG)) {
            if (!level().isClientSide && player instanceof ServerPlayer sp) {
                if (canOpenInventory(sp)) openInventory(sp);
                else sp.displayClientMessage(Component.translatable("stcraft.relation.refused", getName()), true);
            }
            return InteractionResult.sidedSuccess(level().isClientSide);
        }
        if (player.getItemInHand(hand).isEmpty()) {
            if (!level().isClientSide && player instanceof ServerPlayer sp) ChatService.open(sp, this);
            return InteractionResult.sidedSuccess(level().isClientSide);
        }
        return super.mobInteract(player, hand);
    }

    private void openInventory(ServerPlayer sp)
    {
        sp.openMenu(new SimpleMenuProvider((id, inv, p) -> new CompanionMenu(id, inv, this), getName()),
                buf -> buf.writeVarInt(getId()));
    }

    public void setHome(BlockPos pos) {
        home = pos;
        homeDim = level().dimension().location();
        spot = pos;
        spotDim = homeDim;
        updateRestriction();
    }

    public Player followPlayer() {
        UUID ft = getFollowTarget();
        return ft == null ? null : level().getPlayerByUUID(ft);
    }

    @Override
    public void aiStep() {
        updateSwingTime();
        super.aiStep();
    }

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide || getAvatar().isEmpty()) return;
        if (!talkingPlayers.isEmpty()) {
            talkingPlayers.entrySet().removeIf(e -> {
                int next = e.getValue() - 1;
                if (next <= 0) return true;
                e.setValue(next);
                return false;
            });
        }
        if (hurtCooldown > 0) hurtCooldown--;
        else if (tickCount % 40 == 0 && getHealth() < getMaxHealth()) heal(1.0F);
        if (tickCount % 20 == 0) updateRestriction();
        if (tickCount % 10 == 0) modeTick();
        if (tickCount % 100 == 0) {
            forgive();
            pruneCombatMemory();
        }
        if (tickCount % 5 == 0 && !isSleeping()) scanForGifts();
    }

    /** Идёт за игроком: гуляет только возле дома; следует: ограничение снято. */
    private void updateRestriction() {
        if (getMode() == FREE && isInSpotLevel() && getTarget() == null) {
            restrictTo(spot, HOME_RADIUS);
        } else if (hasRestriction()) {
            clearRestriction();
        }
    }

    @Override
    public void setTarget(LivingEntity target)
    {
        super.setTarget(target);
        if (target != null && hasRestriction()) clearRestriction(); // в бою радиус дома не действует
    }

    private void modeTick() {
        if (!(level() instanceof ServerLevel sl)) return;

        if (goHomeTicks > 0) { // отправлен домой по просьбе игрока
            goHomeTicks -= 10;
            if (goHomeTicks <= 0) teleportHome(sl);
            return;
        }

        LivingEntity tgt = getTarget();
        if (tgt != null) {
            if (isStaying() && distanceToSqr(tgt) > 36.0) {
                setTarget(null);
            } else if (isFollowing()) {
                Player fp = followPlayer();
                double leash = COMBAT_LEASH;
                if (fp != null && distanceToSqr(fp) > leash * leash) setTarget(null);
            } else if (isFree() && isInSpotLevel()) {
                double leash = COMBAT_LEASH;
                if (distanceToSqr(Vec3.atCenterOf(spot)) > leash * leash) setTarget(null);
            }
        }

        UUID ft = getFollowTarget();
        if (getMode() != FOLLOW || ft == null) return;
        ServerPlayer p = sl.getServer().getPlayerList().getPlayer(ft);
        if (p == null) return; // игрок не в сети
        String currentName = p.getGameProfile().getName();
        if (!currentName.equals(getFollowName())) entityData.set(FOLLOW_NAME, currentName);

        ChunkPos cp = chunkPosition();
        sl.getChunkSource().addRegionTicket(TICKET, cp, 3, cp);

        if (p.level() == level()) {
            otherLevelChecks = 0;
            double far = TELEPORT_DISTANCE;
            if (getTarget() != null) far = Math.max(far, COMBAT_LEASH + 4);
            if (distanceToSqr(p) > far * far) teleportNear(p);
        } else if (++otherLevelChecks >= 4) {
            teleportNear(p);
        }
    }

    private void teleportHome(ServerLevel sl)
    {
        ResourceKey<Level> key = homeDim == null ? sl.dimension() : ResourceKey.create(Registries.DIMENSION, homeDim);
        ServerLevel target = sl.getServer().getLevel(key);
        if (target == null) return;
        spot = home;                 // новая точка стоянки: дом (до телепорта, чтобы сохранилось в данных)
        spotDim = homeDim;
        setTarget(null);
        getNavigation().stop();
        if (isSleeping()) stopSleeping();
        target.getChunkAt(home);     // подгрузить чанк дома, если игрока там нет
        teleportTo(target, home.getX() + 0.5, home.getY(), home.getZ() + 0.5, Set.of(), getYRot(), getXRot());
    }

    public void teleportNear(ServerPlayer p) {
        ServerLevel target = p.serverLevel();
        getNavigation().stop();
        if (isSleeping()) stopSleeping();
        for (int i = 0; i < 12; i++) {
            double x = p.getX() + getRandom().nextIntBetweenInclusive(-3, 3);
            double y = p.getY() + getRandom().nextIntBetweenInclusive(-1, 1);
            double z = p.getZ() + getRandom().nextIntBetweenInclusive(-3, 3);
            if (canStandAt(target, x, y, z)) {
                teleportTo(target, x, y, z, Set.of(), getYRot(), getXRot());
                return;
            }
        }
        teleportTo(target, p.getX(), p.getY(), p.getZ(), Set.of(), getYRot(), getXRot());
    }

    private boolean canStandAt(ServerLevel lvl, double x, double y, double z) {
        BlockPos below = BlockPos.containing(x, y, z).below();
        if (!lvl.getBlockState(below).isFaceSturdy(lvl, below, Direction.UP)) return false;

        BlockPos pos = BlockPos.containing(x, y, z);
        if (!lvl.getFluidState(pos).isEmpty() || lvl.getBlockState(pos).is(BlockTags.FIRE)
                || lvl.getBlockState(below).is(Blocks.MAGMA_BLOCK)) return false;

        return lvl.noCollision(this, getDimensions(getPose()).makeBoundingBox(x, y, z));
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key)
    {
        if (CHILD.equals(key)) refreshDimensions();
        super.onSyncedDataUpdated(key);
    }

    public static boolean canEdit(Player p)
    {
        return p.isCreative() || p.hasPermissions(2);
    }

    public boolean canOpenInventory(Player p)
    {
        return canEdit(p) || relation(p.getUUID()) == Relation.FRIENDLY;
    }

    public static EquipmentSlot slotFor(ItemStack s)
    {
        if (s.isEmpty()) return null;

        if (s.is(Items.TOTEM_OF_UNDYING)) return EquipmentSlot.OFFHAND;

        EquipmentSlot es = s.getEquipmentSlot();      // NeoForge: предметы модов задают слот сами
        if (es == null) {
            Equipable eq = Equipable.get(s);          // ваниль: броня, вырезанная тыква, головы
            if (eq != null) es = eq.getEquipmentSlot();
        }

        if ((es == EquipmentSlot.HEAD || es == EquipmentSlot.CHEST || es == EquipmentSlot.LEGS || es == EquipmentSlot.FEET) && !s.is(Items.ELYTRA))
        {
            return es;
        }

        if (s.getItem() instanceof ShieldItem) return EquipmentSlot.OFFHAND;
        if (isWeapon(s)) return EquipmentSlot.MAINHAND;
        return null;
    }

    private static boolean isWeapon(ItemStack s)
    {
        if (s.getItem() instanceof ProjectileWeaponItem) return true;
        for (var e : s.getAttributeModifiers().modifiers())
        {
            if (e.attribute().is(Attributes.ATTACK_DAMAGE) && e.slot() == EquipmentSlotGroup.MAINHAND) return true;
        }
        return false;
    }

    /** Чего он хочет: брошенное игроком (экипировка или в инвентарь) и свой дроп (в инвентарь). */
    private boolean wants(ItemEntity ie) {
        if (ie.isRemoved() || ie.getItem().isEmpty()) return false;
        ItemStack s = ie.getItem();
        boolean thrown = ie.getOwner() instanceof Player;
        if (!thrown && !loot.contains(ie.getUUID())) return false;
        if (thrown && ie.getOwner() instanceof Player p && relation(p.getUUID()) == Relation.HOSTILE) return false;
        if (ie.getPersistentData().hasUUID(GIFT_FOR) && !isGiftForMe(ie)) return false; // подарок другому
        EquipmentSlot slot = thrown ? slotFor(s) : null;
        if (slot != null && ie.getOwner() instanceof Player giver && canEquipFrom(giver, slot)) {
            return closestToItem(ie);
        }
        return inventory.canAddItem(s) && closestToItem(ie);
    }

    /** Можно ли надеть брошенную игроком экипировку сразу на себя (чтобы посторонний не мог снять чужую броню подменой). */
    private boolean canEquipFrom(Player giver, EquipmentSlot slot) {
        if (giver == null || slot == null || relation(giver.getUUID()) == Relation.HOSTILE) return false;
        if (isFollowingOther(giver)) return false;
        if (getItemBySlot(slot).isEmpty()) return true;
        return canOpenInventory(giver);
    }

    private boolean closestToItem(ItemEntity ie) {
        double mine = distanceToSqr(ie);
        for (CompanionEntity o : level().getEntitiesOfClass(CompanionEntity.class, ie.getBoundingBox().inflate(8))) {
            if (o == this || o.isDeadOrDying()) continue;
            double d = o.distanceToSqr(ie);
            boolean canTake = !o.isStaying() || d < 2.25; // стоящий на месте берёт только то, что рядом
            if (canTake && d < mine) return false;
        }
        return true;
    }

    public ItemEntity findGift(double range)
    {
        ItemEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class,
                getBoundingBox().inflate(range * 2, 2, range * 2))) {
            // за подарком и своим дропом идёт, а просто брошенное берёт только совсем рядом
            double limit = ie.getOwner() instanceof Player && !isGiftForMe(ie) ? PICKUP_NEAR : range;
            double d = distanceToSqr(ie);
            if (d > limit * limit || !wants(ie)) continue;
            if (d < bestDist) { bestDist = d; best = ie; }
        }
        return best;
    }

    private void scanForGifts()
    {
        if (isDeadOrDying()) return;
        for (ItemEntity ie : level().getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(1.0, 0.5, 1.0))) {
            if (ie.hasPickUpDelay() || !wants(ie)) continue;
            EquipmentSlot slot = slotFor(ie.getItem());
            if (ie.getOwner() instanceof Player giver && slot != null && canEquipFrom(giver, slot)) {
                if (receive(ie, giver)) return;
            } else if (store(ie)) {
                return;
            }
        }
    }

    private boolean store(ItemEntity ie) {
        ItemStack stack = ie.getItem();
        int before = stack.getCount();
        ItemStack rest = inventory.addItem(stack.copy());
        if (rest.getCount() >= before) return false;
        rewardGift(ie);
        take(ie, before - rest.getCount());
        if (rest.isEmpty()) {
            ie.discard();
            loot.remove(ie.getUUID());
        } else {
            stack.setCount(rest.getCount());
        }
        return true;
    }

    private boolean receive(ItemEntity ie, Player giver) {
        ItemStack stack = ie.getItem();
        EquipmentSlot slot = slotFor(stack);
        if (slot == null) return false;

        ItemStack one = stack.copyWithCount(1);
        ItemStack old = getItemBySlot(slot).copy();
        rewardGift(ie);
        stack.shrink(1);
        if (stack.isEmpty()) ie.discard();

        setItemSlot(slot, one);
        setDropChance(slot, 1.0F); // при смерти выпадает всё, что дал игрок
        if (!old.isEmpty()) {
            dropToward(old, giver);
        }
        return true;
    }

    private void dropToward(ItemStack stack, Player to) {
        ItemEntity drop = new ItemEntity(level(), getX(), getEyeY() - 0.3, getZ(), stack);
        Vec3 dir = to.position().subtract(position());
        dir = dir.lengthSqr() < 1.0E-4 ? Vec3.ZERO : dir.normalize().scale(0.25);
        drop.setDeltaMovement(dir.x, 0.2, dir.z);
        drop.setPickUpDelay(20);
        level().addFreshEntity(drop);
    }

    /** Креатив и операторы: Shift+ПКМ пустой рукой. */
    private void takeAll(Player player) {
        boolean any = false;
        for (EquipmentSlot s : EquipmentSlot.values()) {
            ItemStack st = getItemBySlot(s);
            if (st.isEmpty()) continue;
            ItemStack out = st.copy();
            setItemSlot(s, ItemStack.EMPTY);
            if (!player.getInventory().add(out)) player.drop(out, false);
            any = true;
        }
        if (any) player.displayClientMessage(Component.translatable("stcraft.msg.took_all", getName()), true);
    }

    /**
     * Просьба из чата: [GIVE:id], [GIVE:id:N] или [GIVE:id:all].
     * Сначала отдаётся рюкзак, затем надетое. Если просят больше, чем есть, отдаётся всё, что есть.
     * Возвращает, сколько штук отдано.
     */
    public int giveItem(ServerPlayer to, String id, int count) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl == null || count <= 0) return 0;

        int left = count;
        int total = 0;
        ItemStack sample = ItemStack.EMPTY;

        for (int i = 0; i < inventory.getContainerSize() && left > 0; i++) {
            ItemStack st = inventory.getItem(i);
            if (st.isEmpty() || !BuiltInRegistries.ITEM.getKey(st.getItem()).equals(rl)) continue;
            ItemStack out = inventory.removeItem(i, Math.min(left, st.getCount()));
            if (out.isEmpty()) continue;
            if (sample.isEmpty()) sample = out.copyWithCount(1);
            left -= out.getCount();
            total += out.getCount();
            dropToward(out, to);
        }

        for (EquipmentSlot s : EquipmentSlot.values()) {
            if (left <= 0) break;
            ItemStack st = getItemBySlot(s);
            if (st.isEmpty() || !BuiltInRegistries.ITEM.getKey(st.getItem()).equals(rl)) continue;
            ItemStack out = st.copy();
            setItemSlot(s, ItemStack.EMPTY);
            if (sample.isEmpty()) sample = out.copyWithCount(1);
            left -= out.getCount();
            total += out.getCount();
            dropToward(out, to);
        }

        return total;
    }

    /** Просьба из чата: [GIVE:id]. */
    /*
    public boolean giveItem(ServerPlayer to, String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl == null) return false;
        for (EquipmentSlot s : EquipmentSlot.values()) {
            ItemStack st = getItemBySlot(s);
            if (!st.isEmpty() && BuiltInRegistries.ITEM.getKey(st.getItem()).equals(rl)) {
                ItemStack out = st.copy();
                setItemSlot(s, ItemStack.EMPTY);
                dropToward(out, to);
                to.displayClientMessage(Component.translatable("stcraft.msg.return", getName(), out.getHoverName()), false);
                return true;
            }
        }

        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack st = inventory.getItem(i);
            if (!st.isEmpty() && BuiltInRegistries.ITEM.getKey(st.getItem()).equals(rl)) {
                ItemStack out = st.copy();
                inventory.setItem(i, ItemStack.EMPTY);
                dropToward(out, to);
                to.displayClientMessage(Component.translatable("stcraft.msg.return", getName(), out.getHoverName()), false);
                return true;
            }
        }
        return false;
    }*/

    /** Что на нём и в руках, для запроса к модели.
    public String describeGear() {
        StringBuilder sb = new StringBuilder();
        for (EquipmentSlot s : EquipmentSlot.values()) {
            ItemStack st = getItemBySlot(s);
            if (st.isEmpty()) continue;
            String label = switch (s) {
                case HEAD -> "head";
                case CHEST -> "chest";
                case LEGS -> "legs";
                case FEET -> "feet";
                case MAINHAND -> "right hand";
                case OFFHAND -> "left hand";
                default -> s.getName();
            };
            sb.append(label).append(": ").append(BuiltInRegistries.ITEM.getKey(st.getItem()))
                    .append(" (").append(st.getHoverName().getString()).append("); ");
        }
        return sb.isEmpty() ? "nothing" : sb.toString().trim();
    }*/

    public String describeWorld() {
        BlockPos pos = blockPosition();
        Holder<Biome> biome = level().getBiome(pos);
        String biomeName = biome.unwrapKey()
                .map(k -> Component.translatable(
                        "biome." + k.location().getNamespace() + "." + k.location().getPath()).getString())
                .orElse("unknown");
        ResourceLocation dimId = level().dimension().location();
        String dim = switch (dimId.toString()) {
            case "minecraft:overworld" -> "the Overworld";
            case "minecraft:the_nether" -> "the Nether";
            case "minecraft:the_end" -> "the End";
            default -> dimId.toString();
        };
        StringBuilder sb = new StringBuilder(biomeName).append(" biome in ").append(dim);

        if (!level().dimensionType().hasFixedTime() /*&& this.level().canSeeSky(pos)*/)
        {
            long t = level().getDayTime() % 24000L;
            String part = t < 6000 ? "morning" : t < 12000 ? "afternoon"
                    : t < 13800 ? "evening" : t < 22200 ? "night" : "dawn";
            sb.append(", ").append(part);
        }
        if (level().dimension() == Level.OVERWORLD) {
            String weather = level().isThundering() ? "thunderstorm"
                    : level().isRaining() ? (biome.value().coldEnoughToSnow(pos) ? "snowing" : "raining")
                    : "clear weather";
            sb.append(", ").append(weather);
            if (!weather.equals("clear weather") && !level().canSeeSky(pos)) sb.append(" (you are under cover)");
        }
        return sb.toString();
    }

    public String describeGear() {
        StringBuilder worn = new StringBuilder();
        for (EquipmentSlot s : EquipmentSlot.values()) {
            ItemStack st = getItemBySlot(s);
            if (st.isEmpty()) continue;
            String label = switch (s) {
                case HEAD -> "head";
                case CHEST -> "chest";
                case LEGS -> "legs";
                case FEET -> "feet";
                case MAINHAND -> "right hand";
                case OFFHAND -> "left hand";
                default -> s.getName();
            };
            worn.append(label).append(": ").append(BuiltInRegistries.ITEM.getKey(st.getItem()))
                    .append(" (").append(st.getHoverName().getString()).append("); ");
        }

        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, String> names = new HashMap<>();
        for (ItemStack st : inventory.getItems()) {
            if (st.isEmpty()) continue;
            String id = BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
            counts.merge(id, st.getCount(), Integer::sum);
            names.putIfAbsent(id, st.getHoverName().getString());
        }
        StringBuilder carried = new StringBuilder();
        int shown = 0;
        for (var e : counts.entrySet()) {
            if (shown++ >= 20) { carried.append("and more; "); break; }
            carried.append(e.getKey()).append(" x").append(e.getValue())
                    .append(" (").append(names.get(e.getKey())).append("); ");
        }
        return "equipped: " + (worn.isEmpty() ? "nothing" : worn.toString().trim())
                + " carried: " + (carried.isEmpty() ? "nothing" : carried.toString().trim());
    }

    /** Состояние собственного здоровья персонажа для контекста модели. */
    public String describeHealth() {
        float hp = getHealth();
        float max = Math.max(1.0F, getMaxHealth());
        int maxInt = Math.max(1, Mth.ceil(max));
        if (hp >= max - 0.05F) {
            return maxInt + "/" + maxInt + " HP (full health)";
        }
        int curInt = hp <= 0.0F ? 0 : Math.max(1, Math.min(maxInt - 1, Mth.floor(hp + 0.05F)));
        String state;
        if (hp <= 6.0F) {
            state = "badly wounded";
        } else if (hp < max * 0.5F) {
            state = "wounded";
        } else {
            state = "lightly hurt";
        }
        return curInt + "/" + maxInt + " HP (" + state + ")";
    }

    /**
     * Визуальная оценка здоровья игрока: передаётся только если меньше половины ХП («выглядит раненым»),
     * а при <= 6 ХП — «тяжело ранен». Голод и точные цифры ХП не передаются.
     */
    public static String describePlayerHealthVisually(Player p) {
        if (p == null || p.isCreative() || p.isSpectator() || !p.isAlive()) return "";
        float hp = p.getHealth();
        float max = Math.max(1.0F, p.getMaxHealth());
        if (hp < max * 0.5F) {
            return hp <= 6.0F ? "{{user}} looks badly wounded." : "{{user}} looks wounded.";
        }
        return "";
    }

    /** Что он видит на игроке: надетое, что в руках, и заметные ранения. Только то, что заметно глазом. */
    public String describePlayer(Player p) {
        StringBuilder worn = new StringBuilder();
        for (EquipmentSlot s : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            ItemStack st = p.getItemBySlot(s);
            if (st.isEmpty()) continue;
            String label = switch (s) {
                case HEAD -> "head";
                case CHEST -> "chest";
                case LEGS -> "legs";
                default -> "feet";
            };
            worn.append(label).append(": ").append(seen(st)).append("; ");
        }

        StringBuilder hands = new StringBuilder();
        if (!p.getMainHandItem().isEmpty()) hands.append("main hand: ").append(seen(p.getMainHandItem())).append("; ");
        if (!p.getOffhandItem().isEmpty()) hands.append("off hand: ").append(seen(p.getOffhandItem())).append("; ");

        String healthNote = describePlayerHealthVisually(p);
        return "{{user}} wears: " + (worn.isEmpty() ? "no armor" : worn.toString().trim())
                + " {{user}} holds: " + (hands.isEmpty() ? "nothing (hands are empty)" : hands.toString().trim())
                + (healthNote.isEmpty() ? "" : " " + healthNote);
    }

    /** Информация о ближайших боссах, опасных мобах и других компаньонах поблизости. */
    public String describeNearby() {
        List<String> sections = new ArrayList<>(3);

        List<Mob> bosses = new ArrayList<>();
        List<Mob> threats = new ArrayList<>();
        double bossRangeSq = NEARBY_BOSS_RANGE * NEARBY_BOSS_RANGE;
        double threatRangeSq = NEARBY_THREAT_RANGE * NEARBY_THREAT_RANGE;

        for (Mob mob : level().getEntitiesOfClass(Mob.class,
                getBoundingBox().inflate(NEARBY_BOSS_RANGE, 48.0, NEARBY_BOSS_RANGE))) {
            if (mob == this || mob instanceof CompanionEntity || !mob.isAlive() || mob.isDeadOrDying()) continue;
            double d2 = distanceToSqr(mob);
            if (d2 > bossRangeSq) continue;

            if (isBossEntity(mob)) {
                boolean miniBoss = (mob instanceof Warden || mob instanceof ElderGuardian)
                        && !mob.getType().is(Tags.EntityTypes.BOSSES);
                double maxBossDist = miniBoss ? (hasLineOfSight(mob) ? 48.0 : 32.0) : NEARBY_BOSS_RANGE;
                if (d2 <= maxBossDist * maxBossDist) {
                    bosses.add(mob);
                }
                continue;
            }

            if (d2 > threatRangeSq) continue;
            LivingEntity mobTarget = resolveMobTarget(mob);
            if (mob instanceof OwnableEntity own && own.getOwnerUUID() != null && mobTarget != this) continue;

            boolean targetingAllies = mobTarget == this
                    || mobTarget instanceof Player
                    || mobTarget instanceof CompanionEntity;
            if (!isDangerousMob(mob, mobTarget, targetingAllies)) continue;

            boolean noticeable = targetingAllies
                    || hasLineOfSight(mob)
                    || (d2 <= 8.0 * 8.0 && Math.abs(mob.getY() - getY()) <= 3.0);
            if (noticeable) {
                threats.add(mob);
            }
        }

        if (!bosses.isEmpty()) {
            bosses.sort(Comparator.comparingDouble(this::distanceToSqr));
            List<String> bossLabels = new ArrayList<>(Math.min(bosses.size(), 4));
            for (int i = 0; i < Math.min(bosses.size(), 4); i++) {
                Mob b = bosses.get(i);
                int blocks = Math.max(1, (int) Math.round(Math.sqrt(distanceToSqr(b))));
                bossLabels.add(entityLabel(b) + " (" + blocks + (blocks == 1 ? " block away)" : " blocks away)"));
            }
            sections.add("Nearby bosses: " + String.join(", ", bossLabels) + ".");
        }

        if (!threats.isEmpty()) {
            threats.sort(Comparator.comparingDouble(this::distanceToSqr));
            Map<String, Integer> counts = new LinkedHashMap<>();
            boolean moreTypes = false;
            for (Mob t : threats) {
                String lbl = entityLabel(t);
                if (!counts.containsKey(lbl) && counts.size() >= 6) {
                    moreTypes = true;
                    continue;
                }
                counts.merge(lbl, 1, Integer::sum);
            }
            String formatted = formatMobCounts(counts) + (moreTypes ? ", and more" : "");
            sections.add("Nearby dangerous mobs: " + formatted + ".");
        }

        double compRange = Math.max(NEARBY_COMPANION_RANGE, Tuning.chatRange());
        double compRangeSq = compRange * compRange;
        List<CompanionEntity> companions = new ArrayList<>();
        for (CompanionEntity other : level().getEntitiesOfClass(CompanionEntity.class,
                getBoundingBox().inflate(compRange))) {
            if (other == this || !other.isAlive() || other.isDeadOrDying() || other.getAvatar().isEmpty()) continue;
            if (distanceToSqr(other) <= compRangeSq) {
                companions.add(other);
            }
        }
        if (!companions.isEmpty()) {
            companions.sort(Comparator.comparingDouble(this::distanceToSqr));
            List<String> compEntries = new ArrayList<>(Math.min(companions.size(), 8) + 1);
            int limit = Math.min(companions.size(), 8);
            for (int i = 0; i < limit; i++) {
                CompanionEntity other = companions.get(i);
                int blocks = Math.max(1, (int) Math.round(Math.sqrt(distanceToSqr(other))));
                List<String> details = new ArrayList<>(3);
                details.add(blocks + (blocks == 1 ? " block away" : " blocks away"));
                if (other.isSleeping()) {
                    details.add("sleeping");
                } else if (other.getTarget() != null && other.getTarget().isAlive()) {
                    details.add("fighting " + entityLabel(other.getTarget()));
                }
                float ohp = other.getHealth();
                float omax = Math.max(1.0F, other.getMaxHealth());
                if (ohp < omax * 0.5F) {
                    details.add(ohp <= 6.0F ? "badly wounded" : "wounded");
                }
                compEntries.add(other.getName().getString() + " (" + String.join(", ", details) + ")");
            }
            if (companions.size() > limit) {
                compEntries.add("and others");
            }
            sections.add("Other companions nearby: " + String.join(", ", compEntries) + ".");
        }

        return String.join(" ", sections);
    }

    public static boolean isBossEntity(LivingEntity e) {
        if (e == null) return false;
        if (e.getType().is(Tags.EntityTypes.BOSSES)) return true;
        if (e instanceof Warden || e instanceof ElderGuardian) return true;
        return e instanceof Enemy && e.getMaxHealth() >= 150.0F;
    }

    private static boolean isDangerousMob(Mob mob, LivingEntity mobTarget, boolean targetingAllies) {
        if (targetingAllies) return true;
        if (!(mob instanceof Enemy) || mob instanceof Bat) return false;
        if (mob instanceof NeutralMob neutral && !neutral.isAngry()) return false;
        if (mob instanceof AbstractPiglin && !(mob instanceof PiglinBrute) && mobTarget == null) return false;
        return true;
    }

    private static LivingEntity resolveMobTarget(Mob mob) {
        LivingEntity t = mob.getTarget();
        if (t != null) return t;
        if (mob.getBrain().hasMemoryValue(MemoryModuleType.ATTACK_TARGET)) {
            return mob.getBrain().getMemory(MemoryModuleType.ATTACK_TARGET).orElse(null);
        }
        return null;
    }

    /** Краткая сводка по текущему и недавнему бою (за последние 3 минуты), чтобы персонаж помнил недавние стычки. */
    public String describeCombat() {
        pruneCombatMemory();
        long now = level().getGameTime();
        List<String> parts = new ArrayList<>();

        LivingEntity tgt = getTarget();
        if (tgt != null && tgt.isAlive()) {
            parts.add("currently fighting " + entityLabel(tgt));
        }

        Map<String, Integer> personalKills = new LinkedHashMap<>();
        long newestKillAge = Long.MAX_VALUE;
        Map<String, Integer> assistedKills = new LinkedHashMap<>();
        long newestAssistAge = Long.MAX_VALUE;

        for (CombatRecord r : recentCombat) {
            long age = Math.max(0L, now - r.gameTime());
            if (r.personalKill()) {
                personalKills.merge(r.label(), 1, Integer::sum);
                if (age < newestKillAge) newestKillAge = age;
            } else {
                assistedKills.merge(r.label(), 1, Integer::sum);
                if (age < newestAssistAge) newestAssistAge = age;
            }
        }

        if (!personalKills.isEmpty()) {
            parts.add("you recently killed " + formatMobCounts(personalKills) + " (" + ageLabel(newestKillAge) + ")");
        }
        if (!assistedKills.isEmpty()) {
            parts.add("you recently fought and helped defeat " + formatMobCounts(assistedKills) + " (" + ageLabel(newestAssistAge) + ")");
        }
        if (lastHurtByMobTime >= 0 && !lastAttackerLabel.isEmpty()) {
            parts.add("recently attacked by " + lastAttackerLabel + " (" + ageLabel(now - lastHurtByMobTime) + ")");
        }

        if (parts.isEmpty()) return "";
        return "Recent combat: " + String.join("; ", parts) + ".";
    }

    private static String formatMobCounts(Map<String, Integer> counts) {
        List<String> items = new ArrayList<>(counts.size());
        for (var e : counts.entrySet()) {
            items.add(e.getValue() > 1 ? e.getValue() + "x " + e.getKey() : e.getKey());
        }
        return String.join(", ", items);
    }

    private static String ageLabel(long ticks) {
        long sec = Math.max(1L, ticks / 20L);
        if (sec < 15) return "just now";
        if (sec < 60) return sec + "s ago";
        return (sec / 60) + "m ago";
    }

    private static String seen(ItemStack st) {
        String s = BuiltInRegistries.ITEM.getKey(st.getItem()) + " (" + st.getItem().getDescription().getString() + ")";
        return st.isEnchanted() ? s + ", has an enchantment glint" : s;
    }

    public Style weaponStyle() {
        Item item = getMainHandItem().getItem();
        if (CompanionRanged.get(item) != null) return Style.THROWN;
        if (item instanceof BowItem) return Style.BOW;
        if (item instanceof CrossbowItem) return Style.CROSSBOW;
        if (item instanceof TridentItem) return Style.TRIDENT;
        return Style.MELEE;
    }

    /** Стрелять (true) или драться вплотную (false) с этой целью. */
    public boolean shouldShoot(LivingEntity target) {
        return switch (weaponStyle()) {
            case BOW, CROSSBOW -> true;
            case TRIDENT, THROWN -> distanceToSqr(target) > 25.0;
            default -> false;
        };
    }

    public int shootInterval() {
        CompanionRanged.Entry reg = CompanionRanged.get(getMainHandItem().getItem());
        if (reg != null) return reg.interval();
        return switch (weaponStyle()) {
            case BOW -> 20;
            case CROSSBOW -> 35;
            default -> 40;
        };
    }

    public void shoot(LivingEntity target) {
        markEngaged(target);
        ItemStack held = getMainHandItem();
        CompanionRanged.Entry reg = CompanionRanged.get(held.getItem());
        Style style = weaponStyle();

        Projectile proj;
        float speed;
        float gravity = 0.05F;
        SoundEvent sound = SoundEvents.ARROW_SHOOT;
        if (reg != null) {
            proj = reg.factory().create(level(), this, held.copy());
            speed = reg.speed();
            gravity = reg.gravity();
        } else if (style == Style.TRIDENT) {
            proj = new ThrownTrident(level(), this, held.copy());
            speed = 2.5F;
        } else {
            AbstractArrow arrow = EntityType.ARROW.create(level());
            if (arrow == null) return;
            arrow.setOwner(this);
            proj = arrow;
            speed = style == Style.CROSSBOW ? 3.15F : 2.5F;
            if (style == Style.CROSSBOW) sound = SoundEvents.CROSSBOW_SHOOT;
        }

        // упреждение по скорости цели и поправка на падение за время полёта
        double ox = getX(), oy = getEyeY() - 0.1, oz = getZ();
        double dx = target.getX() - ox;
        double dy = target.getY(0.5) - oy;
        double dz = target.getZ() - oz;
        Vec3 v = target.getDeltaMovement();
        double t = Math.sqrt(dx * dx + dz * dz) / speed;
        dx += v.x * t;
        dz += v.z * t;
        t = Math.sqrt(dx * dx + dz * dz) / speed;
        dy += gravity * 0.5 * t * (t + 1);

        proj.setPos(ox, oy, oz);
        if (proj instanceof AbstractArrow a) a.pickup = AbstractArrow.Pickup.DISALLOWED;
        proj.shoot(dx, dy, dz, speed, 1.5F);
        playSound(sound, 1.0F, 1.0F / (getRandom().nextFloat() * 0.4F + 0.8F));
        level().addFreshEntity(proj);
        swing(InteractionHand.MAIN_HAND);
    }

    /** Кого он защищает: игрок, за которым идёт, и игроки из его команды рядом. */
    public List<Player> friends() {
        List<Player> out = new ArrayList<>();
        Player f = followPlayer();
        if (f != null) out.add(f);
        if (getTeam() != null) {
            for (Player p : level().players()) {
                if (p != f && p.isAlliedTo(this) && distanceToSqr(p) < 1024.0) out.add(p);
            }
        }
        return out;
    }

    @Override
    public boolean canAttack(LivingEntity target) {
        if (target instanceof Player) return isEnemy(target) && super.canAttack(target); // только на врага
        if (target instanceof CompanionEntity) return false;
        if (target instanceof OwnableEntity o && o.getOwnerUUID() != null) return false; // питомцы
        return super.canAttack(target);
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        // удар игрока портит отношение (не чаще раза в 2 секунды), даже если персонаж неуязвим
        if (!level().isClientSide && amount > 0 && source.getEntity() instanceof ServerPlayer sp) {
            long now = level().getGameTime();
            long cd = AffinityRules.HIT_COOLDOWN_TICKS;
            if (now - lastHit.getOrDefault(sp.getUUID(), -cd) >= cd) {
                lastHit.put(sp.getUUID(), now);
                changeAffinity(sp, AffinityRules.HIT_PENALTY);
            }
        }
        if (isFriendlyInvulnerable() && !source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            Entity attacker = source.getEntity();
            if (attacker instanceof Player || attacker instanceof CompanionEntity) return false;
        }
        boolean hurt = super.hurt(source, amount);
        if (hurt && !level().isClientSide) {
            hurtCooldown = REGEN_DELAY_TICKS * 20;
            if (source.getEntity() instanceof LivingEntity attacker && attacker != this) {
                markEngaged(attacker);
                lastAttackerLabel = entityLabel(attacker);
                lastHurtByMobTime = level().getGameTime();
            }
        }
        return hurt;
    }

    @Override
    public void die(DamageSource source) {
        boolean first = !level().isClientSide && !isRemoved() && !dead;
        Component deathMessage = first ? getCombatTracker().getDeathMessage() : null;
        super.die(source);
        if (!first || !(level() instanceof ServerLevel sl)) return;

        if (source.getEntity() instanceof ServerPlayer killer) changeAffinity(killer, AffinityRules.KILL_PENALTY);

        MinecraftServer server = sl.getServer();
        boolean respawn = isRespawnEnabled();
        int seconds = Tuning.respawnSeconds();

        // одно сообщение на всё: причина смерти и, если включено, через сколько он вернётся
        if (sl.getGameRules().getBoolean(GameRules.RULE_SHOWDEATHMESSAGES)) {
            MutableComponent msg = Component.empty().append(deathMessage);
            if (respawn) {
                msg.append(Component.literal(" ")).append(
                        Component.translatable("stcraft.msg.respawn_suffix", seconds).withStyle(ChatFormatting.GRAY));
            }
            server.getPlayerList().broadcastSystemMessage(msg, false);
        }

        if (!respawn)
        {
            Graveyard.get(server).forget(getAvatar()); // погиб насовсем, можно призвать заново
            return;
        }

        CompoundTag snap = new CompoundTag();
        saveWithoutId(snap);
        snap.putString("id", BuiltInRegistries.ENTITY_TYPE.getKey(getType()).toString());
        String dim = (spotDim != null ? spotDim : level().dimension().location()).toString();
        long due = server.overworld().getGameTime() + seconds * 20L;
        Graveyard.get(server).add(new Graveyard.Entry(snap, due, getMode(), getFollowTarget(), spot, dim));
    }

    /** Вызывается после возвращения: сообщения игрокам и строка в ленте. */
    public void onRespawned(MinecraftServer server){
        Set<UUID> notify = new HashSet<>(chatFiles.keySet());
        notify.addAll(legacyHistories.keySet());
        UUID ft = getFollowTarget();
        if (ft != null) notify.add(ft);
        for (UUID id : notify) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) p.sendSystemMessage(Component.translatable("stcraft.msg.returned", getName()));
        }
    }
}
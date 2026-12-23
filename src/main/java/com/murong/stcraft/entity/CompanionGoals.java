package com.murong.stcraft.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.goal.*;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.ai.goal.target.TargetGoal;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.ambient.Bat;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.ZombifiedPiglin;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.*;

import static com.murong.stcraft.Tuning.*;

public final class CompanionGoals {
    private CompanionGoals() {}

    private static double sq(double d) { return d * d; }

    /** Куда ему сейчас надо: цель навигации, кровать или игрок, за которым идёт (в том числе если он выше или ниже на 2+ блока). */
    private static BlockPos wantedDestination(CompanionEntity c) {
        if (c.isSleeping()) return null;
        if (c.getNavigation().isInProgress() && c.getNavigation().getTargetPos() != null) {
            return c.getNavigation().getTargetPos();
        }
        if (c.getSleepTarget() != null) {
            return c.getSleepTarget();
        }
        if (c.isFollowing()) {
            Player p = c.followPlayer();
            if (p != null && p.level() == c.level() && !p.isSpectator()) {
                double r = FOLLOW_START + 0.5;
                boolean far = c.distanceToSqr(p) > r * r;
                boolean otherFloor = Math.abs(p.getY() - c.getY()) >= 2.0;
                if (far || otherFloor) return p.blockPosition();
            }
        }
        return null;
    }

    /** Ночью ложится на свободную кровать. Свободный: рядом с точкой стоянки; следующий: когда спит игрок. */
    public static class Sleep extends Goal {
        private final CompanionEntity c;
        private final Map<BlockPos, Integer> unreachable = new HashMap<>();
        private BlockPos bed;
        private int nextSearch;
        private int timeout;

        public Sleep(CompanionEntity c) {
            this.c = c;
            setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK, Flag.JUMP));
        }

        private boolean sleepTime() {
            Level level = c.level();
            if (!level.dimensionType().bedWorks() || level.isDay()) return false;
            if (c.getTarget() != null || c.isTalking() || c.isOnFire() || !c.mayTrySleep()) return false;
            if (c.isFollowing()) {
                Player p = c.followPlayer();
                return p != null && p.isSleeping();
            }
            return c.isFree();
        }

        private boolean freeBed(BlockPos pos) {
            BlockState s = c.level().getBlockState(pos);
            return s.getBlock() instanceof BedBlock
                    && s.getValue(BedBlock.PART) == BedPart.HEAD
                    && !s.getValue(BedBlock.OCCUPIED);
        }

        private static BlockPos bedFoot(Level level, BlockPos head) {
            BlockState s = level.getBlockState(head);
            return s.getBlock() instanceof BedBlock
                    ? head.relative(s.getValue(BedBlock.FACING).getOpposite())
                    : head;
        }

        /**
         * Строит путь через Set<BlockPos>, минуя GroundPathNavigation.createPath(BlockPos, int),
         * который из-за BedBlock.isSolid() поднимает цель над кроватью (или на крышу) и ломает поиск в низких комнатах.
         */
        private Path pathToBed(BlockPos head) {
            BlockPos foot = bedFoot(c.level(), head);
            return c.getNavigation().createPath(
                    foot.equals(head) ? Set.of(head) : Set.of(head, foot), 1);
        }

        private boolean closeToBed(BlockPos head) {
            if (Math.abs(c.getY() - head.getY()) > 1.5) return false;
            if (c.distanceToSqr(Vec3.atBottomCenterOf(head)) <= 4.5) return true;
            BlockPos foot = bedFoot(c.level(), head);
            return c.distanceToSqr(Vec3.atBottomCenterOf(foot)) <= 4.5;
        }

        private BlockPos findBed() {
            if (!(c.level() instanceof ServerLevel sl)) return null;
            unreachable.entrySet().removeIf(e -> e.getValue() <= c.tickCount);

            BlockPos origin = c.isFollowing() || !c.isInSpotLevel() || c.getSpot().equals(BlockPos.ZERO)
                    ? c.blockPosition() : c.getSpot();
            int radius = c.isFollowing() ? HOME_RADIUS : HOME_RADIUS + 4;

            List<BlockPos> candidates = new ArrayList<>(sl.getPoiManager()
                    .findAll(h -> h.is(PoiTypes.HOME), this::freeBed, origin, radius, PoiManager.Occupancy.ANY)
                    .filter(p -> !unreachable.containsKey(p))
                    .sorted(Comparator.comparingDouble(p -> p.distSqr(c.blockPosition())))
                    .toList());

            if (candidates.isEmpty()) {
                for (BlockPos p : BlockPos.betweenClosed(
                        origin.offset(-radius, -4, -radius), origin.offset(radius, 4, radius))) {
                    if (freeBed(p) && !unreachable.containsKey(p)) candidates.add(p.immutable());
                }
                candidates.sort(Comparator.comparingDouble(p -> p.distSqr(c.blockPosition())));
            }

            c.getNavigation().stop();
            BlockPos fallback = null;
            for (BlockPos p : candidates) {
                if (closeToBed(p)) return p;
                Path path = pathToBed(p);
                if (path != null && path.canReach()) return p;
                if (fallback == null && path != null) fallback = p;
            }
            return fallback;
        }

        @Override
        public boolean canUse() {
            if (c.isSleeping()) { // например, после загрузки мира
                bed = c.getSleepingPos().orElse(null);
                return bed != null;
            }
            if (!sleepTime()) return false;
            int wait = c.isFollowing() ? nextSearch - 80 : nextSearch;
            if (c.tickCount < wait) return false;
            bed = findBed();
            if (bed == null) {
                nextSearch = c.tickCount + 100;
                return false;
            }
            return true;
        }

        @Override
        public boolean canContinueToUse() {
            return bed != null && sleepTime() && (c.isSleeping() || (timeout < 300 && freeBed(bed)));
        }

        @Override
        public void start() {
            timeout = 0;
            c.setSleepTarget(c.isSleeping() ? null : bed);
            if (!c.isSleeping() && bed != null) {
                c.getNavigation().stop();
                Path path = pathToBed(bed);
                if (path != null) c.getNavigation().moveTo(path, 1.0);
            }
        }

        @Override
        public void stop() {
            if (!c.isSleeping() && timeout >= 300 && bed != null) {
                unreachable.put(bed.immutable(), c.tickCount + 2400);
            }
            c.setSleepTarget(null);
            c.getNavigation().stop();
            if (c.isSleeping()) c.stopSleeping();
            bed = null;
        }

        @Override
        public void tick() {
            if (c.isSleeping()) {
                c.setSleepTarget(null);
                return;
            }
            timeout++;
            if (closeToBed(bed) && freeBed(bed)) {
                c.setSleepTarget(null);
                c.getNavigation().stop();
                c.startSleeping(bed);
            } else if (timeout % 10 == 1) {
                c.getNavigation().stop();
                Path path = pathToBed(bed);
                if (path != null) c.getNavigation().moveTo(path, 1.0);
            }
        }
    }

    /** Пока открыт чат, стоит и смотрит на игрока. */
    public static class Talk extends Goal {
        private final CompanionEntity c;

        public Talk(CompanionEntity c) {
            this.c = c;
            setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        //@Override public boolean canUse() { return c.isTalking(); }
        //@Override public boolean canContinueToUse() { return c.isTalking(); }
        @Override public boolean canUse() { return c.isTalking() && c.getTarget() == null; }
        @Override public boolean canContinueToUse() { return c.isTalking() && c.getTarget() == null; }
        @Override public void start() { c.getNavigation().stop(); }

        @Override
        public void tick() {
            Player p = c.talkingPlayer();
            if (p == null) p = c.level().getNearestPlayer(c, 8);
            if (p != null) c.getLookControl().setLookAt(p, 30.0F, 30.0F);
        }
    }

    /** Идёт за игроком как приручённый волк: трогается дальше 5, подходит до 2.5, бежит дальше 10. */
    public static class Follow extends Goal {
        private final CompanionEntity c;
        private Player target;
        private int recalc;

        public Follow(CompanionEntity c) {
            this.c = c;
            setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            if (!c.isFollowing() || c.isTalking()) return false;
            Player p = c.followPlayer();
            if (p == null || p.isSpectator()) return false;
            if (c.distanceToSqr(p) < sq(FOLLOW_START)) return false;
            target = p;
            return true;
        }

        @Override
        public boolean canContinueToUse() {
            if (!c.isFollowing() || c.isTalking() || target == null || !target.isAlive()) return false;
            double stop = Math.min(FOLLOW_STOP, FOLLOW_START);
            return c.distanceToSqr(target) > sq(stop);
        }

        @Override public void start() { recalc = 0; }

        @Override
        public void stop() {
            target = null;
            c.getNavigation().stop();
        }

        @Override
        public void tick() {
            c.getLookControl().setLookAt(target, 10.0F, c.getMaxHeadXRot());
            if (--recalc <= 0) {
                recalc = adjustedTickDelay(10);
                double speed = c.distanceToSqr(target) > sq(RUN_DISTANCE) ? 1.4 : 1.0;
                c.getNavigation().moveTo(target, speed);
            }
        }
    }

    /** Гуляет только когда не идёт за игроком и не разговаривает. */
    public static class Stroll extends WaterAvoidingRandomStrollGoal
    {
        private final CompanionEntity c;

        public Stroll(CompanionEntity c, double speed)
        {
            super(c, speed);
            this.c = c;
        }

        @Override public boolean canUse() { return c.isFree() && !c.isTalking() && !c.isSleeping() && super.canUse(); }
        @Override public boolean canContinueToUse() { return c.isFree() && !c.isTalking() && !c.isSleeping() && super.canContinueToUse(); }
    }

    /** Возвращается к дому только в режиме FREE. */
    public static class ReturnHome extends MoveTowardsRestrictionGoal
    {
        private final CompanionEntity c;

        public ReturnHome(CompanionEntity c, double speed)
        {
            super(c, speed);
            this.c = c;
        }

        @Override public boolean canUse() { return c.isFree() && !c.isTalking() && !c.isSleeping() && c.getTarget() == null && super.canUse(); }
    }

    /** Подходит к вещи, которую бросил игрок (режимы FREE и FOLLOW; в STAY стоит на месте). */
    public static class Fetch extends Goal {
        private final CompanionEntity c;
        private ItemEntity target;
        private int recalc;

        public Fetch(CompanionEntity c) {
            this.c = c;
            setFlags(EnumSet.of(Flag.MOVE));
        }

        @Override
        public boolean canUse() {
            double range = GIFT_RANGE;
            if (range <= 0 || c.isStaying() || c.isTalking() || c.isSleeping()) return false;
            target = c.findGift(range);
            return target != null;
        }

        @Override
        public boolean canContinueToUse() {
            return target != null && !target.isRemoved() && !c.isStaying() && !c.isTalking()
                    && c.distanceToSqr(target) < sq(GIFT_RANGE + 2);
        }

        @Override public void start() { recalc = 0; }

        @Override
        public void stop() {
            target = null;
            c.getNavigation().stop();
        }

        @Override
        public void tick() {
            if (--recalc <= 0) {
                recalc = adjustedTickDelay(10);
                c.getNavigation().moveTo(target, 1.1);
            }
        }
    }

    /** Ближний бой любым оружием, трезубец вплотную. */
    public static class Melee extends MeleeAttackGoal {
        private final CompanionEntity c;

        public Melee(CompanionEntity c) {
            super(c, 1.2, true);
            this.c = c;
        }

        private boolean applies() {
            LivingEntity t = c.getTarget();
            return t != null && !c.shouldShoot(t);
        }

        @Override public boolean canUse() { return applies() && super.canUse(); }
        @Override public boolean canContinueToUse() { return applies() && super.canContinueToUse(); }
    }

    /** Лук, арбалет, трезубец издали: держит дистанцию и стреляет по таймеру. */
    public static class Ranged extends Goal {
        private final CompanionEntity c;
        private int cooldown;
        private int recalc;

        public Ranged(CompanionEntity c) {
            this.c = c;
            setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        private boolean applies() {
            LivingEntity t = c.getTarget();
            return t != null && t.isAlive() && c.shouldShoot(t);
        }

        @Override public boolean canUse() { return applies(); }
        @Override public boolean canContinueToUse() { return applies(); }

        @Override
        public void start() {
            cooldown = 10;
            recalc = 0;
            c.setShooting(true);
        }

        @Override
        public void stop() {
            c.setShooting(false);
            c.stopUsingItem();
            c.getNavigation().stop();
        }

        @Override
        public void tick() {
            LivingEntity t = c.getTarget();
            if (t == null) return;
            double d2 = c.distanceToSqr(t);
            boolean sees = c.getSensing().hasLineOfSight(t);
            c.getLookControl().setLookAt(t, 30.0F, 30.0F);

            if (c.weaponStyle() == CompanionEntity.Style.BOW && cooldown <= 20 && !c.isUsingItem())
            {
                c.startUsingItem(InteractionHand.MAIN_HAND);
            }

            if (!c.isStaying() && --recalc <= 0) {
                recalc = 10;
                if (d2 < 25.0) { // слишком близко: отступаем
                    Vec3 away = DefaultRandomPos.getPosAway(c, 8, 4, t.position());
                    if (away != null) c.getNavigation().moveTo(away.x, away.y, away.z, 1.2);
                } else if (!sees || d2 > 18.0 * 18.0) {
                    c.getNavigation().moveTo(t, 1.0);
                } else {
                    c.getNavigation().stop();
                }
            }
            if (--cooldown <= 0 && sees && d2 < 24.0 * 24.0) {
                c.shoot(t);
                c.stopUsingItem();
                cooldown = c.shootInterval();
            }
        }
    }

    /** Защищает друзей: кто их ударил и кого они ударили (если враждебный). */
    public static class DefendFriends extends TargetGoal {
        private final CompanionEntity c;
        private final Map<UUID, Integer> seenBy = new HashMap<>();
        private final Map<UUID, Integer> seenHit = new HashMap<>();
        private LivingEntity candidate;

        public DefendFriends(CompanionEntity c) {
            super(c, false);
            this.c = c;
        }

        @Override
        public boolean canUse() {
            for (Player f : c.friends()) {
                LivingEntity attacker = f.getLastHurtByMob();
                int ts = f.getLastHurtByMobTimestamp();
                if (attacker != null && ts != seenBy.getOrDefault(f.getUUID(), -1)) {
                    seenBy.put(f.getUUID(), ts);
                    if (canAttack(attacker, TargetingConditions.DEFAULT)) {
                        candidate = attacker;
                        return true;
                    }
                }
                LivingEntity victim = f.getLastHurtMob();
                int ts2 = f.getLastHurtMobTimestamp();
                if (victim instanceof Enemy && ts2 != seenHit.getOrDefault(f.getUUID(), -1)) {
                    seenHit.put(f.getUUID(), ts2);
                    if (canAttack(victim, TargetingConditions.DEFAULT)) {
                        candidate = victim;
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public void start() {
            c.setTarget(candidate);
            super.start();
        }
    }

    /** Сам нападает на враждебных мобов рядом (кроме крипера, эндермена, пиглинов). */
    public static class AttackHostiles extends NearestAttackableTargetGoal<Mob> {
        private final CompanionEntity c;

        public AttackHostiles(CompanionEntity c) {
            super(c, Mob.class, 10, true, false, CompanionGoals::isHostileTarget);
            this.c = c;
        }

        @Override public boolean canUse() { return c.isAttackingMobs() && !c.isStaying() && !c.isSleeping() && super.canUse(); }
        @Override public boolean canContinueToUse() { return c.isAttackingMobs() && super.canContinueToUse(); }
    }

    /** Нападает на игроков, к которым относится враждебно, если они близко и на виду. */
    public static class AttackEnemies extends NearestAttackableTargetGoal<Player> {
        private final CompanionEntity c;

        public AttackEnemies(CompanionEntity c) {
            super(c, Player.class, 10, true, false,
                    e -> c.isEnemy(e) && c.distanceToSqr(e) <= sq(HOSTILE_RANGE));
            this.c = c;
        }

        @Override public boolean canUse() { return !c.isSleeping() && super.canUse(); }
    }

    private static boolean isHostileTarget(LivingEntity e)
    {
        return e instanceof Enemy && !(e instanceof Bat) && !(e instanceof Creeper) && !(e instanceof EnderMan) && !(e instanceof ZombifiedPiglin) && !(e instanceof AbstractPiglin);
    }

    /** Горит или замерзает: бежит к воде или прочь. */
    public static class Escape extends PanicGoal {
        public Escape(PathfinderMob mob, double speed) { super(mob, speed); }
        @Override protected boolean shouldPanic() { return mob.isOnFire() || mob.isFreezing(); }
    }

    private static boolean closedPassage(BlockState s) {
        return (s.is(BlockTags.FENCE_GATES) || s.is(BlockTags.WOODEN_TRAPDOORS))
                && s.hasProperty(BlockStateProperties.OPEN)
                && !s.getValue(BlockStateProperties.OPEN);
    }

    private static boolean free(CompanionEntity c, BlockPos p) {
        return c.level().getBlockState(p).getCollisionShape(c.level(), p).isEmpty();
    }

    /** Калитки и деревянные люки на пути: идёт к ним, открывает, проходит и закрывает за собой. Шагает в лестницу, если цель выше или ниже. */
    public static class OpenPassages extends Goal {
        private final CompanionEntity c;
        private final Set<BlockPos> opened = new HashSet<>();
        private final Map<BlockPos, Integer> ignored = new HashMap<>(); // позиция -> до какого tickCount не трогать
        private int lastCheck;
        private double bestDist = Double.MAX_VALUE;
        private int noProgress;      // тиков без приближения к цели
        private BlockPos waypoint;
        private boolean ladder, done;
        private int timeout;

        public OpenPassages(CompanionEntity c) {
            this.c = c;
            setFlags(EnumSet.of(Flag.MOVE));
        }

        @Override
        public boolean canUse() {
            if (c.isDeadOrDying() || c.isTalking() || c.isSleeping() || c.getTarget() != null) return false;
            int dt = c.tickCount - lastCheck;
            if (dt < 5) return false;
            lastCheck = c.tickCount;
            close();

            BlockPos dest = wantedDestination(c);
            if (dest == null) { bestDist = Double.MAX_VALUE; noProgress = 0; return false; }

            double d = Math.sqrt(c.distanceToSqr(Vec3.atCenterOf(dest)));
            if (d > bestDist + 4.0) bestDist = d;          // цель ушла далеко: начинаем отсчёт заново
            if (d < bestDist - 1.0) { bestDist = d; noProgress = 0; return false; }
            noProgress += dt;
            if (noProgress < 30) return false;              // ещё не считается застрявшим
            noProgress = 0;

            ladder = false;
            waypoint = findGate(dest, nextToFence());
            if (waypoint == null) {
                waypoint = findLadder(dest);
                ladder = waypoint != null;
            }
            if (waypoint == null) return false;
            done = false;
            timeout = 0;
            return true;
        }

        @Override
        public boolean canContinueToUse() {
            return !done && timeout < 100 && waypoint != null && !c.isTalking()
                    && c.getTarget() == null && wantedDestination(c) != null;
        }

        @Override
        public void start() {
            c.getNavigation().stop();
            if (!ladder) moveToWaypoint();
        }

        @Override
        public void stop() {
            if (!done && waypoint != null) ignored.put(waypoint.immutable(), c.tickCount + 600);
            c.getNavigation().stop();
            waypoint = null;
        }

        private void moveToWaypoint() {
            c.getNavigation().moveTo(waypoint.getX() + 0.5, waypoint.getY(), waypoint.getZ() + 0.5, 1.0);
        }

        @Override
        public void tick() {
            close();
            timeout++;
            Vec3 wp = Vec3.atCenterOf(waypoint);

            if (ladder) {
                if (c.onClimbable()) { done = true; return; }
                c.getMoveControl().setWantedPosition(wp.x, waypoint.getY(), wp.z, 1.0);
                return;
            }

            if (!closedPassage(c.level().getBlockState(waypoint))) { done = true; return; } // уже открыто
            if (c.getBoundingBox().getCenter().distanceToSqr(wp) <= 2.5 * 2.5) {
                open(waypoint);
                done = true;
                return;
            }
            if (timeout % 10 == 0) moveToWaypoint();
        }

        private boolean nextToFence() {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    BlockState s = c.level().getBlockState(c.blockPosition().offset(dx, 0, dz));
                    if (s.is(BlockTags.FENCES) || s.is(BlockTags.WALLS) || s.is(BlockTags.FENCE_GATES)) return true;
                }
            }
            return false;
        }

        /** Ближайшая по пути «я -> калитка -> цель» калитка или люк. Калитки ищем только если рядом забор. */
        private BlockPos findGate(BlockPos dest, boolean fenceNear) {
            BlockPos me = c.blockPosition();
            Vec3 destV = Vec3.atCenterOf(dest);
            double direct = c.position().distanceTo(destV);
            BlockPos best = null;
            double bestCost = Double.MAX_VALUE;
            for (BlockPos p : BlockPos.betweenClosed(me.offset(-8, -2, -8), me.offset(8, 3, 8))) {
                BlockState s = c.level().getBlockState(p);
                if (!closedPassage(s)) continue;
                Integer until = ignored.get(p);
                if (until != null && until > c.tickCount) continue;

                boolean gate = s.is(BlockTags.FENCE_GATES);
                if (gate) {
                    if (!fenceNear || Math.abs(p.getY() - me.getY()) > 1) continue;
                } else if (Math.abs(p.getX() - me.getX()) > 1 || Math.abs(p.getZ() - me.getZ()) > 1) {
                    continue; // люки только рядом (над головой, под ногами, сбоку)
                }
                Vec3 pv = Vec3.atCenterOf(p);
                double cost = c.position().distanceTo(pv) + pv.distanceTo(destV);
                if (cost > direct + 12.0) continue;          // слишком большой крюк
                if (cost < bestCost) { bestCost = cost; best = p.immutable(); }
            }
            return best;
        }

        /** Цель выше или ниже на 2+ блока, рядом лестница или лиана. */
        private BlockPos findLadder(BlockPos dest) {
            if (Math.abs(dest.getY() - c.getBlockY()) < 2) return null;
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos p = c.blockPosition().relative(dir);
                if (c.level().getBlockState(p).is(BlockTags.CLIMBABLE)) return p;
            }
            return null;
        }

        void open(BlockPos pos) {
            BlockState s = c.level().getBlockState(pos);
            boolean gate = s.is(BlockTags.FENCE_GATES);
            c.level().setBlock(pos, s.setValue(BlockStateProperties.OPEN, true), 10);
            c.level().levelEvent(null, gate ? 1008 : 1007, pos, 0);   // звук: калитка / деревянный люк
            opened.add(pos.immutable());
            c.getNavigation().recomputePath();
        }

        /** Закрывает то, что открыл сам, когда отошёл на 3 блока и в проёме никого нет. */
        private void close() {
            if (opened.isEmpty()) return;
            for (Iterator<BlockPos> it = opened.iterator(); it.hasNext(); ) {
                BlockPos p = it.next();
                if (p.distSqr(c.blockPosition()) > 64.0 * 64.0) { it.remove(); continue; }
                if (!c.level().hasChunkAt(p)) continue;
                BlockState s = c.level().getBlockState(p);
                boolean stillOpen = (s.is(BlockTags.FENCE_GATES) || s.is(BlockTags.WOODEN_TRAPDOORS))
                        && s.hasProperty(BlockStateProperties.OPEN) && s.getValue(BlockStateProperties.OPEN);
                if (!stillOpen) { it.remove(); continue; }
                if (Vec3.atCenterOf(p).distanceToSqr(c.position()) < 9.0) continue;
                if (!c.level().getEntitiesOfClass(LivingEntity.class, new AABB(p).inflate(0.6)).isEmpty()) continue;
                c.level().setBlock(p, s.setValue(BlockStateProperties.OPEN, false), 10);
                c.level().levelEvent(null, s.is(BlockTags.FENCE_GATES) ? 1014 : 1013, p, 0);
                it.remove();
            }
        }
    }

    /** На лестнице: если цель выше, лезет до конца, сам открывает люк над головой и выходит на площадку. Вниз сползает сам. */
    public static class Climb extends Goal {
        private static final int GRACE = 12;

        private final CompanionEntity c;
        private final OpenPassages passages;
        private int grace;
        private BlockPos lastExit;

        public Climb(CompanionEntity c, OpenPassages passages) {
            this.c = c;
            this.passages = passages;
            setFlags(EnumSet.of(Flag.MOVE, Flag.JUMP));
        }

        private BlockPos wantsUp() {
            if (c.isSleeping() || !c.onClimbable()) return null;
            BlockPos dest = wantedDestination(c);
            return dest != null && dest.getY() > c.getY() + 0.5 ? dest : null;
        }

        @Override public boolean canUse() { return wantsUp() != null; }
        @Override public boolean canContinueToUse() { return grace > 0 || canUse(); }
        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void start() {
            c.getNavigation().stop();
            grace = GRACE;
            lastExit = null;
        }

        @Override
        public void tick() {
            if (c.onClimbable()) {
                BlockPos dest = wantsUp();
                if (dest == null) { grace--; return; }
                grace = GRACE;
                openHatchAbove();
                c.getJumpControl().jump();           // на лестнице прыжок это подъём
                BlockPos exit = findExit(dest);
                if (exit != null) lastExit = exit;
            } else {
                grace--;                              // уже вылез: ещё несколько тиков доходим до пола
            }
            if (lastExit != null) {
                c.getMoveControl().setWantedPosition(lastExit.getX() + 0.5, lastExit.getY(), lastExit.getZ() + 0.5, 1.0);
            }
        }

        /** Закрытый люк над головой открывает сразу, не дожидаясь, пока "застрял". */
        private void openHatchAbove() {
            for (int dy = 1; dy <= 3; dy++) {
                BlockPos p = c.blockPosition().above(dy);
                if (closedPassage(c.level().getBlockState(p))) {
                    passages.open(p);
                    return;
                }
            }
        }

        /** Клетка, куда можно шагнуть: рядом твёрдый пол на уровне ног, над ним два свободных блока. */
        private BlockPos findExit(BlockPos dest) {
            Vec3 want = Vec3.atCenterOf(dest).subtract(c.position());
            want = new Vec3(want.x, 0, want.z);
            if (want.lengthSqr() > 1.0E-4) want = want.normalize();

            BlockPos best = null;
            double bestScore = -2;
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos n = c.blockPosition().relative(dir);
                BlockPos e = n.above();
                if (!c.level().getBlockState(n).isFaceSturdy(c.level(), n, Direction.UP)) continue;
                if (!free(c, e) || !free(c, e.above())) continue;
                double score = new Vec3(dir.getStepX(), 0, dir.getStepZ()).dot(want);
                if (score > bestScore) { bestScore = score; best = e; }
            }
            return best;
        }
    }
}
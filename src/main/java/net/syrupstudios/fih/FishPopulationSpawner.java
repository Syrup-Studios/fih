package net.syrupstudios.fih;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.animal.AbstractFish;
import net.minecraft.world.entity.animal.AbstractSchoolingFish;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class FishPopulationSpawner {
    private static final int FAST_INTERVAL = 20;
    private static final int NORMAL_INTERVAL = 80;
    private static final int MAX_TRIES = 8;
    private static final int MIN_RADIUS = 16;
    private static final int MAX_RADIUS = 40;
    private static final int HEIGHT_RANGE = 16;
    private static final int REGION_MARGIN = 16;
    private static final int REGION_LIMIT = 12;
    private static final int PLAYER_LIMIT = 40;
    private static final int PLAYER_RADIUS = 48;

    private static final Map<ServerPlayer, Long> NEXT_PASS = new WeakHashMap<>();

    private FishPopulationSpawner() {}

    public static void tick(ServerLevel level) {
        if (!FishPopulation.enabled(level) || !level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING)) return;
        long now = level.getGameTime();
        boolean debug = level.getGameRules().getInt(FihGameRules.DEBUG) > 0;
        for (ServerPlayer player : level.players()) {
            if (player.isSpectator() || Math.floorMod(now + player.getId(), FAST_INTERVAL) != 0
                    || now < NEXT_PASS.getOrDefault(player, now)) continue;
            boolean lowPopulation = trySpawn(level, player, debug);
            NEXT_PASS.put(player, now + (lowPopulation ? FAST_INTERVAL : NORMAL_INTERVAL));
        }
    }

    private static boolean trySpawn(ServerLevel level, ServerPlayer player, boolean debug) {
        SpawnPass pass = new SpawnPass();
        int[] failures = debug ? new int[Failure.values().length] : null;
        int tries = 0;
        while (tries < MAX_TRIES && pass.spawned == 0) {
            tries++;
            Failure failure = tryColumn(level, player, pass);
            if (failures != null && failure != null) failures[failure.ordinal()]++;
        }
        if (failures != null) {
            Fih.LOGGER.info("[fih-debug] fish spawn player={} tries={} noWaterSurface={} height={} notOpen={} visible={} noCandidates={} regionFull={} schoolBlocked={} spawned={} species={}",
                    player.getGameProfile().getName(), tries, failures[Failure.NO_WATER_SURFACE.ordinal()],
                    failures[Failure.HEIGHT.ordinal()], failures[Failure.NOT_OPEN.ordinal()],
                    failures[Failure.VISIBLE.ordinal()], failures[Failure.NO_CANDIDATES.ordinal()],
                    failures[Failure.REGION_FULL.ordinal()], failures[Failure.SCHOOL_BLOCKED.ordinal()],
                    pass.spawned, pass.species);
        }
        return pass.lowPopulation;
    }

    private static Failure tryColumn(ServerLevel level, ServerPlayer player, SpawnPass pass) {
        var random = level.getRandom();
        double angle = random.nextDouble() * 2 * Math.PI;
        double radius = Math.sqrt(MIN_RADIUS * MIN_RADIUS
                + random.nextDouble() * (MAX_RADIUS * MAX_RADIUS - MIN_RADIUS * MIN_RADIUS));
        int x = player.getBlockX() + (int) Math.round(radius * Math.cos(angle));
        int z = player.getBlockZ() + (int) Math.round(radius * Math.sin(angle));
        BlockPos surface = FishPopulation.waterSurface(level, x, z);
        if (surface == null) return Failure.NO_WATER_SURFACE;
        if (Math.abs(surface.getY() - player.getY()) > HEIGHT_RANGE) return Failure.HEIGHT;
        if (!openWater(level, surface)) return Failure.NOT_OPEN;
        if (visible(level, surface.below(2), 2)) return Failure.VISIBLE;
        long key = FishPopulation.regionAt(surface);
        var stocks = FishPopulation.stocks(level, key, surface);
        int capacity = 0;
        double count = 0;
        List<Candidate> candidates = new ArrayList<>();
        double weight = 0;
        for (var entry : stocks.entrySet()) {
            var id = entry.getKey();
            var stock = entry.getValue();
            if (FishDefinitions.population(id) == null) continue;
            capacity += stock.capacity();
            count += stock.count();
            if (stock.count() > 0 && FishDefinitions.allowsHabitat(id, level, surface)
                    && FishDefinitions.allowsLiveConditions(id, level)) {
                weight += stock.count();
                candidates.add(new Candidate(id, weight));
            }
        }
        if (candidates.isEmpty()) return Failure.NO_CANDIDATES;
        int target = (int) Math.round(Math.min(REGION_LIMIT, capacity) * count / capacity);
        if (target == 0) return Failure.REGION_FULL;

        ResourceLocation dimension = level.dimension().location();
        int baseX = ChunkPos.getX(key) * FishPopulation.REGION_SIZE;
        int baseZ = ChunkPos.getZ(key) * FishPopulation.REGION_SIZE;
        AABB bounds = new AABB(baseX, level.getMinBuildHeight(), baseZ,
                baseX + FishPopulation.REGION_SIZE, level.getMaxBuildHeight(), baseZ + FishPopulation.REGION_SIZE)
                .inflate(REGION_MARGIN, 0, REGION_MARGIN);
        var homedFish = level.getEntitiesOfClass(AbstractFish.class, bounds, fish -> {
            var home = ((FishHomeAccess) fish).fih$fishHome();
            return fish.isAlive() && home != null && home.region() == key && home.dimension().equals(dimension);
        });
        int available = target - homedFish.size();
        if (available <= 0) return Failure.REGION_FULL;
        pass.lowPopulation |= homedFish.size() * 2 < target;

        double roll = random.nextDouble() * weight;
        ResourceLocation species = candidates.getLast().species();
        for (Candidate candidate : candidates) {
            if (roll < candidate.weight()) {
                species = candidate.species();
                break;
            }
        }
        var type = BuiltInRegistries.ENTITY_TYPE.getOptional(species).orElse(null);
        if (type == null || !(type.create(level) instanceof AbstractFish first)) return Failure.NO_CANDIDATES;

        var population = FishDefinitions.population(species);
        int min = population.minSchoolSize() == null ? (first instanceof AbstractSchoolingFish ? 3 : 1)
                : Math.min(REGION_LIMIT, population.minSchoolSize());
        int max = population.maxSchoolSize() == null ? (first instanceof AbstractSchoolingFish ? 5 : 1)
                : Math.min(REGION_LIMIT, population.maxSchoolSize());
        var stock = stocks.get(species);
        int size = Math.min(available, Math.min((int) Math.ceil(stock.count()), min + random.nextInt(max - min + 1)));
        var home = new FishHomeAccess.Home(dimension, key, stock.capacity());
        SpawnGroupData group = null;
        int spawned = 0;
        boolean visiblePosition = false;
        boolean hiddenPosition = false;
        for (int attempt = 0; attempt < 25 && spawned < size; attempt++) {
            int column = (12 + attempt) % 25;
            BlockPos columnSurface = surface.offset(column % 5 - 2, 0, column / 5 - 2);
            BlockPos shallow = columnSurface.below();
            if (FishPopulation.regionAt(columnSurface) != key || !level.getFluidState(shallow).is(FluidTags.WATER)
                    || !FishDefinitions.allowsHabitat(species, level, columnSurface)) continue;
            int depth = level.getFluidState(shallow.below()).is(FluidTags.WATER) ? 2 : 1;
            BlockPos pos = columnSurface.below(depth);
            if (visible(level, pos, depth)) {
                visiblePosition = true;
                continue;
            }
            hiddenPosition = true;
            if (!hasPlayerSpace(level, pos)) continue;
            AbstractFish fish = spawned == 0 ? first : (AbstractFish) type.create(level);
            if (fish == null) break;
            fish.moveTo(pos.getX() + 0.5, pos.getY() + 0.25, pos.getZ() + 0.5, random.nextFloat() * 360, 0);
            if (!level.noCollision(fish)) continue;
            ((FishHomeAccess) fish).fih$setFishHome(home);
            MobSpawnType reason = MobSpawnType.TRIGGERED;
            SpawnGroupData nextGroup = fish.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), reason, group);
            if (level.addFreshEntity(fish)) {
                group = nextGroup;
                spawned++;
            }
        }
        if (spawned == 0) return visiblePosition && !hiddenPosition ? Failure.VISIBLE : Failure.SCHOOL_BLOCKED;
        pass.spawned = spawned;
        pass.species = species;
        return null;
    }

    private enum Failure {
        NO_WATER_SURFACE, HEIGHT, NOT_OPEN, VISIBLE, NO_CANDIDATES, REGION_FULL, SCHOOL_BLOCKED
    }

    private static final class SpawnPass {
        private boolean lowPopulation;
        private int spawned;
        private ResourceLocation species;
    }

    private record Candidate(ResourceLocation species, double weight) {}

    private static boolean openWater(ServerLevel level, BlockPos surface) {
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                BlockPos pos = surface.offset(dx, 0, dz);
                if (!pos.equals(FishPopulation.waterSurface(level, pos.getX(), pos.getZ()))) return false;
            }
        }
        return level.getFluidState(surface.below()).is(FluidTags.WATER)
                && level.getFluidState(surface.below(2)).is(FluidTags.WATER);
    }

    private static boolean visible(ServerLevel level, BlockPos pos, int depth) {
        Vec3 target = Vec3.atCenterOf(pos);
        for (ServerPlayer player : level.players()) {
            if (!player.getChunkTrackingView().contains(pos.getX() >> 4, pos.getZ() >> 4)) continue;
            Vec3 eye = player.getEyePosition();
            double distanceSquared = eye.distanceToSqr(target);
            if (distanceSquared > 16 && player.getLookAngle().dot(target.subtract(eye)) < 0) continue;
            if (depth >= 2 && distanceSquared > 24 * 24) continue;
            boolean clear = BlockGetter.traverseBlocks(eye, target, level, (world, rayPos) -> {
                if (!world.hasChunkAt(rayPos) || world.getBlockState(rayPos).isSolidRender(world, rayPos)) return false;
                return null;
            }, world -> true);
            if (clear) return true;
        }
        return false;
    }

    private static boolean hasPlayerSpace(ServerLevel level, BlockPos pos) {
        Vec3 spawn = Vec3.atCenterOf(pos);
        int radiusSquared = PLAYER_RADIUS * PLAYER_RADIUS;
        for (ServerPlayer player : level.players()) {
            if (player.isSpectator() || player.distanceToSqr(spawn) > radiusSquared) continue;
            var nearby = level.getEntitiesOfClass(AbstractFish.class, new AABB(player.blockPosition()).inflate(PLAYER_RADIUS),
                    fish -> fish.isAlive() && fish.distanceToSqr(player) <= radiusSquared);
            if (nearby.size() >= PLAYER_LIMIT) return false;
        }
        return true;
    }
}

package net.syrupstudios.fih;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.animal.AbstractFish;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.saveddata.SavedData;

public final class FishPopulation extends SavedData {
    static final int REGION_SIZE = 64;
    private static final int SAMPLE_STEP = 8;
    private static final int SAMPLES_PER_AXIS = REGION_SIZE / SAMPLE_STEP;
    private static final int SAMPLE_COUNT = SAMPLES_PER_AXIS * SAMPLES_PER_AXIS;
    private static final int MIN_CAPACITY = 8;
    private static final int WATER_CAPACITY = 24;
    private static final double RECOVERY_EPSILON = 0.01;
    private static final int MAX_CAPACITY = 64;
    private static final Factory<FishPopulation> FACTORY = new Factory<>(FishPopulation::new, FishPopulation::load, null);
    private final Map<Long, Region> regions = new HashMap<>();

    record Stock(int capacity, double count) {}
    private record Region(Map<ResourceLocation, Stock> stocks, long lastUpdate) {}

    public static boolean enabled(ServerLevel level) {
        return level.getGameRules().getInt(FihGameRules.FISH_POPULATION) > 0;
    }

    static long regionAt(BlockPos pos) {
        return ChunkPos.asLong(Math.floorDiv(pos.getX(), REGION_SIZE), Math.floorDiv(pos.getZ(), REGION_SIZE));
    }

    private static FishPopulation get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(FACTORY, "fih_fish_population");
    }

    public static void take(AbstractFish fish) {
        if (!(fish.level() instanceof ServerLevel level) || !enabled(level)) return;
        ResourceLocation species = BuiltInRegistries.ENTITY_TYPE.getKey(fish.getType());
        if (FishDefinitions.population(species) == null) return;
        var home = ((FishHomeAccess) fish).fih$fishHome();
        if (home == null) {
            get(level).change(level, regionAt(fish.blockPosition()), fish.blockPosition(), species, -1, 0);
        } else {
            ServerLevel homeLevel = level.getServer().getLevel(ResourceKey.create(Registries.DIMENSION, home.dimension()));
            if (homeLevel != null) get(homeLevel).change(homeLevel, home.region(), null, species, -1, home.capacity());
        }
    }

    public static void release(AbstractFish fish) {
        if (!(fish.level() instanceof ServerLevel level) || !enabled(level) || level.getEntity(fish.getUUID()) != fish) return;
        ResourceLocation species = BuiltInRegistries.ENTITY_TYPE.getKey(fish.getType());
        ((FishHomeAccess) fish).fih$setFishHome(null);
        if (FishDefinitions.population(species) != null) {
            get(level).change(level, regionAt(fish.blockPosition()), fish.blockPosition(), species, 1, 0);
        }
    }

    static Map<ResourceLocation, Stock> stocks(ServerLevel level, long key, BlockPos surface) {
        var stocks = get(level).recover(level, key);
        addHabitatStocks(level, key, surface, stocks);
        return stocks;
    }

    private void change(ServerLevel level, long key, BlockPos reference, ResourceLocation species, int amount, int homeCapacity) {
        Map<ResourceLocation, Stock> stocks = recover(level, key);
        if (amount < 0 && !stocks.containsKey(species)) {
            if (homeCapacity > 0) stocks.put(species, new Stock(homeCapacity, homeCapacity));
            addHabitatStocks(level, key, reference, stocks);
        }
        Stock stock = stocks.get(species);
        if (stock == null) return;
        double count = Math.clamp(stock.count() + amount, 0, stock.capacity());
        if (count != stock.count()) {
            stocks.put(species, new Stock(stock.capacity(), count));
            store(key, stocks, level.getGameTime());
        }
    }

    private Map<ResourceLocation, Stock> recover(ServerLevel level, long key) {
        Region region = regions.get(key);
        if (region == null) return new HashMap<>();
        long now = level.getGameTime();
        long elapsed = Math.max(0, now - region.lastUpdate());
        Map<ResourceLocation, Stock> stocks = new HashMap<>(region.stocks());
        if (now == region.lastUpdate()) return stocks;
        int defaultTicks = Math.max(1, level.getGameRules().getInt(FihGameRules.FISH_RECOVERY_TICKS));
        stocks.replaceAll((species, stock) -> {
            var population = FishDefinitions.population(species);
            double tau = population == null || population.recoveryDays() == null
                    ? defaultTicks : 24000.0 * population.recoveryDays();
            double count = stock.capacity() - (stock.capacity() - stock.count()) * Math.exp(-elapsed / tau);
            return new Stock(stock.capacity(), count);
        });
        if (isRecovered(stocks) || stocks.entrySet().stream().anyMatch(entry ->
                entry.getValue().count() - region.stocks().get(entry.getKey()).count() > RECOVERY_EPSILON)) {
            store(key, stocks, now);
        }
        return stocks;
    }

    private static boolean isRecovered(Map<ResourceLocation, Stock> stocks) {
        return stocks.values().stream().allMatch(stock -> stock.count() >= 0.99 * stock.capacity());
    }

    private void store(long key, Map<ResourceLocation, Stock> stocks, long now) {
        if (isRecovered(stocks)) {
            if (regions.remove(key) != null) setDirty();
            stocks.replaceAll((species, stock) -> new Stock(stock.capacity(), stock.capacity()));
        } else {
            regions.put(key, new Region(Map.copyOf(stocks), now));
            setDirty();
        }
    }

    private static void addHabitatStocks(ServerLevel level, long key, BlockPos reference, Map<ResourceLocation, Stock> stocks) {
        int baseX = ChunkPos.getX(key) * REGION_SIZE;
        int baseZ = ChunkPos.getZ(key) * REGION_SIZE;
        Map<ResourceLocation, Integer> wetSamples = new HashMap<>();
        var species = FishDefinitions.species();
        for (int dx = SAMPLE_STEP / 2; dx < REGION_SIZE; dx += SAMPLE_STEP) {
            for (int dz = SAMPLE_STEP / 2; dz < REGION_SIZE; dz += SAMPLE_STEP) {
                BlockPos surface = waterSurface(level, baseX + dx, baseZ + dz);
                if (surface == null) continue;
                for (var id : species) {
                    if (!stocks.containsKey(id) && FishDefinitions.allowsHabitat(id, level, surface)) {
                        wetSamples.merge(id, 1, Integer::sum);
                    }
                }
            }
        }
        // A small lake can fall between all fixed sample points.
        BlockPos fallback = reference == null ? null : waterSurface(level, reference.getX(), reference.getZ());
        if (fallback != null) {
            for (var id : species) {
                if (!stocks.containsKey(id) && FishDefinitions.allowsHabitat(id, level, fallback)) wetSamples.putIfAbsent(id, 0);
            }
        }
        wetSamples.forEach((id, samples) -> {
            var population = FishDefinitions.population(id);
            if (population == null) return;
            double wetFraction = (double) samples / SAMPLE_COUNT;
            // Small water bodies need enough stock to support a group of fish.
            long weightedCapacity = Math.round(population.capacityWeight() * (MIN_CAPACITY + WATER_CAPACITY * wetFraction));
            int capacity = (int) Math.clamp(weightedCapacity, 1, MAX_CAPACITY);
            stocks.put(id, new Stock(capacity, capacity));
        });
    }

    static BlockPos waterSurface(ServerLevel level, int x, int z) {
        if (!level.hasChunk(x >> 4, z >> 4)) return null;
        int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        BlockPos above = new BlockPos(x, y, z);
        BlockPos surface = above.below();
        return level.canSeeSky(above) && level.getFluidState(surface).is(FluidTags.WATER) ? surface : null;
    }

    private static FishPopulation load(CompoundTag tag, HolderLookup.Provider registries) {
        FishPopulation data = new FishPopulation();
        ListTag regions = tag.getList("regions", Tag.TAG_COMPOUND);
        for (int i = 0; i < regions.size(); i++) {
            CompoundTag entry = regions.getCompound(i);
            CompoundTag capacities = entry.getCompound("capacities");
            CompoundTag counts = entry.getCompound("stocks");
            Map<ResourceLocation, Stock> stocks = new HashMap<>();
            for (String id : capacities.getAllKeys()) {
                ResourceLocation species = ResourceLocation.tryParse(id);
                int capacity = capacities.getInt(id);
                if (species == null || capacity <= 0) continue;
                float count = counts.contains(id, Tag.TAG_ANY_NUMERIC) ? counts.getFloat(id) : capacity;
                stocks.put(species, new Stock(capacity, Float.isFinite(count) ? Math.clamp(count, 0, capacity) : capacity));
            }
            if (!isRecovered(stocks)) {
                data.regions.put(entry.getLong("region"), new Region(Map.copyOf(stocks), entry.getLong("last_update")));
            }
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag entries = new ListTag();
        regions.forEach((key, region) -> {
            CompoundTag entry = new CompoundTag();
            entry.putLong("region", key);
            entry.putLong("last_update", region.lastUpdate());
            CompoundTag capacities = new CompoundTag();
            CompoundTag counts = new CompoundTag();
            region.stocks().forEach((species, stock) -> {
                capacities.putInt(species.toString(), stock.capacity());
                counts.putFloat(species.toString(), (float) stock.count());
            });
            entry.put("capacities", capacities);
            entry.put("stocks", counts);
            entries.add(entry);
        });
        tag.put("regions", entries);
        return tag;
    }
}

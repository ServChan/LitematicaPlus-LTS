package org.lts.litematicaplus.tool;

import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.attribute.EnvironmentAttributeReader;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.lts.litematicaplus.materials.MaterialList;
import org.lts.litematicaplus.world.PlacementVolume;

final class PlannedSupport implements LevelReader {
    private static final int MAX_STEPS = 12;

    private record Step(BlockPos pos, Item item, long count) {}

    private final ClientLevel world;
    private final PlacementVolume volume;
    private final CollisionContext collision;
    private final Reference2LongMap<Item> carried;
    private final boolean infinite;
    private final Reference2LongOpenHashMap<Item> reserved = new Reference2LongOpenHashMap<>();
    private final Map<BlockPos, BlockState> placed = new HashMap<>();
    private final List<Step> steps = new ArrayList<>();
    private final Set<BlockPos> resolving = new HashSet<>();
    private int checks;

    PlannedSupport(ClientLevel world, LocalPlayer player, PlacementVolume volume, Reference2LongMap<Item> carried) {
        this.world = world;
        this.volume = volume;
        this.collision = CollisionContext.placementContext(player);
        this.carried = carried;
        this.infinite = player.hasInfiniteMaterials();
    }

    boolean supports(BlockPos pos, BlockState target) {
        try {
            if (!this.world.isLoaded(pos)) {
                return false;
            }
            if (EasyPlace.hasWorldSupport(this.world, pos, target)) {
                return true;
            }
            Item item = InventoryHelper.itemFor(target);
            long count = MaterialList.countOf(target);
            if (!hasStock(item, count)) {
                return false;
            }
            this.reserved.put(item, count);
            this.resolving.add(pos.immutable());
            return EasyPlace.hasWorldSupport(this, pos, target);
        } catch (RuntimeException exception) {
            return false;
        } finally {
            this.checks = 0;
            this.resolving.clear();
            this.reserved.clear();
            this.placed.clear();
            this.steps.clear();
        }
    }

    private boolean hasStock(Item item, long count) {
        return this.infinite || this.carried.getLong(item) - this.reserved.getLong(item) >= count;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        BlockState previous = this.placed.get(pos);
        if (previous != null) {
            return previous;
        }
        BlockState actual = this.world.getBlockState(pos);
        if (!actual.canBeReplaced() || this.resolving.contains(pos) || this.checks >= MAX_STEPS
                || !this.world.isLoaded(pos) || this.world.isOutsideBuildHeight(pos)
                || !this.world.getWorldBorder().isWithinBounds(pos)) {
            return actual;
        }
        BlockState expected = this.volume.stateAt(pos.getX(), pos.getY(), pos.getZ());
        if (expected == actual || MaterialList.itemOf(expected) == Items.AIR
                || !expected.getFluidState().equals(actual.getFluidState())) {
            return actual;
        }
        BlockState base = PlacementSolver.baseState(expected);
        Item item = InventoryHelper.itemFor(base);
        long count = MaterialList.countOf(base);
        if (!(item instanceof BlockItem) || !hasStock(item, count) || !this.world.isUnobstructed(base, pos, this.collision)) {
            return actual;
        }

        this.checks++;
        BlockPos key = pos.immutable();
        int checkpoint = this.steps.size();
        this.resolving.add(key);
        this.reserved.addTo(item, count);
        boolean supported = EasyPlace.hasWorldSupport(this.world, key, base)
                || EasyPlace.hasWorldSupport(this, key, base);
        this.resolving.remove(key);
        if (!supported) {
            this.reserved.addTo(item, -count);
            while (this.steps.size() > checkpoint) {
                Step step = this.steps.removeLast();
                this.placed.remove(step.pos());
                this.reserved.addTo(step.item(), -step.count());
            }
            return actual;
        }
        this.placed.put(key, base);
        this.steps.add(new Step(key, item, count));
        return base;
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return this.world.getFluidState(pos);
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return this.world.getBlockEntity(pos);
    }

    @Override
    public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load) {
        return this.world.getChunk(x, z, status, load);
    }

    @Override
    public boolean hasChunk(int x, int z) {
        return this.world.getChunkSource().hasChunk(x, z);
    }

    @Override
    public int getHeight(Heightmap.Types type, int x, int z) {
        return this.world.getHeight(type, x, z);
    }

    @Override
    public int getSkyDarken() {
        return this.world.getSkyDarken();
    }

    @Override
    public BiomeManager getBiomeManager() {
        return this.world.getBiomeManager();
    }

    @Override
    public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) {
        return this.world.getUncachedNoiseBiome(x, y, z);
    }

    @Override
    public boolean isClientSide() {
        return this.world.isClientSide();
    }

    @Override
    public int getSeaLevel() {
        return this.world.getSeaLevel();
    }

    @Override
    public DimensionType dimensionType() {
        return this.world.dimensionType();
    }

    @Override
    public RegistryAccess registryAccess() {
        return this.world.registryAccess();
    }

    @Override
    public FeatureFlagSet enabledFeatures() {
        return this.world.enabledFeatures();
    }

    @Override
    public EnvironmentAttributeReader environmentAttributes() {
        return this.world.environmentAttributes();
    }

    @Override
    public LevelLightEngine getLightEngine() {
        return this.world.getLightEngine();
    }

    @Override
    public WorldBorder getWorldBorder() {
        return this.world.getWorldBorder();
    }

    @Override
    public List<VoxelShape> getEntityCollisions(Entity entity, AABB box) {
        return this.world.getEntityCollisions(entity, box);
    }
}

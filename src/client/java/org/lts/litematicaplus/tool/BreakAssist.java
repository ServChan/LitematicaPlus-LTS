package org.lts.litematicaplus.tool;

import java.util.Set;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lts.litematicaplus.LitematicaPlusClient;
import org.lts.litematicaplus.LitematicaPlusConfig;
import org.lts.litematicaplus.engine.GhostEngine;
import org.lts.litematicaplus.engine.PlacementRuntime;
import org.lts.litematicaplus.util.Notify;
import org.lts.litematicaplus.verify.MismatchType;
import org.lts.litematicaplus.verify.StateComparator;

public final class BreakAssist {
    private static final Set<Block> TERRAIN = Set.of(Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.COARSE_DIRT, Blocks.DIRT_PATH);
    private static final int TERRAIN_MAX_TICKS = 40;
    private static final int GENERAL_MAX_TICKS = 600;
    private static final int GENERAL_GRACE_TICKS = 20;
    private static Job activeJob;
    private static boolean bypassGuard;

    private record Job(LocalPlayer player, ClientLevel level, BlockPos pos, BlockState original, BlockState target,
                       BooleanSupplier permitted, Runnable finished) {}

    private BreakAssist() {
    }

    public static void clear() {
        activeJob = null;
        bypassGuard = false;
    }

    public static boolean clearing(BlockPos pos) {
        return activeJob != null && activeJob.pos().equals(pos);
    }

    public static boolean eligible(ClientLevel level, BlockPos pos, BlockState world, BlockState target,
            LitematicaPlusConfig config) {
        if (target.isAir() || world.isAir() || world.getBlock() instanceof LiquidBlock) {
            return false;
        }
        if (UtilityBlocks.keep(world.getBlock(), level.getBlockEntity(pos))) {
            return false;
        }
        if (config.easyPlaceSubstitutes && Substitutes.accepts(target, world)) {
            return false;
        }
        if (config.soilInterchangeable && StateComparator.isSoil(PlacementSolver.baseState(target).getBlock())
                && StateComparator.isSoil(world.getBlock())) {
            return false;
        }
        if (config.looseBlocks && StateComparator.get().sameGroup(PlacementSolver.baseState(target).getBlock(),
                world.getBlock())) {
            target = StateComparator.transferProperties(target, world.getBlock());
        }
        Block wanted = PlacementSolver.baseState(target).getBlock();
        if (config.terrainAutoReplace && world.getBlock() != wanted && TERRAIN.contains(world.getBlock())
                && TERRAIN.contains(wanted)) {
            return true;
        }
        if (!config.breakWrongBlocks || !structurallyWrong(target, world)) {
            return false;
        }
        return world.getDestroySpeed(level, pos) >= 0.0F && !UtilityBlocks.keep(world.getBlock(), level.getBlockEntity(pos));
    }

    static boolean structurallyWrong(BlockState target, BlockState world) {
        Block wanted = PlacementSolver.baseState(target).getBlock();
        if (wanted != world.getBlock()) {
            return true;
        }
        if (wanted instanceof SlabBlock) {
            SlabType type = target.getValue(BlockStateProperties.SLAB_TYPE);
            return type != SlabType.DOUBLE && world.getValue(BlockStateProperties.SLAB_TYPE) != type;
        }
        return !PlacementSolver.orientationMatches(world, PlacementSolver.baseState(target));
    }

    public static boolean active() {
        return activeJob != null;
    }

    public static boolean busy(Minecraft minecraft) {
        if (active()) {
            return true;
        }
        return minecraft.gameMode != null && minecraft.gameMode.isDestroying() && minecraft.options.keyAttack.isDown();
    }

    public static void yieldTo(Minecraft minecraft) {
        Job job = activeJob;
        if (job == null) {
            return;
        }
        boolean same = minecraft.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && job.pos().equals(hit.getBlockPos());
        activeJob = null;
        bypassGuard = false;
        if (!same) {
            stop(minecraft, job);
        }
    }

    static boolean start(Minecraft minecraft, BlockPos pos, BlockState original, BlockState target,
            BooleanSupplier permitted, Runnable finished) {
        if (activeJob != null || !permitted.getAsBoolean()) {
            return false;
        }
        Job job = new Job(minecraft.player, minecraft.level, pos.immutable(), original, target, permitted, finished);
        if (!eligible(job.level(), job.pos(), original, target, LitematicaPlusConfig.current())
                || job.level().getBlockState(job.pos()) != original) {
            return false;
        }
        activeJob = job;
        try {
            return begin(minecraft, job);
        } catch (RuntimeException exception) {
            abort(minecraft, job, exception);
            return false;
        }
    }

    private static boolean begin(Minecraft minecraft, Job job) {
        LocalPlayer player = job.player();
        BlockPos pos = job.pos();
        Direction face = Direction.getApproximateNearest(player.getEyePosition().subtract(Vec3.atCenterOf(pos)));
        if (!player.hasInfiniteMaterials()) {
            ToolSwitcher.switchFor(minecraft, pos, true);
        }
        bypassGuard = true;
        try {
            if (!minecraft.gameMode.startDestroyBlock(pos, face)) {
                activeJob = null;
                return false;
            }
        } finally {
            bypassGuard = false;
        }
        int maxTicks = TERRAIN_MAX_TICKS;
        if (!TERRAIN.contains(job.original().getBlock())) {
            float progress = job.original().getDestroyProgress(player, job.level(), pos);
            maxTicks = progress <= 0.0F ? GENERAL_MAX_TICKS
                    : Math.min(GENERAL_MAX_TICKS, (int) Math.ceil(1.0F / progress) + GENERAL_GRACE_TICKS);
        }
        Notify.actionBar("litematicaplus.message.clearing", job.original().getBlock().getName());
        int budget = maxTicks;
        if (TickQueue.after(1, () -> step(minecraft, job, face, budget))) {
            return true;
        }
        cancel(minecraft, job);
        return false;
    }

    private static void stop(Minecraft minecraft, Job job) {
        if (minecraft.player == job.player() && minecraft.level == job.level() && minecraft.gameMode != null) {
            minecraft.gameMode.stopDestroyBlock();
        }
    }

    private static void cancel(Minecraft minecraft, Job job) {
        if (activeJob == job) {
            activeJob = null;
            stop(minecraft, job);
        }
    }

    private static void abort(Minecraft minecraft, Job job, RuntimeException exception) {
        LitematicaPlusClient.LOGGER.error("Could not clear the wrong block at {}", job.pos(), exception);
        try {
            cancel(minecraft, job);
        } catch (RuntimeException stopFailure) {
            LitematicaPlusClient.LOGGER.debug("Could not stop breaking after a failure", stopFailure);
        }
    }

    public static boolean bypassGuard() {
        return bypassGuard;
    }

    private static void step(Minecraft minecraft, Job job, Direction face, int ticksLeft) {
        if (activeJob != job) {
            return;
        }
        try {
            advance(minecraft, job, face, ticksLeft);
        } catch (RuntimeException exception) {
            abort(minecraft, job, exception);
        }
    }

    private static void advance(Minecraft minecraft, Job job, Direction face, int ticksLeft) {
        if (!job.permitted().getAsBoolean()) {
            cancel(minecraft, job);
            return;
        }
        ClientLevel level = job.level();
        LocalPlayer player = job.player();
        BlockPos pos = job.pos();
        BlockState current = level.getBlockState(pos);
        if (current.isAir()) {
            activeJob = null;
            job.finished().run();
            return;
        }
        if (current != job.original() || !eligible(level, pos, current, job.target(), LitematicaPlusConfig.current())) {
            cancel(minecraft, job);
            return;
        }
        if (ticksLeft <= 0) {
            cancel(minecraft, job);
            Notify.actionBar("litematicaplus.message.clear_timeout");
            return;
        }
        bypassGuard = true;
        try {
            minecraft.gameMode.continueDestroyBlock(pos, face);
        } finally {
            bypassGuard = false;
        }
        player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
        if (!TickQueue.after(1, () -> step(minecraft, job, face, ticksLeft - 1))) {
            cancel(minecraft, job);
        }
    }

    public static boolean guardBlocks(Minecraft minecraft, BlockPos pos) {
        if (org.lts.litematicaplus.compat.WorkshopInput.active()) return false;
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        if (bypassGuard || !config.excavationGuard || !config.easyPlaceEnabled || !config.renderEnabled
                || minecraft.level == null) {
            return false;
        }
        GhostEngine engine = GhostEngine.get();
        boolean anyEnabled = false;
        boolean inside = false;
        for (PlacementRuntime runtime : engine.runtimes()) {
            if (runtime.volume() == null || !runtime.placement().enabled()) {
                continue;
            }
            anyEnabled = true;
            if (runtime.volume().paletteIndexAt(pos.getX(), pos.getY(), pos.getZ()) >= 0) {
                inside = true;
            }
        }
        if (!inside) {
            if (config.excavationGuardOutside && anyEnabled
                    && !EasyPlace.isInteractable(minecraft.level, pos, minecraft.level.getBlockState(pos))) {
                hint(config, "litematicaplus.message.guard_outside");
                return true;
            }
            return false;
        }
        if (config.excavationGuardCorrect) {
            BlockState expected = engine.schematicStateAt(pos.getX(), pos.getY(), pos.getZ());
            if (expected != null && !expected.isAir()
                    && engine.categoryAt(pos.getX(), pos.getY(), pos.getZ()) == MismatchType.CORRECT) {
                hint(config, "litematicaplus.message.guard_correct");
                return true;
            }
        }
        return false;
    }

    private static void hint(LitematicaPlusConfig config, String key) {
        if (config.excavationGuardHint) {
            Notify.actionBar(key);
        }
    }

    static boolean aboutToBreak(ItemStack stack) {
        return stack.isDamageableItem() && stack.getMaxDamage() - stack.getDamageValue() <= 1;
    }

    static int bestToolSlot(Inventory inventory, BlockState state) {
        ItemStack current = inventory.getSelectedItem();
        float bestSpeed = speed(current, state);
        int best = -1;
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || stack == current || aboutToBreak(stack)) {
                continue;
            }
            float speed = speed(stack, state);
            if (speed > bestSpeed) {
                bestSpeed = speed;
                best = slot;
            }
        }
        return best;
    }

    private static float speed(ItemStack stack, BlockState state) {
        if (state.requiresCorrectToolForDrops() && !stack.isCorrectToolForDrops(state)) {
            return -1.0F;
        }
        return stack.getDestroySpeed(state);
    }
}

package org.lts.litematicaplus.tool;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.FireworkRocketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.PlaceOnWaterBlockItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.CakeBlock;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DragonEggBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.lts.litematicaplus.LitematicaPlusConfig;
import org.lts.litematicaplus.compat.InventoryLocks;
import org.lts.litematicaplus.engine.GhostEngine;
import org.lts.litematicaplus.engine.PlacementRuntime;
import org.lts.litematicaplus.materials.MaterialList;
import org.lts.litematicaplus.util.Notify;
import org.lts.litematicaplus.verify.MismatchType;
import org.lts.litematicaplus.verify.StateComparator;
import org.lts.litematicaplus.world.PlacementVolume;

public final class EasyPlace {
    public enum Outcome {
        ACTED,
        SKIPPED,
        FAILED
    }

    private enum Source {
        MANUAL, RETRY, PRINTER
    }

    private enum Step {
        NONE,
        FOLLOW_UP,
        PLACE,
        BREAK
    }

    private record Unsolved(BlockState target, Item item, long signature, long until) {
    }

    private record ActionContext(LocalPlayer player, ClientLevel level, PlacementRuntime runtime,
                                 PlacementVolume volume, BlockPos pos, BlockState target, Source source,
                                 BooleanSupplier permitted) {
        boolean valid(Minecraft minecraft) {
            LitematicaPlusConfig config = LitematicaPlusConfig.current();
            if (minecraft.player != player || minecraft.level != level || !TickQueue.worldReady(minecraft)
                    || !config.renderEnabled || source != Source.PRINTER && !config.easyPlaceEnabled
                    || !permitted.getAsBoolean() || !player.mayBuild() || player.isFallFlying() || player.isUsingItem()
                    || player.containerMenu != player.inventoryMenu || !player.inventoryMenu.getCarried().isEmpty()
                    || ToolController.get().holdingTool(minecraft) || !level.isLoaded(pos)
                    || !level.getWorldBorder().isWithinBounds(pos) || !level.mayInteract(player, pos)
                    || !player.isWithinBlockInteractionRange(pos, 0.0)) {
                return false;
            }
            return runtime.hasCurrentVolume() && runtime.volume() == volume
                    && GhostEngine.get().runtimeAt(pos.getX(), pos.getY(), pos.getZ()) == runtime
                    && volume.stateAt(pos.getX(), pos.getY(), pos.getZ()) == target;
        }
    }

    private static final BooleanSupplier PERMITTED = () -> true;

    private static final int RESTRICT_MARGIN = 2;
    private static final int POSITION_COOLDOWN_TICKS = 6;
    private static final int HEAD_YAW_LEAD_TICKS = 2;
    private static final int RETRY_ATTEMPTS = 8;
    private static final int RETRY_WAIT_TICKS = 10;
    private static final int UNSOLVED_TICKS = 20;
    private static final int REQUEST_TICKS = 20;
    private static final Map<BlockPos, Long> RECENT = new HashMap<>();
    private static final Map<BlockPos, Unsolved> UNSOLVED = new HashMap<>();
    private static long globalReadyTick;
    private static boolean sessionConsumed;
    private static boolean sessionPlaced;
    private static boolean requested;
    private static long requestedTick;
    private static boolean idle = true;
    private static long lastFakeTick = Long.MIN_VALUE / 2;
    private static ClientLevel lastLevel;

    private EasyPlace() {
    }

    public static void tick(Minecraft minecraft) {
        if (minecraft.level != lastLevel) {
            if (lastLevel != null) {
                reset();
            }
            lastLevel = minecraft.level;
        }
        if (minecraft.level == null || minecraft.player == null) {
            if (!idle) {
                reset();
                idle = true;
            }
            return;
        }
        idle = false;
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        boolean down = minecraft.options.keyUse.isDown();
        if (StripLogs.tick(minecraft)) {
            requested = false;
            if (!down) {
                sessionConsumed = false;
                sessionPlaced = false;
            }
            return;
        }
        boolean wanted = requested || down && sessionConsumed && config.easyPlaceHold;
        boolean waiting = cooling() || BreakAssist.busy(minecraft);
        boolean keep = requested && waiting && TickQueue.now() - requestedTick < REQUEST_TICKS && active(config)
                && minecraft.gui.screen() == null && !ToolController.get().holdingTool(minecraft);
        requested = false;
        if (wanted && active(config) && !minecraft.player.isFallFlying() && minecraft.gui.screen() == null
                && !waiting && !ToolController.get().holdingTool(minecraft) && (config.easyPlaceHold || !sessionPlaced)) {
            act(minecraft, config);
        }
        requested = keep;
        if (!down) {
            sessionConsumed = false;
            sessionPlaced = false;
        }
    }

    public static void dropRequest() {
        StripLogs.clear();
        requested = false;
    }

    private static boolean active(LitematicaPlusConfig config) {
        return config.easyPlaceEnabled && config.renderEnabled;
    }

    private static void act(Minecraft minecraft, LitematicaPlusConfig config) {
        if (config.entityPlacement && EntityAssist.tryHandle(minecraft)) {
            sessionPlaced = true;
            return;
        }
        GhostRaycast.Hit hit = findTarget(minecraft);
        if (hit != null) {
            sessionPlaced = true;
            attempt(minecraft, hit, config, Source.MANUAL);
        }
    }

    public static void reset() {
        RECENT.clear();
        UNSOLVED.clear();
        globalReadyTick = 0L;
        sessionConsumed = false;
        sessionPlaced = false;
        requested = false;
        TickQueue.clear();
        LookLock.clear();
        NoteTuner.clear();
        FollowUps.clear();
        StripLogs.clear();
        BreakAssist.clear();
        BlockEntityAssist.clear();
        EntityAssist.clear();
    }

    public static void markPlacement(Minecraft minecraft, BlockPos pos) {
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        int jitter = config.easyPlaceJitter ? ThreadLocalRandom.current().nextInt(0, 2) : 0;
        globalReadyTick = Math.max(globalReadyTick, TickQueue.now() + config.placementDelayTicks() + jitter);
        if (RECENT.size() > 256) {
            long now = TickQueue.now();
            RECENT.values().removeIf(until -> until < now);
        }
        RECENT.put(pos.immutable(), TickQueue.now() + POSITION_COOLDOWN_TICKS + FollowUps.latencyTicks(minecraft));
    }

    public static void hold(int ticks) {
        globalReadyTick = Math.max(globalReadyTick, TickQueue.now() + ticks);
    }

    public static boolean cooling() {
        return TickQueue.now() < globalReadyTick;
    }

    private static boolean recentlyClicked(BlockPos pos) {
        Long until = RECENT.get(pos);
        return until != null && until >= TickQueue.now();
    }

    public static boolean onUse(Minecraft minecraft) {
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null || minecraft.gameMode == null) {
            return false;
        }
        if (player.isSpectator() || !player.mayBuild()) {
            return false;
        }
        if (player.isFallFlying()) {
            sessionConsumed = false;
            return restricted(minecraft, Guard.select(config, false));
        }
        if (!active(config)) {
            return restricted(minecraft, Guard.select(config, false));
        }
        if (StripLogs.busy()) {
            return true;
        }
        if (config.easyPlaceAllowInteraction && !sessionConsumed && interacting(minecraft) && !itemStateAimed(minecraft)) {
            return false;
        }
        boolean target = config.entityPlacement && EntityAssist.hasTarget(minecraft)
                || findTarget(minecraft) != null;
        if (target) {
            sessionConsumed = true;
            requested = true;
            requestedTick = TickQueue.now();
            return true;
        }
        if (sessionConsumed) {
            return true;
        }
        if (interacting(minecraft)) {
            return !config.easyPlaceAllowInteraction && insideAnyPlacement(((BlockHitResult) minecraft.hitResult).getBlockPos());
        }
        return restricted(minecraft, Guard.select(config, true));
    }

    public static boolean onPick(Minecraft minecraft) {
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        if (!config.pickBlockEnabled || !config.renderEnabled || minecraft.player == null
                || minecraft.player.isSpectator()) {
            return false;
        }
        GhostRaycast.Hit hit = GhostRaycast.trace(minecraft, candidate -> candidate.type() == MismatchType.MISSING
                && InventoryHelper.itemFor(candidate.state()) != Items.AIR);
        if (hit == null) {
            return false;
        }
        Item item = InventoryHelper.itemFor(hit.state());
        if (!InventoryHelper.ensureInHand(minecraft, item)) {
            Notify.actionBar("litematicaplus.message.item_missing", new ItemStack(item).getHoverName());
        }
        return true;
    }

    public static GhostRaycast.Hit findTarget(Minecraft minecraft) {
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        return GhostRaycast.tracePreferred(minecraft, hit -> {
            Step step = actionableStep(minecraft, hit, config, Source.MANUAL);
            if (step == Step.NONE) {
                return GhostRaycast.Priority.SKIP;
            }
            return step == Step.PLACE && resolveItem(minecraft, hit.state(), config, Source.MANUAL) == Items.AIR
                    ? GhostRaycast.Priority.FALLBACK : GhostRaycast.Priority.PREFERRED;
        });
    }

    private static Step actionableStep(Minecraft minecraft, GhostRaycast.Hit hit, LitematicaPlusConfig config,
            Source source) {
        ClientLevel level = minecraft.level;
        if (level == null || recentlyClicked(hit.pos()) || BreakAssist.clearing(hit.pos())) {
            return Step.NONE;
        }
        return classify(minecraft, level, hit.pos(), hit.state(), level.getBlockState(hit.pos()), config, source);
    }

    private static Step classify(Minecraft minecraft, ClientLevel level, BlockPos pos, BlockState target, BlockState world,
            LitematicaPlusConfig config, Source source) {
        // StripLogs never modifies a pre-existing donor log. This is not a
        // blanket prohibition on replacing another wrong block with a ready item.
        if (source != Source.PRINTER && config.easyPlaceStripLogs && !world.canBeReplaced()) {
            BlockState raw = StripLogs.rawState(target);
            if (raw != null && raw.getBlock() == world.getBlock()) {
                return Step.NONE;
            }
        }
        if (config.easyPlaceFinishStates && FollowUps.next(level, pos, target, world).kind() != FollowUps.Kind.NONE) {
            return FollowUps.busy(pos) || NoteTuner.isTuning(pos) ? Step.NONE : Step.FOLLOW_UP;
        }
        // Never start destruction for a state which cannot be placed on its
        // own (e.g. piston head, upper door, head of a bed).
        Item item = InventoryHelper.itemFor(target);
        if (!(item instanceof BlockItem) || item instanceof PlaceOnWaterBlockItem
                || target.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && target.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER
                || target.hasProperty(BlockStateProperties.BED_PART)
                && target.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD
                || !supported(level, pos, target)) {
            return Step.NONE;
        }
        if (!world.canBeReplaced()) {
            return BreakAssist.eligible(level, pos, world, target, config) ? Step.BREAK : Step.NONE;
        }
        BlockState base = PlacementSolver.baseState(target);
        if (world.getBlock() == base.getBlock()) {
            return Step.NONE;
        }
        return level.isUnobstructed(base, pos, CollisionContext.placementContext(minecraft.player))
                ? Step.PLACE : Step.NONE;
    }

    static boolean supported(ClientLevel level, BlockPos pos, BlockState target) {
        try {
            return hasWorldSupport(level, pos, target);
        } catch (RuntimeException exception) {
            return true;
        }
    }

    static boolean hasWorldSupport(net.minecraft.world.level.LevelReader level, BlockPos pos, BlockState target) {
        if (target.getBlock() instanceof FallingBlock && pos.getY() > level.getMinY()
                && FallingBlock.isFree(level.getBlockState(pos.below()))) {
            return false;
        }
        return target.canSurvive(level, pos);
    }

    public static boolean isInteractable(ClientLevel level, BlockPos pos, BlockState state) {
        Block block = state.getBlock();
        return state.hasBlockEntity() || state.getMenuProvider(level, pos) != null
                || block instanceof DoorBlock || block instanceof TrapDoorBlock || block instanceof FenceGateBlock
                || block instanceof LeverBlock || block instanceof ButtonBlock || block instanceof NoteBlock
                || block instanceof RespawnAnchorBlock || block instanceof CakeBlock || block instanceof CandleCakeBlock
                || block instanceof RepeaterBlock || block instanceof DragonEggBlock;
    }

    private static boolean interacting(Minecraft minecraft) {
        if (!(minecraft.hitResult instanceof BlockHitResult blockHit) || blockHit.getType() != HitResult.Type.BLOCK
                || minecraft.player.isSecondaryUseActive()) {
            return false;
        }
        return isInteractable(minecraft.level, blockHit.getBlockPos(), minecraft.level.getBlockState(blockHit.getBlockPos()));
    }

    private static boolean itemStateAimed(Minecraft minecraft) {
        if (!LitematicaPlusConfig.current().easyPlaceFinishStates || !(minecraft.hitResult instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockPos pos = hit.getBlockPos();
        BlockState target = GhostEngine.get().schematicStateAt(pos.getX(), pos.getY(), pos.getZ());
        if (target == null || target.isAir()) {
            return false;
        }
        FollowUps.Action action = FollowUps.next(minecraft.level, pos, target, minecraft.level.getBlockState(pos));
        FollowUps.Kind kind = action.kind();
        return kind == FollowUps.Kind.IGNITE || kind == FollowUps.Kind.DOUSE || kind == FollowUps.Kind.BUCKET
                || kind == FollowUps.Kind.USE_ITEM && action.item() == Items.GLOWSTONE
                && target.getBlock() instanceof RespawnAnchorBlock;
    }

    private static boolean insideAnyPlacement(BlockPos pos) {
        return GhostEngine.get().runtimeAt(pos.getX(), pos.getY(), pos.getZ()) != null;
    }

    static void diagnose(LitematicaPlusConfig config, String key, Object... args) {
        if (config.easyPlaceDiagnostics) {
            Notify.actionBar(key, args);
        }
    }

    public static boolean ready(Minecraft minecraft) {
        return TickQueue.worldReady(minecraft) && !cooling() && !StripLogs.busy() && !BreakAssist.busy(minecraft)
                && !ToolController.get().holdingTool(minecraft);
    }

    public static Outcome actAt(Minecraft minecraft, BlockPos pos) {
        return actAt(minecraft, pos, PERMITTED);
    }

    public static Outcome actAt(Minecraft minecraft, BlockPos pos, BooleanSupplier permitted) {
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        if (!config.renderEnabled || !ready(minecraft) || !minecraft.player.mayBuild()
                || minecraft.player.isFallFlying() || !permitted.getAsBoolean()) {
            return Outcome.SKIPPED;
        }
        BlockState target = GhostEngine.get().schematicStateAt(pos.getX(), pos.getY(), pos.getZ());
        if (target == null || target.isAir()) {
            return Outcome.SKIPPED;
        }
        GhostRaycast.Hit hit = new GhostRaycast.Hit(pos.immutable(), target, MismatchType.MISSING);
        if (actionableStep(minecraft, hit, config, Source.PRINTER) == Step.NONE) {
            return Outcome.SKIPPED;
        }
        return attempt(minecraft, hit, config, Source.PRINTER, permitted) ? Outcome.ACTED : Outcome.FAILED;
    }

    /** Filter repair candidates before they take a bounded Printer search slot. */
    public static boolean printerRepairCandidate(Minecraft minecraft, BlockPos pos, BlockState target) {
        ClientLevel level = minecraft.level;
        if (level == null || !level.isLoaded(pos)) {
            return false;
        }
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        Step step = classify(minecraft, level, pos, target, level.getBlockState(pos), config, Source.PRINTER);
        return step == Step.FOLLOW_UP || step == Step.BREAK && missingReplacement(minecraft, target, config) == Items.AIR;
    }

    private static boolean attempt(Minecraft minecraft, GhostRaycast.Hit hit, LitematicaPlusConfig config,
            Source source) {
        return attempt(minecraft, hit, config, source, PERMITTED);
    }

    private static boolean attempt(Minecraft minecraft, GhostRaycast.Hit hit, LitematicaPlusConfig config,
            Source source, BooleanSupplier permitted) {
        boolean holdOnFailure = source != Source.PRINTER;
        LocalPlayer player = minecraft.player;
        ClientLevel level = minecraft.level;
        BlockPos pos = hit.pos();
        BlockState target = hit.state();
        PlacementRuntime runtime = GhostEngine.get().runtimeAt(pos.getX(), pos.getY(), pos.getZ());
        if (runtime == null) {
            return false;
        }
        ActionContext context = new ActionContext(player, level, runtime, runtime.volume(), pos.immutable(), target,
                source, permitted);
        if (!context.valid(minecraft)) {
            return false;
        }
        BlockState world = level.getBlockState(pos);
        Step step = classify(minecraft, level, pos, target, world, config, source);
        if (step == Step.FOLLOW_UP) {
            if (FollowUps.start(minecraft, pos, target, () -> context.valid(minecraft))) {
                markPlacement(minecraft, pos);
                return true;
            }
            return false;
        }
        if (step == Step.BREAK) {
            Item missing = missingReplacement(minecraft, target, config);
            if (missing != Items.AIR) {
                if (holdOnFailure) {
                    diagnose(config, "litematicaplus.message.item_missing", new ItemStack(missing).getHoverName());
                    hold(5);
                }
                return false;
            }
            markPlacement(minecraft, pos);
            return BreakAssist.start(minecraft, pos, world, target, () -> context.valid(minecraft)
                            && missingReplacement(minecraft, target, LitematicaPlusConfig.current()) == Items.AIR,
                    source == Source.PRINTER ? () -> {} : () -> retry(minecraft, context, RETRY_ATTEMPTS));
        }
        if (step != Step.PLACE) {
            return false;
        }
        if (config.easyPlaceObserverDetect && target.getBlock() instanceof ObserverBlock && !observedReady(level, pos, target)) {
            diagnose(config, "litematicaplus.message.observer_wait");
            if (holdOnFailure) {
                hold(3);
            }
            return false;
        }
        Item item = resolveItem(minecraft, target, config, source);
        if (source == Source.MANUAL && config.easyPlaceStripLogs && item != InventoryHelper.itemFor(target)) {
            BlockState raw = StripLogs.rawState(target);
            if (raw != null) {
                if (item == Items.AIR) {
                    diagnose(config, "litematicaplus.message.strip_logs_missing");
                    hold(5);
                    return false;
                }
                PlacementSolver.Plan plan = solve(player, level, item, pos, raw, config);
                if (plan == null || !plan.exact() || plan.rotate() || plan.sneak()) {
                    diagnose(config, "litematicaplus.message.easy_place_orientation");
                    hold(3);
                    return false;
                }
                return StripLogs.place(minecraft, pos, target, raw, plan);
            }
        }
        if (item == Items.AIR) {
            Item wanted = InventoryHelper.itemFor(target);
            diagnose(config, InventoryHelper.hasWithData(player.getInventory(), wanted)
                    ? "litematicaplus.message.item_has_data" : "litematicaplus.message.item_missing",
                    new ItemStack(wanted).getHoverName());
            if (holdOnFailure) {
                hold(5);
            }
            return false;
        }
        PlacementSolver.Plan plan = solve(player, level, item, pos, target, config);
        if (plan == null) {
            diagnose(config, "litematicaplus.message.easy_place_orientation");
            if (holdOnFailure) {
                hold(3);
            }
            return false;
        }
        markPlacement(minecraft, pos);
        int lead = plan.rotate() ? config.easyPlaceRotationLeadTicks : 0;
        BlockState base = PlacementSolver.baseState(target);
        boolean headYaw = base.hasProperty(BlockStateProperties.FACING) || base.hasProperty(BlockStateProperties.ORIENTATION);
        if (headYaw && (plan.rotate() || TickQueue.now() - lastFakeTick < HEAD_YAW_LEAD_TICKS)) {
            lead = Math.max(lead, HEAD_YAW_LEAD_TICKS);
        }
        if (lead > 0) {
            InventoryHelper.ensureInHand(minecraft, item);
            LookLock.lock(plan.yaw(), plan.pitch(), lead + 2);
            LookLock.sendRotation(minecraft, plan.yaw(), plan.pitch());
            hold(lead);
            if (!TickQueue.after(lead, () -> execute(minecraft, context, world, item, plan))) {
                LookLock.clear();
                if (config.easyPlaceRotationRevert) {
                    LookLock.sendRealRotation(minecraft);
                }
            }
        } else {
            execute(minecraft, context, world, item, plan);
        }
        return true;
    }

    private static PlacementSolver.Plan solve(LocalPlayer player, ClientLevel level, Item item, BlockPos pos,
            BlockState target, LitematicaPlusConfig config) {
        long signature = solveSignature(player, level, pos, config);
        Unsolved known = UNSOLVED.get(pos);
        if (known != null && known.until() >= TickQueue.now() && known.target() == target && known.item() == item
                && known.signature() == signature) {
            return null;
        }
        PlacementSolver.Plan plan = PlacementSolver.solve(player, level, new ItemStack(item), pos, target, config);
        if (plan != null) {
            UNSOLVED.remove(pos);
            return plan;
        }
        if (UNSOLVED.size() > 256) {
            long now = TickQueue.now();
            UNSOLVED.values().removeIf(entry -> entry.until() < now);
        }
        UNSOLVED.put(pos.immutable(), new Unsolved(target, item, signature, TickQueue.now() + UNSOLVED_TICKS));
        return null;
    }

    private static long solveSignature(LocalPlayer player, ClientLevel level, BlockPos pos, LitematicaPlusConfig config) {
        Vec3 eye = player.getEyePosition();
        long signature = Mth.floor(eye.x * 4.0);
        signature = signature * 31L + Mth.floor(eye.y * 4.0);
        signature = signature * 31L + Mth.floor(eye.z * 4.0);
        signature = signature * 31L + Mth.floor(player.getYRot() / 11.25F);
        signature = signature * 31L + Mth.floor(player.getXRot() / 15.0F);
        signature = signature * 31L + (player.input.keyPresses.shift() ? 1 : 0);
        signature = signature * 31L + (config.easyPlaceFakeRotation ? 1 : 0) + (config.easyPlaceAirPlacement ? 2 : 0)
                + (config.easyPlaceStrictOrientation ? 4 : 0);
        signature = signature * 31L + System.identityHashCode(level.getBlockState(pos));
        for (Direction side : Direction.values()) {
            signature = signature * 31L + System.identityHashCode(level.getBlockState(pos.relative(side)));
        }
        return signature;
    }

    /** Return a missing item, or AIR if a complete accessible replacement is available. */
    private static Item missingReplacement(Minecraft minecraft, BlockState target, LitematicaPlusConfig config) {
        LocalPlayer player = minecraft.player;
        Item primary = InventoryHelper.itemFor(target);
        Item resolved = resolveItem(minecraft, target, config, Source.RETRY);
        if (!(resolved instanceof BlockItem) || resolved instanceof PlaceOnWaterBlockItem) {
            return primary;
        }
        if (player.hasInfiniteMaterials()) {
            return Items.AIR;
        }
        if (!hasPlacementStock(player, resolved, 1, config)) {
            return resolved;
        }
        Item[] missing = {Items.AIR};
        MaterialList.requirements(target, (item, count) -> {
            Item chosen = item == primary ? resolved : item;
            if (missing[0] == Items.AIR && !hasPlacementStock(player, chosen, count, config)) {
                missing[0] = chosen;
            }
        });
        return missing[0];
    }

    private static boolean hasPlacementStock(LocalPlayer player, Item item, int count, LitematicaPlusConfig config) {
        Inventory inventory = player.getInventory();
        int slotInHand = inventory.getSelectedSlot();
        boolean canSwap = !config.hotbarSlotLocked(slotInHand) && !InventoryLocks.locked(slotInHand)
                || InventoryHelper.freeHotbarSlot(inventory, config) >= 0;
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if ((slot < Inventory.SELECTION_SIZE || canSwap && !InventoryLocks.locked(slot)) && stack.is(item)
                    && (config.easyPlaceIgnoreItemData || stack.getComponentsPatch().isEmpty())
                    && stack.isItemEnabled(player.level().enabledFeatures()) && !player.getCooldowns().isOnCooldown(stack)) {
                count -= stack.getCount();
                if (count <= 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Item resolveItem(Minecraft minecraft, BlockState target, LitematicaPlusConfig config, Source source) {
        Item item = InventoryHelper.itemFor(target);
        LocalPlayer player = minecraft.player;
        if (player.hasInfiniteMaterials() || InventoryHelper.has(player.getInventory(), item, config)) {
            return item;
        }
        if (source == Source.MANUAL && config.easyPlaceStripLogs) {
            BlockState raw = StripLogs.rawState(target);
            if (raw != null) {
                return StripLogs.hasMaterials(player, raw, config) ? raw.getBlock().asItem() : Items.AIR;
            }
        }
        Item alternative = alternativeItem(player.getInventory(), target, config);
        if (alternative != Items.AIR) {
            return alternative;
        }
        if (config.easyPlaceSubstitutes) {
            return Substitutes.find(player.getInventory(), target,
                    candidate -> InventoryHelper.has(player.getInventory(), candidate, config));
        }
        return Items.AIR;
    }

    private static Item alternativeItem(Inventory inventory, BlockState target, LitematicaPlusConfig config) {
        Block wanted = PlacementSolver.baseState(target).getBlock();
        boolean soil = config.soilInterchangeable && StateComparator.isSoil(wanted);
        if (!soil && !config.looseBlocks) {
            return Items.AIR;
        }
        StateComparator comparator = StateComparator.get();
        for (int slot = 0; slot < 36; slot++) {
            if (!(inventory.getItem(slot).getItem() instanceof BlockItem blockItem) || blockItem.getBlock() == wanted) {
                continue;
            }
            Block candidate = blockItem.getBlock();
            boolean fits = soil && StateComparator.isSoil(candidate)
                    || config.looseBlocks && comparator.sameGroup(wanted, candidate);
            if (fits && InventoryHelper.has(inventory, blockItem, config)) {
                return blockItem;
            }
        }
        return Items.AIR;
    }

    private static boolean observedReady(ClientLevel level, BlockPos pos, BlockState target) {
        BlockPos watched = pos.relative(target.getValue(BlockStateProperties.FACING));
        BlockState expected = GhostEngine.get().schematicStateAt(watched.getX(), watched.getY(), watched.getZ());
        return expected == null || expected.isAir() || level.getBlockState(watched).getBlock() == expected.getBlock();
    }

    private static void execute(Minecraft minecraft, ActionContext context, BlockState expected, Item item,
            PlacementSolver.Plan plan) {
        LocalPlayer player = context.player();
        BlockPos pos = context.pos();
        BlockState target = context.target();
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        try {
            BlockPos support = plan.click().getBlockPos();
            if (!context.valid(minecraft) || BreakAssist.busy(minecraft)
                    || minecraft.level.getBlockState(pos) != expected || !expected.canBeReplaced()
                    || !minecraft.level.isLoaded(support) || !minecraft.level.mayInteract(player, support)
                    || !player.isWithinBlockInteractionRange(support, 0.0)) {
                return;
            }
            if (!InventoryHelper.ensureInHand(minecraft, item)) {
                diagnose(config, "litematicaplus.message.item_missing", new ItemStack(item).getHoverName());
                return;
            }
            if (plan.rotate()) {
                LookLock.sendRotation(minecraft, plan.yaw(), plan.pitch());
            }
            if (plan.sneak()) {
                LookLock.sendSneak(minecraft, true);
            }
            InteractionResult result;
            try {
                result = PlacementSolver.withPlan(player, plan,
                        () -> minecraft.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, plan.click()));
            } finally {
                if (plan.sneak() && minecraft.player == player && minecraft.level == context.level()) {
                    LookLock.sendSneak(minecraft, false);
                }
            }
            if (result instanceof InteractionResult.Success) {
                player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getInteractAnimation(), false);
                BlockEntityAssist.afterPlace(minecraft, pos, target);
                if (config.easyPlaceFinishStates) {
                    FollowUps.schedule(minecraft, pos, target, () -> context.valid(minecraft));
                }
            }
        } finally {
            LookLock.clear();
            if (plan.rotate()) {
                lastFakeTick = TickQueue.now();
            }
            if (plan.rotate() && config.easyPlaceRotationRevert && minecraft.player != null) {
                LookLock.sendRealRotation(minecraft);
            }
        }
    }

    private static void retry(Minecraft minecraft, ActionContext context, int attemptsLeft) {
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        if (!context.valid(minecraft) || !minecraft.level.getBlockState(context.pos()).canBeReplaced()) {
            return;
        }
        BlockPos pos = context.pos();
        if (cooling() || StripLogs.busy() || BreakAssist.busy(minecraft)) {
            if (attemptsLeft > 1) {
                int wait = (int) Math.max(1L, Math.min(RETRY_WAIT_TICKS, globalReadyTick - TickQueue.now()));
                TickQueue.after(wait, () -> retry(minecraft, context, attemptsLeft - 1));
            }
            return;
        }
        BlockState target = context.target();
        RECENT.remove(pos);
        GhostRaycast.Hit hit = new GhostRaycast.Hit(pos, target, MismatchType.MISSING);
        if (actionableStep(minecraft, hit, config, Source.RETRY) != Step.NONE) {
            attempt(minecraft, hit, config, Source.RETRY);
        }
    }

    static boolean orientationMatches(BlockState placed, BlockState target) {
        return PlacementSolver.orientationMatches(placed, target);
    }

    enum Guard {
        OFF, PLACEMENT, AREA;

        static Guard select(LitematicaPlusConfig config, boolean easyPlaceActive) {
            if (easyPlaceActive && config.easyPlaceRestrictArea) {
                return AREA;
            }
            return config.placementRestriction ? PLACEMENT : OFF;
        }

        boolean blocks(BlockState wanted, Item held, boolean nearby) {
            if (this == OFF || wanted == null && (this != AREA || !nearby)) {
                return false;
            }
            if ((wanted == null || wanted.isAir()) && held instanceof BlockItem item
                    && UtilityBlocks.workstation(item.getBlock())) {
                return false;
            }
            return this == AREA || InventoryHelper.itemFor(wanted) != held;
        }
    }

    private static boolean restricted(Minecraft minecraft, Guard guard) {
        if (guard == Guard.OFF) {
            return false;
        }
        HitResult hit = minecraft.hitResult;
        if (!(hit instanceof BlockHitResult blockHit) || hit.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        ItemStack stack = minecraft.player.getMainHandItem();
        if (!(stack.getItem() instanceof BlockItem)) {
            if (stack.getItem() instanceof FireworkRocketItem) {
                return false;
            }
            stack = minecraft.player.getOffhandItem();
            if (!(stack.getItem() instanceof BlockItem)) {
                return false;
            }
        }
        BlockPos clicked = blockHit.getBlockPos();
        BlockState clickedState = minecraft.level.getBlockState(clicked);
        if (!minecraft.player.isShiftKeyDown() && isInteractable(minecraft.level, clicked, clickedState)) {
            return false;
        }
        BlockPos target = clickedState.canBeReplaced() ? clicked : clicked.relative(blockHit.getDirection());
        GhostEngine engine = GhostEngine.get();
        BlockState wanted = engine.schematicStateAt(target.getX(), target.getY(), target.getZ());
        boolean nearby = guard == Guard.AREA && wanted == null && nearPlacement(engine, target);
        if (!guard.blocks(wanted, stack.getItem(), nearby)) {
            return false;
        }
        Notify.actionBar(guard == Guard.AREA ? "litematicaplus.message.easy_place_restricted"
                : "litematicaplus.message.placement_restricted");
        return true;
    }

    private static boolean nearPlacement(GhostEngine engine, BlockPos pos) {
        int margin = RESTRICT_MARGIN;
        for (PlacementRuntime runtime : engine.runtimes()) {
            PlacementVolume volume = runtime.volume();
            if (volume == null || !runtime.placement().enabled()) {
                continue;
            }
            for (PlacementVolume.RegionBox box : volume.regionBoxes()) {
                if (pos.getX() >= box.minX() - margin && pos.getX() <= box.maxX() + margin
                        && pos.getY() >= box.minY() - margin && pos.getY() <= box.maxY() + margin
                        && pos.getZ() >= box.minZ() - margin && pos.getZ() <= box.maxZ() + margin) {
                    return true;
                }
            }
        }
        return false;
    }
}

package org.lts.litematicaplus.tool;

import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.BlockTransformer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockTransformers;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lts.litematicaplus.LitematicaPlusConfig;
import org.lts.litematicaplus.compat.InventoryLocks;
import org.lts.litematicaplus.engine.GhostEngine;
import org.lts.litematicaplus.engine.PlacementRuntime;
import org.lts.litematicaplus.world.PlacementVolume;

public final class StripLogs {
    private static final Map<Block, Block> SOURCES = Map.ofEntries(
            Map.entry(Blocks.STRIPPED_OAK_LOG, Blocks.OAK_LOG),
            Map.entry(Blocks.STRIPPED_OAK_WOOD, Blocks.OAK_WOOD),
            Map.entry(Blocks.STRIPPED_DARK_OAK_LOG, Blocks.DARK_OAK_LOG),
            Map.entry(Blocks.STRIPPED_DARK_OAK_WOOD, Blocks.DARK_OAK_WOOD),
            Map.entry(Blocks.STRIPPED_PALE_OAK_LOG, Blocks.PALE_OAK_LOG),
            Map.entry(Blocks.STRIPPED_PALE_OAK_WOOD, Blocks.PALE_OAK_WOOD),
            Map.entry(Blocks.STRIPPED_POPLAR_LOG, Blocks.POPLAR_LOG),
            Map.entry(Blocks.STRIPPED_POPLAR_WOOD, Blocks.POPLAR_WOOD),
            Map.entry(Blocks.STRIPPED_ACACIA_LOG, Blocks.ACACIA_LOG),
            Map.entry(Blocks.STRIPPED_ACACIA_WOOD, Blocks.ACACIA_WOOD),
            Map.entry(Blocks.STRIPPED_CHERRY_LOG, Blocks.CHERRY_LOG),
            Map.entry(Blocks.STRIPPED_CHERRY_WOOD, Blocks.CHERRY_WOOD),
            Map.entry(Blocks.STRIPPED_BIRCH_LOG, Blocks.BIRCH_LOG),
            Map.entry(Blocks.STRIPPED_BIRCH_WOOD, Blocks.BIRCH_WOOD),
            Map.entry(Blocks.STRIPPED_JUNGLE_LOG, Blocks.JUNGLE_LOG),
            Map.entry(Blocks.STRIPPED_JUNGLE_WOOD, Blocks.JUNGLE_WOOD),
            Map.entry(Blocks.STRIPPED_SPRUCE_LOG, Blocks.SPRUCE_LOG),
            Map.entry(Blocks.STRIPPED_SPRUCE_WOOD, Blocks.SPRUCE_WOOD),
            Map.entry(Blocks.STRIPPED_MANGROVE_LOG, Blocks.MANGROVE_LOG),
            Map.entry(Blocks.STRIPPED_MANGROVE_WOOD, Blocks.MANGROVE_WOOD),
            Map.entry(Blocks.STRIPPED_CRIMSON_STEM, Blocks.CRIMSON_STEM),
            Map.entry(Blocks.STRIPPED_CRIMSON_HYPHAE, Blocks.CRIMSON_HYPHAE),
            Map.entry(Blocks.STRIPPED_WARPED_STEM, Blocks.WARPED_STEM),
            Map.entry(Blocks.STRIPPED_WARPED_HYPHAE, Blocks.WARPED_HYPHAE),
            Map.entry(Blocks.STRIPPED_BAMBOO_BLOCK, Blocks.BAMBOO_BLOCK));
    private static Pending pending;
    private static boolean waitForRelease;

    private StripLogs() {
    }

    private record Pending(LocalPlayer player, ClientLevel level, PlacementVolume volume, BlockPos pos,
            BlockState target, BlockState raw, int selected, ItemStack held, ItemStack offhand, Supply supply,
            int axeSlot, ItemStack axe, long deadline, Confirmation confirmation) {
    }

    private record Supply(int source, int hotbar, ItemStack original, ItemStack remaining) {
        boolean reserve(Minecraft minecraft) {
            LocalPlayer player = minecraft.player;
            if (source != hotbar) {
                minecraft.gameMode.handleContainerInput(player.inventoryMenu.containerId, source, hotbar,
                        ContainerInput.SWAP, player);
            }
            return ItemStack.matches(original, player.getInventory().getItem(hotbar)) && sourceFree(player.getInventory());
        }

        boolean sourceFree(Inventory inventory) {
            return source == hotbar || inventory.getItem(source).isEmpty();
        }

        boolean restore(Minecraft minecraft, LocalPlayer player, int previous) {
            if (source == hotbar) {
                return true;
            }
            Inventory inventory = player.getInventory();
            ItemStack current = inventory.getItem(hotbar);
            if (minecraft.player != player || minecraft.gameMode == null || player.containerMenu != player.inventoryMenu
                    || !player.inventoryMenu.getCarried().isEmpty() || !sourceFree(inventory)
                    || InventoryLocks.locked(source) || InventoryLocks.locked(hotbar)
                    || LitematicaPlusConfig.current().hotbarSlotLocked(hotbar)
                    || inventory.getSelectedSlot() == hotbar && previous != hotbar
                    || !ItemStack.matches(current, remaining) && !ItemStack.matches(current, original)) {
                return false;
            }
            if (!current.isEmpty()) {
                minecraft.gameMode.handleContainerInput(player.inventoryMenu.containerId, source, hotbar,
                        ContainerInput.SWAP, player);
            }
            return inventory.getItem(hotbar).isEmpty();
        }
    }

    static final class Confirmation {
        private boolean acknowledged;
        private boolean consumed;
        private boolean invalid;

        void observe(BlockState expected, BlockState state, boolean predictionEnded) {
            invalid |= state != expected;
            acknowledged |= predictionEnded;
        }

        void inventory(ItemStack remaining, ItemStack received) {
            invalid |= !ItemStack.matches(remaining, received);
            consumed = true;
        }

        boolean ready() {
            return acknowledged && consumed && !invalid;
        }
    }

    static BlockState rawState(BlockState target) {
        Block block = SOURCES.get(target.getBlock());
        return block == null ? null : block.defaultBlockState()
                .setValue(BlockStateProperties.AXIS, target.getValue(BlockStateProperties.AXIS));
    }

    static boolean busy() {
        return pending != null || waitForRelease;
    }

    static void clear() {
        if (pending != null) {
            release(Minecraft.getInstance());
        }
        waitForRelease = false;
    }

    private static boolean release(Minecraft minecraft) {
        Pending p = pending;
        pending = null;
        return p == null || minecraft.level == p.level() && p.supply().restore(minecraft, p.player(), p.selected());
    }

    public static void verifySlot(ClientPacketListener connection, int container, int slot, ItemStack stack) {
        Pending p = pending;
        if (p != null && p.player().connection == connection && p.player().inventoryMenu.containerId == container
                && slot == InventoryMenu.USE_ROW_SLOT_START + p.supply().hotbar()) {
            p.confirmation().inventory(p.supply().remaining(), stack);
        }
    }

    public static void observe(ClientLevel level, BlockPos pos, BlockState state) {
        Pending p = pending;
        if (p != null && p.level() == level && p.pos().equals(pos)) {
            p.confirmation().observe(p.raw(), state, false);
        }
    }

    public static void confirm(ClientLevel level, BlockPos pos, BlockState state) {
        Pending p = pending;
        if (p != null && p.level() == level && p.pos().equals(pos)) {
            p.confirmation().observe(p.raw(), state, true);
        }
    }

    private static int find(LocalPlayer player, LitematicaPlusConfig config, Predicate<ItemStack> matches) {
        Inventory inventory = player.getInventory();
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty() && matches.test(stack) && !config.hotbarSlotLocked(slot)
                    && !InventoryLocks.locked(slot) && stack.isItemEnabled(player.level().enabledFeatures())
                    && !player.getCooldowns().isOnCooldown(stack)) {
                if (slot < 9 || InventoryHelper.freeHotbarSlot(inventory, config) >= 0) {
                    return slot;
                }
            }
        }
        return -1;
    }

    private static int logSlot(LocalPlayer player, BlockState raw, LitematicaPlusConfig config) {
        return find(player, config, stack -> stack.is(raw.getBlock().asItem()) && stack.getComponentsPatch().isEmpty());
    }

    private static int hotbarFor(int source, Inventory inventory, LitematicaPlusConfig config) {
        if (source < Inventory.SELECTION_SIZE) {
            return source;
        }
        for (int i = 1; i <= Inventory.SELECTION_SIZE; i++) {
            int slot = (inventory.getSelectedSlot() + i) % Inventory.SELECTION_SIZE;
            if (inventory.getItem(slot).isEmpty() && !config.hotbarSlotLocked(slot) && !InventoryLocks.locked(slot)) {
                return slot;
            }
        }
        return -1;
    }

    private static boolean usableAxe(ItemStack stack) {
        if (!stack.is(ItemTags.AXES) || stack.isStackable()
                || stack.isDamageableItem() && stack.getMaxDamage() - stack.getDamageValue() <= 1) {
            return false;
        }
        var transformer = stack.get(DataComponents.BLOCK_TRANSFORMER);
        return transformer != null && transformer.isBound() && transformer.is(BlockTransformers.AXE);
    }

    static boolean hasMaterials(LocalPlayer player, BlockState raw, LitematicaPlusConfig config) {
        int source = logSlot(player, raw, config);
        return hotbarFor(source, player.getInventory(), config) >= 0 && find(player, config, StripLogs::usableAxe) >= 0;
    }

    private static PlacementVolume volumeAt(BlockPos pos) {
        PlacementRuntime runtime = GhostEngine.get().runtimeAt(pos.getX(), pos.getY(), pos.getZ());
        return runtime != null && runtime.hasCurrentVolume() ? runtime.volume() : null;
    }

    private static boolean allowed(Minecraft minecraft, BlockPos pos) {
        LocalPlayer player = minecraft.player;
        ClientLevel level = minecraft.level;
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        return config.easyPlaceStripLogs && config.easyPlaceEnabled && config.renderEnabled
                && TickQueue.worldReady(minecraft) && !player.hasInfiniteMaterials() && player.mayBuild()
                && !player.isFallFlying() && !player.isUsingItem() && !BreakAssist.busy(minecraft)
                && !LookLock.locked() && !ToolController.get().holdingTool(minecraft)
                && player.containerMenu == player.inventoryMenu && player.inventoryMenu.getCarried().isEmpty()
                && (!player.getOffhandItem().has(DataComponents.BLOCKS_ATTACKS) || player.isSecondaryUseActive())
                && level.isInWorldBounds(pos) && level.isLoaded(pos) && level.getWorldBorder().isWithinBounds(pos)
                && level.mayInteract(player, pos)
                && player.isWithinBlockInteractionRange(pos, 0.0);
    }

    static boolean place(Minecraft minecraft, BlockPos pos, BlockState target, BlockState raw, PlacementSolver.Plan plan) {
        LocalPlayer player = minecraft.player;
        ClientLevel level = minecraft.level;
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        Inventory inventory = player.getInventory();
        PlacementVolume volume = volumeAt(pos);
        BlockPos clicked = plan.click().getBlockPos();
        int source = logSlot(player, raw, config);
        int log = hotbarFor(source, inventory, config);
        int axe = find(player, config, StripLogs::usableAxe);
        if (log < 0 || axe < 0 || volume == null || busy() || !allowed(minecraft, pos) || !level.getBlockState(pos).canBeReplaced()
                || !level.mayInteract(player, clicked) || !player.isWithinBlockInteractionRange(clicked, 0.0)
                || EasyPlace.isInteractable(level, clicked, level.getBlockState(clicked))
                || !player.mayUseItemAt(pos, plan.click().getDirection(), inventory.getItem(source))) {
            return cancel(minecraft);
        }
        int selected = inventory.getSelectedSlot();
        ItemStack before = inventory.getItem(source).copy();
        Supply supply = new Supply(source, log, before, before.copyWithCount(before.getCount() - 1));
        ItemStack tool = inventory.getItem(axe).copy();
        EasyPlace.markPlacement(minecraft, pos);
        try {
            if (!supply.reserve(minecraft) || !use(minecraft, log, plan.click()) || level.getBlockState(pos) != raw
                    || !ItemStack.matches(supply.remaining(), inventory.getItem(log))
                    || !ItemStack.matches(tool, inventory.getItem(axe))) {
                return cancel(minecraft);
            }
            pending = new Pending(player, level, volume, pos.immutable(), target, raw, selected,
                    player.getMainHandItem().copy(), player.getOffhandItem().copy(), supply, axe, tool,
                    TickQueue.now() + 40 + 2L * FollowUps.latencyTicks(minecraft), new Confirmation());
            return true;
        } finally {
            if (pending == null) {
                supply.restore(minecraft, player, selected);
            }
        }
    }

    private static boolean unchanged(Minecraft minecraft, Pending p) {
        LocalPlayer player = p.player();
        Inventory inventory = player.getInventory();
        BlockPos pos = p.pos();
        return minecraft.player == player && minecraft.level == p.level() && TickQueue.now() <= p.deadline()
                && !p.confirmation().invalid && allowed(minecraft, pos) && volumeAt(pos) == p.volume()
                && p.volume().stateAt(pos.getX(), pos.getY(), pos.getZ()) == p.target()
                && p.level().getBlockState(pos) == p.raw() && inventory.getSelectedSlot() == p.selected()
                && ItemStack.matches(player.getMainHandItem(), p.held()) && ItemStack.matches(player.getOffhandItem(), p.offhand())
                && p.supply().sourceFree(inventory) && ItemStack.matches(inventory.getItem(p.supply().hotbar()), p.supply().remaining())
                && ItemStack.matches(inventory.getItem(p.axeSlot()), p.axe())
                && !InventoryLocks.locked(p.axeSlot()) && !LitematicaPlusConfig.current().hotbarSlotLocked(p.axeSlot())
                && !player.getCooldowns().isOnCooldown(p.axe()) && usableAxe(p.axe());
    }

    private static boolean transformsToTarget(Pending p, BlockHitResult hit) {
        var transformer = p.axe().get(DataComponents.BLOCK_TRANSFORMER);
        if (transformer == null || !transformer.isBound()) {
            return false;
        }
        for (var entry : transformer.value().transforms()) {
            if (entry.disallowedFaces().contains(hit.getDirection())) {
                continue;
            }
            BlockState result = entry.blockStateProvider().value()
                    .getOptionalState(p.level(), RandomSource.create(0L), p.pos());
            if (result != null) {
                if (entry.updateFromNeighbors()) {
                    result = Block.updateFromNeighbourShapes(result, p.level(), p.pos());
                }
                return result == p.target() && entry.transformType() == BlockTransformer.TransformType.SINGLE_BLOCK
                        && (!p.axe().isDamageableItem()
                            || entry.itemDamagePerUse() < p.axe().getMaxDamage() - p.axe().getDamageValue());
            }
        }
        return false;
    }

    static boolean tick(Minecraft minecraft) {
        if (waitForRelease) {
            waitForRelease = minecraft.options.keyUse.isDown();
            return true;
        }
        Pending p = pending;
        if (p == null) {
            return false;
        }
        if (!unchanged(minecraft, p)) {
            cancel(minecraft);
            return true;
        }
        if (!p.confirmation().ready() || EasyPlace.cooling()) {
            return true;
        }
        if (!release(minecraft)) {
            cancel(minecraft);
            return true;
        }
        BlockHitResult hit = p.level().clip(new ClipContext(p.player().getEyePosition(), Vec3.atCenterOf(p.pos()),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, p.player()));
        if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(p.pos()) || hit.isInside()
                || !p.player().mayUseItemAt(p.pos(), hit.getDirection(), p.axe()) || !transformsToTarget(p, hit)) {
            cancel(minecraft);
            return true;
        }
        EasyPlace.markPlacement(minecraft, p.pos());
        if (!use(minecraft, p.axeSlot(), hit)) {
            cancel(minecraft);
        }
        return true;
    }

    private static boolean cancel(Minecraft minecraft) {
        release(minecraft);
        waitForRelease = minecraft.options.keyUse.isDown();
        EasyPlace.diagnose(LitematicaPlusConfig.current(), "litematicaplus.message.strip_logs_canceled");
        return false;
    }

    private static boolean use(Minecraft minecraft, int slot, BlockHitResult hit) {
        LocalPlayer player = minecraft.player;
        Inventory inventory = player.getInventory();
        int previous = inventory.getSelectedSlot();
        ItemStack wanted = inventory.getItem(slot).copy();
        boolean swapped = false;
        try {
            if (slot >= 9) {
                if (!InventoryHelper.swapIntoHotbar(minecraft, player, slot)) {
                    return false;
                }
                swapped = true;
            } else if (previous != slot) {
                InventoryHelper.select(minecraft, inventory, slot);
            }
            if (!ItemStack.matches(player.getMainHandItem(), wanted)) {
                return false;
            }
            InteractionResult result = minecraft.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
            if (result instanceof InteractionResult.Success) {
                player.swing(InteractionHand.MAIN_HAND, wanted.getInteractAnimation(), false);
                return true;
            }
            return false;
        } finally {
            if (swapped) {
                minecraft.gameMode.handleContainerInput(player.inventoryMenu.containerId, slot, inventory.getSelectedSlot(),
                        ContainerInput.SWAP, player);
            }
            if (inventory.getSelectedSlot() != previous) {
                InventoryHelper.select(minecraft, inventory, previous);
            }
        }
    }
}

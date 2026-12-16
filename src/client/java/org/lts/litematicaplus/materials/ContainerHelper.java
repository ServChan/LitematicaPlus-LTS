package org.lts.litematicaplus.materials;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractMountInventoryMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.DispenserMenu;
import net.minecraft.world.inventory.HopperMenu;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import org.lts.litematicaplus.Hotkeys;
import org.lts.litematicaplus.LitematicaPlusConfig;
import org.lts.litematicaplus.gui.Theme;
import org.lts.litematicaplus.mixin.AbstractContainerScreenAccessor;
import org.lts.litematicaplus.mhud.MaterialHud;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.util.Notify;

public final class ContainerHelper {
    private static final int REFRESH_TICKS = 10;
    private static final int DIRECT_FILL = 0x5055FF55;
    private static final int BOX_FILL = 0x50FFC857;
    private static final int FOCUS_FILL = 0x6000E5FF;

    private static AbstractContainerScreen<?> open;
    private static MaterialPanel panel;
    private static ContainerHub hub;
    private static ContainerHub.Storage hubStorage;
    private static SchematicPlacement panelTarget;
    private static TransferJob job;
    private static int refreshIn;
    private static int seenState;
    private static int statusHold;
    private static Int2IntOpenHashMap highlighted = new Int2IntOpenHashMap();
    private static Item focusItem;
    private static IntOpenHashSet focusSlots = new IntOpenHashSet();
    private static long focusStamp;
    private static boolean showMarked;

    private ContainerHelper() {
    }

    public static void register() {
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (!(screen instanceof AbstractContainerScreen<?> container) || !isStorage(container)
                    || !LitematicaPlusConfig.current().materialHelper || !schematicShown()) {
                return;
            }
            if (open != container) {
                job = null;
                hub = null;
            }
            open = container;
            hubStorage = ContainerHub.installed() ? ContainerMemory.storage(client, container) : null;
            AbstractContainerScreenAccessor bounds = (AbstractContainerScreenAccessor) container;
            panel = MaterialHud.enabled() ? null : new MaterialPanel(client.font, new PanelActions(container));
            panelTarget = null;
            if (panel != null && LitematicaPlusConfig.current().materialPanel) {
                panel.layout(container, bounds.litematicaplus$leftPos(), bounds.litematicaplus$topPos(),
                        bounds.litematicaplus$imageWidth(), bounds.litematicaplus$imageHeight());
            }
            refresh(container);
            ScreenEvents.afterExtract(screen).register((current, graphics) -> {
                highlight(container, graphics);
                if (panel != null) {
                    panel.render(graphics, graphics.mouseX(), graphics.mouseY(), graphics.deltaTracker().getGameTimeDeltaTicks());
                }
            });
            ScreenEvents.afterTick(screen).register(current -> tick(container));
            ScreenMouseEvents.allowMouseClick(screen).register((current, event) ->
                    panel == null || !panel.contains(event.x(), event.y()) || panel.overButton(event.x(), event.y())
                            || !panel.click(event));
            ScreenMouseEvents.allowMouseScroll(screen).register((current, mouseX, mouseY, horizontal, vertical) ->
                    panel == null || !panel.contains(mouseX, mouseY) || !panel.scroll(vertical));
            ScreenKeyboardEvents.allowKeyPress(screen).register((current, event) -> {
                if (current.isInputCaptured() || current.getFocused() instanceof EditBox) {
                    return true;
                }
                if (Hotkeys.takeMaterials() != null && Hotkeys.matches("take_materials", event)) {
                    start(container, TransferJob.Kind.TAKE, null, false);
                    return false;
                }
                return true;
            });
            ScreenEvents.remove(screen).register(current -> {
                if (open == current) {
                    open = null;
                    panel = null;
                    hub = null;
                    hubStorage = null;
                    panelTarget = null;
                    job = null;
                    highlighted = new Int2IntOpenHashMap();
                    focusItem = null;
                    focusSlots = new IntOpenHashSet();
                }
            });
        });
    }

    public static boolean schematicShown() {
        return target() != null;
    }

    static boolean canUse(SchematicPlacement placement) {
        LitematicaPlusConfig config = LitematicaPlusConfig.current();
        return placement != null && (!config.materialHelperFollowsRender || placement.enabled() && config.renderEnabled);
    }

    private static SchematicPlacement target() {
        SchematicPlacement selected = MaterialHud.enabled() ? null : MaterialCache.collectionTarget();
        return canUse(selected) ? selected : PlacementManager.get().announcedSelection();
    }

    static SchematicPlacement tooltipTarget() {
        return open == null ? PlacementManager.get().announcedSelection()
                : job != null ? job.placement() : target();
    }

    private static SchematicPlacement actionTarget() {
        return panel != null && panel.visible() ? panelTarget : target();
    }

    public static boolean isStorage(Screen screen) {
        if (!(screen instanceof AbstractContainerScreen<?> container)) {
            return false;
        }
        AbstractContainerMenu menu = container.getMenu();
        return menu instanceof ChestMenu || menu instanceof ShulkerBoxMenu || menu instanceof DispenserMenu
                || menu instanceof HopperMenu || menu instanceof AbstractMountInventoryMenu;
    }

    public static void take(AbstractContainerScreen<?> screen) {
        start(screen, TransferJob.Kind.TAKE, null, false);
    }

    public static boolean open(AbstractContainerScreen<?> screen) {
        return open == screen;
    }

    public static boolean busy() {
        return job != null;
    }

    public static boolean takeFor(AbstractContainerScreen<?> screen, Set<Item> items) {
        if (job != null || open != screen) {
            return false;
        }
        start(screen, TransferJob.Kind.TAKE, Set.copyOf(items), false);
        return job != null;
    }

    private record PanelActions(AbstractContainerScreen<?> screen) implements MaterialPanel.Actions {
        @Override
        public void changeTarget(boolean previous) {
            if (panel != null && panel.hubMode()) {
                if (hub != null) {
                    hub.cycle(previous);
                }
                return;
            }
            if (job != null) {
                return;
            }
            List<SchematicPlacement> choices = PlacementManager.get().placements().stream().filter(ContainerHelper::canUse).toList();
            if (choices.size() > 1) {
                MaterialCache.selectCollectionTarget(MaterialCache.nextTarget(choices, panelTarget, previous));
                statusHold = 0;
                refresh(this.screen);
            }
        }

        @Override
        public void takeAll() {
            start(this.screen, TransferJob.Kind.TAKE, null, false);
        }

        @Override
        public void deposit() {
            start(this.screen, TransferJob.Kind.DEPOSIT, null, false);
        }

        @Override
        public void take(Item item, boolean everything) {
            start(this.screen, TransferJob.Kind.TAKE, Set.of(item), everything);
        }

        @Override
        public void mark(Item item, boolean marked) {
            SchematicPlacement placement = actionTarget();
            if (job != null || !canActOn(placement) || MaterialCache.get(placement).entry(item) == null) {
                return;
            }
            PlacementManager.get().setCollected(placement, item, marked ? MaterialList.Entry.ALL : 0L);
            Notify.actionBar(marked ? "litematicaplus.panel.marked" : "litematicaplus.panel.unmarked",
                    MaterialList.name(item));
            refresh(this.screen);
        }

        @Override
        public void toggleShowMarked() {
            showMarked = !showMarked;
            refresh(this.screen);
        }

        @Override
        public void openHub() {
            if (open != this.screen || panel == null || job != null) {
                return;
            }
            boolean enabled = !panel.hubMode();
            panel.hubMode(enabled);
            if (enabled) {
                if (hub == null) {
                    hub = new ContainerHub(Minecraft.getInstance(), () -> {
                        if (open == this.screen && panel != null && panel.hubMode()) {
                            refresh(this.screen);
                        }
                    });
                }
                hub.open(panelTarget, hubStorage);
            } else {
                statusHold = 0;
                refresh(this.screen);
            }
        }

        @Override
        public void submitToHub(Item item, long amount) {
            if (open != this.screen || panel == null || !panel.hubMode() || hub == null) {
                return;
            }
            refresh(this.screen);
            MaterialPanel.Row row = panel.hubRow(item);
            if (row != null && row.shortfall() == amount) {
                hub.submit(item, amount, row.here() + row.boxed());
            }
        }
    }

    private static void start(AbstractContainerScreen<?> screen, TransferJob.Kind kind, Set<Item> only, boolean everything) {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.gameMode == null || open != screen) {
            return;
        }
        if (panel != null && panel.hubMode()) {
            return;
        }
        if (job != null) {
            Notify.actionBar("litematicaplus.panel.busy");
            return;
        }
        if (!screen.getMenu().getCarried().isEmpty()) {
            Notify.actionBar("litematicaplus.panel.cursor_busy");
            return;
        }
        SchematicPlacement placement = actionTarget();
        if (!canActOn(placement)) {
            return;
        }
        job = new TransferJob(kind, placement, only, everything, screen.getMenu(), player.getInventory());
        if (panel != null) {
            panel.status(Component.translatable(kind == TransferJob.Kind.TAKE ? "litematicaplus.panel.taking"
                    : "litematicaplus.panel.depositing"), Theme.ACCENT);
        }
        refresh(screen);
    }

    private static boolean canActOn(SchematicPlacement placement) {
        return canUse(placement) && PlacementManager.get().byId(placement.id()) == placement;
    }

    private static void tick(AbstractContainerScreen<?> screen) {
        if (open != screen) {
            return;
        }
        if (job != null) {
            Minecraft minecraft = Minecraft.getInstance();
            TransferJob.Outcome outcome = job.step(minecraft, screen.getMenu());
            if (outcome != TransferJob.Outcome.RUNNING) {
                finish(minecraft, outcome);
            }
            refresh(screen);
            return;
        }
        if (statusHold > 0) {
            statusHold--;
        }
        if (--refreshIn <= 0 || screen.getMenu().getStateId() != seenState) {
            refresh(screen);
        }
    }

    private static void finish(Minecraft minecraft, TransferJob.Outcome outcome) {
        TransferJob done = job;
        job = null;
        if (done == null || minecraft.player == null) {
            return;
        }
        long moved = done.moved(minecraft.player.getInventory());
        boolean take = done.kind() == TransferJob.Kind.TAKE;
        String key = switch (outcome) {
            case INVENTORY_FULL -> "litematicaplus.panel.result.inventory_full";
            case CONTAINER_FULL -> "litematicaplus.panel.result.container_full";
            case INTERRUPTED -> "litematicaplus.panel.result.interrupted";
            default -> moved == 0L ? (take ? "litematicaplus.panel.result.nothing_taken"
                    : "litematicaplus.panel.result.nothing_deposited")
                    : take ? "litematicaplus.panel.result.taken" : "litematicaplus.panel.result.deposited";
        };
        int color = outcome == TransferJob.Outcome.DONE && moved > 0L ? Theme.SUCCESS
                : outcome == TransferJob.Outcome.DONE ? Theme.TEXT_DIM : Theme.WARNING;
        Component message = Component.translatable(key, moved);
        if (panel != null && panel.expanded()) {
            panel.status(message, color);
            statusHold = 100;
        } else {
            Notify.actionBar(key, moved);
        }
    }

    private static void refresh(AbstractContainerScreen<?> screen) {
        refreshIn = REFRESH_TICKS;
        seenState = screen.getMenu().getStateId();
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        SchematicPlacement placement = job == null ? target() : job.placement();
        MaterialCache.Snapshot snapshot = MaterialCache.get(placement);
        panelTarget = snapshot.placement();
        boolean hubMode = panel != null && panel.hubMode() && hub != null;
        Int2IntOpenHashMap marks = new Int2IntOpenHashMap();
        focusStamp++;
        if (player == null || snapshot.placement() == null && !hubMode) {
            highlighted = marks;
            if (panel != null) {
                panel.update(Component.translatable("litematicaplus.tab.schematics"), List.of(),
                        Component.translatable("litematicaplus.overview.empty_title"), false, false, job != null,
                        0, false, false);
            }
            return;
        }
        Reference2LongOpenHashMap<Item> here = new Reference2LongOpenHashMap<>();
        Reference2LongOpenHashMap<Item> boxed = new Reference2LongOpenHashMap<>();
        for (Slot slot : screen.getMenu().slots) {
            if (!TransferJob.storageSlot(slot, screen.getMenu(), player.getInventory()) || !slot.hasItem()) {
                continue;
            }
            ItemStack stack = slot.getItem();
            if (TransferJob.loose(stack)) {
                here.addTo(stack.getItem(), stack.getCount());
                MaterialList.Entry entry = snapshot.entry(stack.getItem());
                if (entry != null && entry.shortfall() > 0L) {
                    marks.put(slot.index, 1);
                }
                continue;
            }
            ItemContainerContents contents = stack.get(DataComponents.CONTAINER);
            boolean useful = false;
            for (ItemStack inner : contents.nonEmptyItemCopyStream().toList()) {
                long count = (long) inner.getCount() * stack.getCount();
                boxed.addTo(inner.getItem(), count);
                MaterialList.Entry entry = snapshot.entry(inner.getItem());
                useful |= entry != null && entry.shortfall() > 0L;
            }
            if (useful) {
                marks.put(slot.index, 2);
            }
        }
        highlighted = marks;
        if (panel == null || !panel.visible()) {
            return;
        }
        if (hubMode) {
            refreshHub(here, boxed);
            return;
        }
        List<MaterialPanel.Row> rows = new ArrayList<>();
        boolean canDeposit = false;
        int markedCount = 0;
        for (MaterialList.Entry entry : snapshot.entries()) {
            canDeposit |= entry.available() > entry.missing();
            boolean markedNeed = entry.marked() && entry.missing() > entry.available();
            if (markedNeed) {
                markedCount++;
            }
            if (entry.missing() <= 0L || entry.shortfall() <= 0L && !(markedNeed && showMarked)) {
                continue;
            }
            ItemStack icon = new ItemStack(entry.item());
            rows.add(new MaterialPanel.Row(entry.item(), icon, MaterialList.name(entry.item()), entry.shortfall(),
                    entry.missing(), entry.available(), here.getLong(entry.item()), boxed.getLong(entry.item()),
                    entry.marked(), entry.collected()));
        }
        rows.sort(Comparator.<MaterialPanel.Row>comparingInt(row -> row.marked() ? 3 : row.here() > 0L ? 0
                : row.boxed() > 0L ? 1 : 2)
                .thenComparing(Comparator.comparingLong(MaterialPanel.Row::shortfall).reversed()));
        boolean canTake = rows.stream().anyMatch(row -> !row.marked() && (row.here() > 0L || row.boxed() > 0L));
        boolean anyMissing = snapshot.entries().stream().anyMatch(entry -> entry.missing() > 0L);
        Component empty = Component.translatable(switch (placement.loadState()) {
            case FAILED -> "litematicaplus.state.failed_title";
            case LOADING -> "litematicaplus.state.loading_title";
            case READY -> markedCount > 0 && !showMarked ? "litematicaplus.panel.empty.marked"
                    : anyMissing ? "litematicaplus.panel.empty.have_all" : "litematicaplus.panel.empty.complete";
        });
        boolean canSwitch = PlacementManager.get().placements().stream().filter(ContainerHelper::canUse).limit(2).count() > 1;
        panel.update(Component.translatable("litematicaplus.panel.title", snapshot.placement().name()), rows, empty,
                canTake, canDeposit, job != null, markedCount, showMarked, canSwitch);
        if (job == null && statusHold <= 0) {
            long useful = rows.stream().filter(row -> !row.marked() && row.here() > 0L).count();
            long needed = rows.stream().filter(row -> !row.marked()).count();
            panel.status(Component.translatable("litematicaplus.panel.summary", needed, useful), Theme.TEXT_DIM);
        }
    }

    private static void refreshHub(Reference2LongOpenHashMap<Item> here, Reference2LongOpenHashMap<Item> boxed) {
        List<MaterialPanel.Row> rows = new ArrayList<>();
        boolean alreadyCredited = false;
        for (Item item : hub.remaining().keySet()) {
            long direct = here.getLong(item);
            long packed = boxed.getLong(item);
            long count = hub.count(item, direct + packed);
            if (count > 0) {
                rows.add(new MaterialPanel.Row(item, new ItemStack(item), MaterialList.name(item), count,
                        count, 0, direct, packed, false, 0));
            } else if (direct + packed > 0) {
                alreadyCredited = true;
            }
        }
        rows.sort(Comparator.comparing(MaterialPanel.Row::name));
        panel.update(hub.title(), rows, alreadyCredited ? ContainerHub.label("already_credited") : hub.empty(),
                false, false, hub.busy(), 0, false, hub.canSwitch());
        panel.status(hub.status(), Theme.TEXT_DIM);
    }

    private static void highlight(AbstractContainerScreen<?> screen, GuiGraphicsExtractor graphics) {
        if (MaterialHud.enabled()) {
            return;
        }
        AbstractContainerScreenAccessor bounds = (AbstractContainerScreenAccessor) screen;
        int left = bounds.litematicaplus$leftPos();
        int top = bounds.litematicaplus$topPos();
        List<Slot> slots = screen.getMenu().slots;
        Item focus = panel == null ? null : panel.hovered();
        IntOpenHashSet focused = focusSlots(slots, focus);
        for (Slot slot : slots) {
            int mark = highlighted.getOrDefault(slot.index, 0);
            boolean focusedSlot = focused.contains(slot.index);
            if (mark == 0 && !focusedSlot) {
                continue;
            }
            int x = left + slot.x;
            int y = top + slot.y;
            graphics.fill(x, y, x + 16, y + 16, focusedSlot ? FOCUS_FILL : mark == 2 ? BOX_FILL : DIRECT_FILL);
            graphics.outline(x - 1, y - 1, 18, 18, focusedSlot ? Theme.ACCENT : mark == 2 ? Theme.WARNING : Theme.SUCCESS);
        }
    }

    private static long focusComputedAt = -1L;

    private static IntOpenHashSet focusSlots(List<Slot> slots, Item focus) {
        if (focus == null) {
            focusItem = null;
            focusSlots.clear();
            return focusSlots;
        }
        if (focus == focusItem && focusComputedAt == focusStamp) {
            return focusSlots;
        }
        focusItem = focus;
        focusComputedAt = focusStamp;
        focusSlots.clear();
        for (Slot slot : slots) {
            if (slot.hasItem() && contains(slot.getItem(), focus)) {
                focusSlots.add(slot.index);
            }
        }
        return focusSlots;
    }

    private static boolean contains(ItemStack stack, Item item) {
        if (stack.is(item)) {
            return true;
        }
        ItemContainerContents contents = stack.get(DataComponents.CONTAINER);
        return contents != null && contents.nonEmptyItemCopyStream().anyMatch(inner -> inner.is(item));
    }
}

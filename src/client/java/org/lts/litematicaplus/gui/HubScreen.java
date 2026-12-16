package org.lts.litematicaplus.gui;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lts.litematicaplus.Hotkeys;
import org.lts.litematicaplus.NewPlayerHint;
import org.lts.litematicaplus.Session;
import org.lts.litematicaplus.SessionStore;
import org.lts.litematicaplus.compat.Addons;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.preview.PreviewService;

public final class HubScreen extends Screen {
    public enum Tab {
        OVERVIEW("overview"),
        DELTA("delta"),
        SCHEMATICS("schematics"),
        PLACEMENTS("placements"),
        ZONES("zones"),
        SERVER("server"),
        LAYERS("layers"),
        AREA("area"),
        MATERIALS("materials"),
        REPLACEMENTS("replacements"),
        VERIFIER("verifier"),
        SETTINGS("settings"),
        ADDONS("addons");

        private final String key;

        Tab(String key) {
            this.key = key;
        }

        Component title() {
            if (this == DELTA) {
                return Component.translatable(deltaAuthorized ? "litematicaplus.delta.tab" : "litematicaplus.delta.access");
            }
            return Component.translatable("litematicaplus.tab." + this.key);
        }
    }

    private static Tab lastTab = Tab.OVERVIEW;
    private static final List<Tab> BUILD = List.of(Tab.OVERVIEW, Tab.LAYERS, Tab.MATERIALS, Tab.VERIFIER);
    private static final List<Tab> SCHEMES = List.of(Tab.SCHEMATICS, Tab.PLACEMENTS, Tab.AREA, Tab.REPLACEMENTS);
    private static final List<Tab> EXTRA = List.of(Tab.ZONES, Tab.SERVER, Tab.DELTA, Tab.ADDONS);
    private static final int NAV_MARGIN = 4;
    private static final int NAV_INDENT = 10;
    private static Function<HubScreen, TabView> deltaView;
    private static boolean deltaAuthorized;

    static void deltaAuthorized(boolean allowed) {
        deltaAuthorized = allowed;
    }

    static void registerDelta(Function<HubScreen, TabView> factory) {
        deltaView = factory;
    }

    public static List<Tab> availableTabs() {
        return Arrays.stream(Tab.values()).filter(value -> value != Tab.DELTA || deltaView != null).toList();
    }

    private final Screen parent;
    private Tab tab;
    private TabView view;
    private int sidebarWidth = Theme.SIDEBAR_WIDTH;
    private List<GuiEventListener> previousChildren = List.of();
    private boolean refreshPending;
    private boolean more;
    private int navPitch;
    private int sectionHeight;
    private int closeWidth;
    private int headerRightLimit;
    private FlatButton moreButton;
    private final List<NavLabel> navLabels = new ArrayList<>();

    private record NavLabel(String text, int y) {
    }

    public HubScreen(Screen parent) {
        this(parent, lastTab);
    }

    public HubScreen(Screen parent, Tab tab) {
        super(Component.translatable(deltaView == null ? "litematicaplus.screen.title" : "litematicaplus.delta.title"));
        this.parent = parent;
        this.tab = tab == Tab.DELTA && deltaView == null ? Tab.OVERVIEW : tab;
        this.more = EXTRA.contains(this.tab);
    }

    public static HubScreen settings(Screen parent) {
        return new HubScreen(parent, Tab.SETTINGS);
    }

    public static HubScreen layers(Screen parent) {
        return new HubScreen(parent, Tab.LAYERS);
    }

    public static HubScreen materials(Screen parent) {
        return new HubScreen(parent, Tab.MATERIALS);
    }

    public Tab tab() {
        return this.tab;
    }

    boolean owns(TabView candidate) {
        return this.view == candidate;
    }

    public void switchTab(Tab next) {
        if (next == Tab.DELTA && deltaView == null) {
            return;
        }
        setFocused(null);
        if (this.view != null) {
            this.view.closed();
        }
        PreviewService.release();
        this.tab = next;
        this.more |= EXTRA.contains(next);
        lastTab = next;
        this.view = null;
        rebuildWidgets();
    }

    private void cycleTab(boolean forward) {
        List<Tab> order = new ArrayList<>(BUILD);
        order.addAll(SCHEMES);
        order.add(Tab.SETTINGS);
        for (Tab extra : availableTabs()) {
            if (EXTRA.contains(extra)) {
                order.add(extra);
            }
        }
        int index = order.indexOf(this.tab);
        if (index < 0) {
            return;
        }
        int next = Math.floorMod(index + (forward ? 1 : -1), order.size());
        switchTab(order.get(next));
    }

    static boolean typing(GuiEventListener focused) {
        return focused instanceof Stepper stepper && stepper.editing()
                || focused instanceof net.minecraft.client.gui.components.EditBox box && box.isFocused();
    }

    public void refresh() {
        if (typing(getFocused())) {
            this.refreshPending = true;
            return;
        }
        this.refreshPending = false;
        this.previousChildren = new ArrayList<>(children());
        GuiEventListener focused = getFocused();
        int index = focused == null ? -1 : this.previousChildren.indexOf(focused);
        rebuildWidgets();
        refocus(focused, index);
    }

    void rebuildNow(java.util.function.Supplier<GuiEventListener> focus) {
        this.refreshPending = false;
        this.previousChildren = new ArrayList<>(children());
        rebuildWidgets();
        GuiEventListener target = focus.get();
        if (target != null) {
            setFocused(target);
        }
    }

    private void refocus(GuiEventListener old, int index) {
        if (old == null || index < 0) {
            return;
        }
        List<? extends GuiEventListener> current = children();
        if (current.size() == this.previousChildren.size()) {
            if (index < current.size() && current.get(index).getClass() == old.getClass()) {
                setFocused(current.get(index));
            } else {
                setFocused(null);
            }
            return;
        }
        GuiEventListener match = null;
        if (old instanceof AbstractWidget widget && countSame(this.previousChildren, widget) == 1) {
            String label = widget.getMessage().getString();
            for (GuiEventListener candidate : current) {
                if (candidate.getClass() == widget.getClass() && candidate instanceof AbstractWidget other
                        && other.getMessage().getString().equals(label)) {
                    if (match != null) {
                        match = null;
                        break;
                    }
                    match = candidate;
                }
            }
        }
        setFocused(match);
    }

    private static int countSame(List<? extends GuiEventListener> children, AbstractWidget widget) {
        String label = widget.getMessage().getString();
        int count = 0;
        for (GuiEventListener candidate : children) {
            if (candidate.getClass() == widget.getClass() && candidate instanceof AbstractWidget other
                    && other.getMessage().getString().equals(label)) {
                count++;
            }
        }
        return count;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (this.view != null && this.view.mouseClicked(event)) {
            return true;
        }
        boolean handled = super.mouseClicked(event, doubleClick);
        GuiEventListener focused = getFocused();
        if (focused != null && !children().contains(focused)) {
            refocus(focused, this.previousChildren.indexOf(focused));
        }
        return handled;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (this.view != null && this.view.mouseDragged(event, dx, dy)) {
            return true;
        }
        // ContainerEventHandler forwards only left drags in 26.3. Never start a pan by hovering.
        if (getFocused() instanceof PreviewWidget preview && preview.capturesPan(event)) {
            return preview.mouseDragged(event, dx, dy);
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (this.view != null && this.view.mouseReleased(event)) {
            return true;
        }
        if (getFocused() instanceof PreviewWidget preview && preview.capturesPan(event)) {
            return preview.mouseReleased(event);
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (this.view != null && this.view.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    <T extends GuiEventListener & Renderable & NarratableEntry> T addWidgetPublic(T widget) {
        return addRenderableWidget(widget);
    }

    private void addPlacementSwitcher(int titleRight, int closeLeft) {
        this.headerRightLimit = closeLeft - 8;
        List<SchematicPlacement> placements = PlacementManager.get().placements();
        if (placements.isEmpty()) {
            return;
        }
        int available = closeLeft - titleRight - 16;
        if (available < 110) {
            return;
        }
        SchematicPlacement selected = PlacementManager.get().selected();
        int index = selected == null ? -1 : placements.indexOf(selected);
        int count = placements.size();
        boolean multi = count > 1;
        int arrowWidth = 18;
        int maxPill = Math.min(200, available - (multi ? arrowWidth * 2 + 4 : 0));
        String labelText = selected == null
                ? Component.translatable("litematicaplus.placements.none_selected").getString()
                : multi ? selected.name() + " (" + (index + 1) + "/" + count + ")" : selected.name();
        int pillWidth = Math.max(72, Math.min(maxPill, this.font.width(labelText) + 14));
        int totalWidth = pillWidth + (multi ? arrowWidth * 2 + 4 : 0);
        int startX = closeLeft - totalWidth - 8;
        if (startX < titleRight + 8) {
            return;
        }
        int y = 5;
        if (multi) {
            addRenderableWidget(new FlatButton(startX, y, arrowWidth, Theme.CONTROL_HEIGHT, Component.literal("\u25c2"),
                    FlatButton.Style.SECONDARY, button -> stepPlacement(-1))
                    .withHint(Component.translatable("litematicaplus.menu.prev_placement")));
            startX += arrowWidth + 2;
        }
        addRenderableWidget(new FlatButton(startX, y, pillWidth, Theme.CONTROL_HEIGHT, Component.literal(labelText),
                FlatButton.Style.SECONDARY, button -> switchTab(Tab.PLACEMENTS))
                .withState(() -> selected != null && selected.enabled())
                .withHint(Component.translatable("litematicaplus.menu.active_placement.tip")));
        if (multi) {
            addRenderableWidget(new FlatButton(startX + pillWidth + 2, y, arrowWidth, Theme.CONTROL_HEIGHT,
                    Component.literal("\u25b8"), FlatButton.Style.SECONDARY, button -> stepPlacement(1))
                    .withHint(Component.translatable("litematicaplus.menu.next_placement")));
        }
        this.headerRightLimit = closeLeft - totalWidth - 16;
    }

    private void stepPlacement(int delta) {
        PlacementManager manager = PlacementManager.get();
        List<SchematicPlacement> placements = manager.placements();
        if (placements.size() < 2) {
            return;
        }
        int current = placements.indexOf(manager.selected());
        int next = Math.floorMod((current < 0 ? 0 : current) + delta, placements.size());
        manager.select(placements.get(next));
        refresh();
    }

    @Override
    protected void init() {
        Component moreLabel = Component.translatable("litematicaplus.menu.more", this.more ? "\u25be" : "\u25b8");
        List<Tab> tabs = availableTabs();
        int widestTab = tabs.stream().mapToInt(entry -> this.font.width(entry.title())).max().orElse(0);
        int widestHeader = this.font.width(moreLabel.getString().toUpperCase(Locale.ROOT));
        int navWidth = Math.max(Theme.SIDEBAR_WIDTH,
                Math.max(widestTab + NAV_MARGIN + NAV_INDENT + 15, widestHeader + NAV_MARGIN * 2 + 12));
        this.sidebarWidth = Math.min(navWidth, this.width * 29 / 100);
        Component close = Component.translatable("litematicaplus.menu.close");
        this.closeWidth = this.font.width(close) + 18;
        int closeX = this.width - this.closeWidth - 8;
        addRenderableWidget(FlatButton.secondary(closeX, 5, this.closeWidth, close, pressed -> onClose()));
        int titleRight = 10 + this.font.width(this.title) + 10;
        Component guide = Component.translatable("litematicaplus.guide.title");
        int guideWidth = this.font.width(guide) + 14;
        int guideX = closeX - guideWidth - 4;
        addRenderableWidget(FlatButton.secondary(guideX, 5, guideWidth, guide,
                pressed -> this.minecraft.gui.setScreen(new NewPlayerGuideScreen(this))));
        addPlacementSwitcher(titleRight, guideX);
        NewPlayerHint.markSeen();
        this.navLabels.clear();
        int y = Theme.HEADER_HEIGHT + 6;
        List<Tab> extra = tabs.stream().filter(EXTRA::contains).toList();
        int tabCount = BUILD.size() + SCHEMES.size() + 1 + (this.more ? extra.size() : 0);
        int room = this.height - y - 16;
        boolean roomy = room >= tabCount * 15 + 4 * 14 + 3 * 5;
        int sectionGap = roomy ? 5 : 2;
        this.sectionHeight = roomy ? 14 : room >= tabCount * 11 + 58 ? 11 : 0;
        int moreHeight = Math.max(13, this.sectionHeight + 3);
        int headers = this.sectionHeight == 0 ? 0 : (this.sectionHeight + 1) * 3;
        int reserved = headers + 3 * sectionGap + moreHeight + (this.more ? 2 : 0);
        this.navPitch = Math.max(11, Math.min(20, (room - reserved) / tabCount));
        y = addNavGroup(y, "build", BUILD);
        y += sectionGap;
        y = addNavGroup(y, "schemes", SCHEMES);
        y += sectionGap;
        y = addNavGroup(y, "mod", List.of(Tab.SETTINGS));
        y += sectionGap;
        this.moreButton = addRenderableWidget(new FlatButton(NAV_MARGIN, y, this.sidebarWidth - 2 * NAV_MARGIN,
                moreHeight, moreLabel, FlatButton.Style.NAV_GROUP,
                pressed -> {
                    this.more = !this.more;
                    rebuildNow(() -> this.moreButton);
                }).withWarning(() -> !this.more && Addons.needsAttention()));
        if (widestHeader > this.sidebarWidth - 2 * NAV_MARGIN - 10) {
            this.moreButton.withDisplayLabel(Component.translatable("litematicaplus.compact.menu.more",
                    this.more ? "\u25be" : "\u25b8"));
        }
        if (this.more) {
            addNavTabs(y + moreHeight + 2, extra);
        }
        if (this.view == null) {
            this.view = create(this.tab);
        }
        int contentX = this.sidebarWidth + Theme.PADDING;
        int contentY = Theme.HEADER_HEIGHT + 30;
        this.view.bounds(contentX, contentY, this.width - contentX - Theme.PADDING,
                this.height - contentY - Theme.PADDING);
        this.view.init();
        Ui.decorate(children());
    }

    private int addNavGroup(int y, String key, List<Tab> tabs) {
        if (this.sectionHeight == 0) {
            return addNavTabs(y, tabs);
        }
        this.navLabels.add(new NavLabel(Component.translatable("litematicaplus.menu.group." + key).getString(), y));
        return addNavTabs(y + this.sectionHeight + 1, tabs);
    }

    private int addNavTabs(int y, List<Tab> tabs) {
        int buttonHeight = Math.max(10, this.navPitch - 1);
        for (Tab entry : tabs) {
            FlatButton button = new FlatButton(NAV_INDENT, y, this.sidebarWidth - NAV_INDENT - NAV_MARGIN,
                    buttonHeight, entry.title(), FlatButton.Style.TAB,
                    pressed -> switchTab(entry)).withState(() -> this.tab == entry);
            if (entry == Tab.OVERVIEW && this.font.width(entry.title()) > button.getWidth() - 13) {
                button.withDisplayLabel(Component.translatable("litematicaplus.compact.tab.overview"));
            }
            if (entry == Tab.ADDONS) {
                button.withWarning(Addons::needsAttention);
            }
            addRenderableWidget(button);
            y += this.navPitch;
        }
        return y;
    }

    private TabView create(Tab target) {
        return switch (target) {
            case OVERVIEW -> new OverviewView(this);
            case DELTA -> deltaView.apply(this);
            case SCHEMATICS -> new SchematicsView(this);
            case PLACEMENTS -> new PlacementsView(this);
            case ZONES -> new ZonesView(this);
            case SERVER -> new ServerView(this);
            case LAYERS -> new LayersView(this);
            case AREA -> new AreaView(this);
            case MATERIALS -> new MaterialsView(this);
            case REPLACEMENTS -> new ReplacementsView(this);
            case VERIFIER -> new VerifierView(this);
            case SETTINGS -> new SettingsView(this);
            case ADDONS -> new AddonsView(this);
        };
    }

    @Override
    public void tick() {
        super.tick();
        if (this.view != null) {
            this.view.tick();
        }
        if (this.refreshPending && !typing(getFocused())) {
            refresh();
        }
    }

    @Override
    public void removed() {
        if (this.view != null) {
            this.view.closed();
        }
        PreviewService.release();
        super.removed();
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics) {
        if (!seeThrough()) {
            super.extractBackground(graphics);
        }
    }

    private boolean seeThrough() {
        return this.view != null && this.view.seeThrough();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        float delta = graphics.partialTicks();
        boolean clear = seeThrough();
        if (clear) {
            graphics.fill(this.sidebarWidth + 1, Theme.HEADER_HEIGHT, this.width, Theme.HEADER_HEIGHT + 28,
                    Theme.HUD_BACKGROUND);
        }
        if (!clear) {
            graphics.fill(0, 0, this.width, this.height, Theme.MENU_BACKGROUND);
        }
        graphics.fill(0, 0, this.width, Theme.HEADER_HEIGHT, Theme.MENU_BACKGROUND);
        graphics.fill(0, Theme.HEADER_HEIGHT, this.sidebarWidth, this.height, clear ? Theme.HUD_BACKGROUND : Theme.MENU_PANEL);
        graphics.fill(this.sidebarWidth, Theme.HEADER_HEIGHT, this.sidebarWidth + 1, this.height, Theme.MENU_BORDER);
        graphics.fill(0, Theme.HEADER_HEIGHT - 1, this.width, Theme.HEADER_HEIGHT, Theme.MENU_BORDER);
        for (NavLabel label : this.navLabels) {
            FlatButton.drawNavGroup(graphics, this.font, label.text(), NAV_MARGIN, label.y(),
                    this.sidebarWidth - 2 * NAV_MARGIN, this.sectionHeight, false, false);
        }
        var layerKey = Hotkeys.mapping("open_layers");
        if (layerKey != null && !layerKey.isUnbound()) {
            Ui.clipped(graphics, this.font, Component.translatable("litematicaplus.menu.layers_key",
                    Hotkeys.label(Hotkeys.modifiers("open_layers"), layerKey.getTranslatedKeyMessage())).getString(),
                    9, this.height - 12, this.sidebarWidth - 16, Theme.TEXT_DIM);
        }
        graphics.text(this.font, this.title, 10, (Theme.HEADER_HEIGHT - 9) / 2, Theme.TEXT_BRIGHT, true);
        String scope = Session.label(this.minecraft);
        int titleRight = 10 + this.font.width(this.title) + 14;
        int scopeRight = this.headerRightLimit;
        if (SessionStore.get().readOnly() && scopeRight - titleRight > 36) {
            Ui.wrapped(graphics, this.font, Component.translatable("litematicaplus.error.session_read_only"),
                    titleRight, 11, scopeRight - titleRight, 1, Theme.WARNING, mouseX, mouseY);
        } else if (!scope.isEmpty() && scopeRight - titleRight > 48) {
            int scopeWidth = scopeRight - titleRight;
            String shown = this.font.width(scope) > scopeWidth
                    ? ".." + this.font.plainSubstrByWidth(scope, Math.max(0, scopeWidth - 8), true) : scope;
            Ui.right(graphics, this.font, shown, scopeRight, 11, Theme.TEXT_DIM);
        }
        int contentX = this.sidebarWidth + Theme.PADDING;
        Ui.heading(graphics, this.font, this.tab.title(), contentX, Theme.HEADER_HEIGHT + 9, 1.0F, Theme.TEXT_BRIGHT);
        int ruleY = Theme.HEADER_HEIGHT + 22;
        Blueprint.dashed(graphics, contentX, ruleY, this.width - Theme.PADDING - contentX, Theme.DIVIDER);
        if (this.view != null) {
            Component summary = this.view.summary();
            int titleWidth = this.font.width(this.tab.title());
            int available = this.width - contentX - Theme.PADDING - titleWidth - 12;
            if (available > 40) {
                String text = summary.getString();
                String shown = this.font.width(text) > available
                        ? this.font.plainSubstrByWidth(text, available - 6) + ".." : text;
                int color = this.tab == Tab.DELTA ? Theme.TEXT_BRIGHT : Theme.TEXT_DIM;
                Ui.right(graphics, this.font, shown, this.width - Theme.PADDING, Theme.HEADER_HEIGHT + 13, color);
            }
            this.view.extract(graphics, mouseX, mouseY, delta);
        }
        super.extractRenderState(graphics);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (this.view != null && this.view.keyPressed(event)) {
            return true;
        }
        if (getFocused() instanceof Stepper stepper && stepper.editing() && stepper.keyPressed(event)) {
            return true;
        }
        if (event.key() == InputConstants.KEY_TAB && event.hasControlDown()) {
            cycleTab(!event.hasShiftDown());
            return true;
        }
        if (event.key() == InputConstants.KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (!typing(getFocused()) && Hotkeys.matches("open_menu", event)) {
            onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        if (this.view != null && this.view.keyReleased(event)) {
            return true;
        }
        return super.keyReleased(event);
    }

    @Override
    public void onClose() {
        Session.flush();
        this.minecraft.gui.setScreen(this.parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}

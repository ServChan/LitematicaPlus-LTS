package org.lts.litematicaplus.gametest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import org.lts.litematicaplus.LitematicaPlusConfig;
import org.lts.litematicaplus.engine.GhostEngine;
import org.lts.litematicaplus.gui.DeltaTestAccess;
import org.lts.litematicaplus.gui.HubScreen;
import org.lts.litematicaplus.gui.ListPanel;
import org.lts.litematicaplus.gui.RawMaterialsScreen;
import org.lts.litematicaplus.materials.MaterialList;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.schematic.SchematicIo;

final class UiSuite {
    private static final BlockPos ORIGIN = new BlockPos(4, -60, 4);
    private static final String[] CATEGORIES = {"rendering", "verify", "hud", "tools", "easy_place", "breaking",
            "materials", "hotkeys", "performance"};
    private static final int[][] SIZES = {{854, 480}, {1280, 720}, {1920, 1080}};

    private UiSuite() {
    }

    static void run(ClientGameTestContext context, TestSingleplayerContext world) {
        context.runOnClient(client -> DeltaTestAccess.register());
        world.getServer().runCommand("tp @p -2.5 -59 -2.5 -45 12");
        context.waitTicks(10);
        Path file = context.computeOnClient(client -> {
            Path target = PlacementManager.schematicsDirectory().resolve("gametest/house.litematic");
            try {
                SchematicIo.write(target, LitematicaPlusGameTest.house());
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
            return target;
        });
        SchematicPlacement placement = context.computeOnClient(client -> PlacementManager.get().create(file, ORIGIN));
        LitematicaPlusGameTest.settle(context, placement);
        Map<String, Long> previous = context.computeOnClient(client -> {
            LitematicaPlusConfig config = LitematicaPlusConfig.currentCopy();
            Map<String, Long> before = new LinkedHashMap<>(config.customMaterials);
            Map<String, Long> custom = new LinkedHashMap<>();
            custom.put("minecraft:pale_oak_slab", 100L);
            custom.put("minecraft:oak_fence", 30L);
            custom.put("minecraft:stone_brick_stairs", 50L);
            custom.put("minecraft:glass_pane", 64L);
            custom.put("minecraft:lantern", 10L);
            custom.put("minecraft:red_wool", 40L);
            config.customMaterials = custom;
            LitematicaPlusConfig.save(config);
            List<Item> items = new ArrayList<>();
            for (MaterialList.Entry entry : MaterialList.compute(GhostEngine.get().runtime(placement.id()),
                    client.player.getInventory(), MaterialList.Sort.MISSING)) {
                items.add(entry.item());
            }
            if (items.size() > 1) {
                PlacementManager.get().setCollected(placement, items.get(0), 5L);
                PlacementManager.get().setCollected(placement, items.get(1), MaterialList.Entry.ALL);
            }
            return before;
        });
        taskNavigation(context);
        screens(context, placement);
        context.runOnClient(client -> {
            LitematicaPlusConfig config = LitematicaPlusConfig.currentCopy();
            config.customMaterials = new LinkedHashMap<>(previous);
            LitematicaPlusConfig.save(config);
            PlacementManager.get().clearCollected(placement);
            PlacementManager.get().remove(placement);
        });
    }

    private static void raw(ClientGameTestContext context, String prefix, SchematicPlacement placement,
            List<String> problems) {
        context.setScreen(() -> new RawMaterialsScreen(null, RawMaterialsScreen.Source.placement(placement)));
        context.waitFor(client -> client.gui.screen() instanceof RawMaterialsScreen screen && screen.indexReady(), 400);
        context.waitTicks(25);
        audit(context, prefix + "raw_placement", problems);
        context.takeScreenshot(prefix + "raw_placement");
        context.setScreen(() -> new RawMaterialsScreen(null, RawMaterialsScreen.Source.customList()));
        context.waitTicks(25);
        audit(context, prefix + "raw_custom", problems);
        context.takeScreenshot(prefix + "raw_custom");
        hoverFirstRow(context);
        context.takeScreenshot(prefix + "raw_custom_tooltip");
    }

    private static void hoverFirstRow(ClientGameTestContext context) {
        int[] point = context.computeOnClient(client -> {
            for (GuiEventListener child : client.gui.screen().children()) {
                if (child instanceof ListPanel<?> list && list.getX() > client.gui.screen().width / 3) {
                    return new int[] {list.getX() + list.getWidth() / 3, list.getY() + 12};
                }
            }
            return null;
        });
        if (point == null) {
            return;
        }
        int scale = context.computeOnClient(client -> client.getWindow().getGuiScale());
        context.getInput().setCursorPos(point[0] * scale, point[1] * scale);
        context.waitTicks(10);
    }

    static void screens(ClientGameTestContext context) {
        screens(context, null);
    }

    static void screens(ClientGameTestContext context, SchematicPlacement placement) {
        List<String> problems = new ArrayList<>();
        for (int[] size : SIZES) {
            context.getInput().resizeWindow(size[0], size[1]);
            context.waitTicks(10);
            String prefix = "ui_" + size[0] + "_";
            for (HubScreen.Tab tab : HubScreen.availableTabs()) {
                context.setScreen(() -> new HubScreen(null, tab));
                context.waitTicks(tab == HubScreen.Tab.SCHEMATICS ? 25 : 8);
                String name = prefix + tab.name().toLowerCase(Locale.ROOT);
                audit(context, name, problems);
                context.takeScreenshot(name);
                if (tab == HubScreen.Tab.SETTINGS) {
                    settings(context, prefix, problems);
                }
            }
            if (placement != null) {
                raw(context, prefix, placement, problems);
            }
        }
        context.setScreen(() -> null);
        context.getInput().resizeWindow(854, 480);
        context.waitTicks(5);
        for (String problem : problems) {
            System.out.println("UI-AUDIT " + problem);
        }
        System.out.println("UI-AUDIT done, problems: " + problems.size());
    }

    private static void taskNavigation(ClientGameTestContext context) {
        context.setScreen(() -> new HubScreen(null, HubScreen.Tab.OVERVIEW));
        context.waitTicks(5);
        String zones = TestUi.text("litematicaplus.tab.zones");
        LitematicaPlusGameTest.require(!TestUi.hasLabel(context, zones), "zones should be hidden until More is opened");
        TestUi.clickLabel(context, TestUi.text("litematicaplus.menu.more", "▸"));
        context.takeScreenshot("task_navigation_expanded");
        TestUi.clickLabel(context, zones);
        requireTab(context, HubScreen.Tab.ZONES);
        TestUi.clickLabel(context, TestUi.text("litematicaplus.tab.overview"));
        for (HubScreen.Tab task : List.of(HubScreen.Tab.LAYERS, HubScreen.Tab.MATERIALS, HubScreen.Tab.VERIFIER)) {
            TestUi.clickLastLabel(context, TestUi.text("litematicaplus.tab." + task.name().toLowerCase(Locale.ROOT)));
            requireTab(context, task);
            TestUi.clickLabel(context, TestUi.text("litematicaplus.tab.overview"));
        }
        TestUi.clickLabel(context, TestUi.text("litematicaplus.menu.close"));
        LitematicaPlusGameTest.require(context.computeOnClient(client -> client.gui.screen() == null),
                "Back to game did not close the hub");
    }

    private static void requireTab(ClientGameTestContext context, HubScreen.Tab tab) {
        LitematicaPlusGameTest.require(
                context.computeOnClient(client -> client.gui.screen() instanceof HubScreen hub && hub.tab() == tab),
                "task navigation did not open " + tab);
    }

    private static void settings(ClientGameTestContext context, String prefix, List<String> problems) {
        String allCategories = TestUi.text("litematicaplus.settings.all_categories");
        if (TestUi.hasLabel(context, allCategories)) {
            search(context, prefix + "settings_search_advanced", "verify_block_data", problems);
            LitematicaPlusGameTest.require(TestUi.hasLabel(context, TestUi.text("litematicaplus.option.verify_block_data")),
                    "search did not find an option from a hidden category");
            search(context, prefix + "settings_basic", "", problems);
            TestUi.clickLabel(context, allCategories);
        }
        for (String category : CATEGORIES) {
            TestUi.clickLastLabel(context, TestUi.text("litematicaplus.settings.category." + category));
            context.waitTicks(3);
            for (int page = 1; page <= 6; page++) {
                String name = prefix + "settings_" + category + "_" + page;
                audit(context, name, problems);
                context.takeScreenshot(name);
                if (!nextPage(context)) {
                    break;
                }
            }
        }
        TestUi.clickLabel(context, TestUi.text("litematicaplus.settings.category.easy_place"));
        context.waitTicks(3);
        hover(context, TestUi.text("litematicaplus.option.easy_place"));
        context.takeScreenshot(prefix + "settings_hint");
        hover(context, TestUi.text("litematicaplus.tab.layers"));
        context.takeScreenshot(prefix + "sidebar_hint");
        TestUi.clickLabel(context, TestUi.text("litematicaplus.settings.category.rendering"));
        context.waitTicks(3);
        search(context, prefix + "settings_search", "ghost", problems);
        search(context, prefix + "settings_search_empty", "zzqx", problems);
        search(context, prefix + "settings_search_cleared", "", problems);
    }

    private static void search(ClientGameTestContext context, String name, String text, List<String> problems) {
        context.runOnClient(client -> {
            for (GuiEventListener child : List.copyOf(client.gui.screen().children())) {
                if (child instanceof net.minecraft.client.gui.components.EditBox box) {
                    client.gui.screen().setFocused(box);
                    box.setValue(text);
                    return;
                }
            }
            LitematicaPlusGameTest.require(false, "settings search field is missing");
        });
        context.waitTicks(3);
        audit(context, name, problems);
        context.takeScreenshot(name);
    }

    private static void hover(ClientGameTestContext context, String label) {
        int[] center = context.computeOnClient(client -> {
            for (GuiEventListener child : client.gui.screen().children()) {
                if (child instanceof AbstractWidget widget && widget.isVisible() && widget.getMessage().getString().equals(label)) {
                    return new int[] {widget.getX() + widget.getWidth() / 2, widget.getY() + widget.getHeight() / 2};
                }
            }
            return null;
        });
        if (center == null) {
            return;
        }
        int scale = context.computeOnClient(client -> client.getWindow().getGuiScale());
        context.getInput().setCursorPos(center[0] * scale, center[1] * scale);
        context.waitTicks(20);
    }

    private static boolean nextPage(ClientGameTestContext context) {
        Boolean active = context.computeOnClient(client -> {
            for (GuiEventListener child : client.gui.screen().children()) {
                if (child instanceof AbstractWidget widget && widget.isVisible() && widget.getMessage().getString().equals(">")) {
                    return widget.active;
                }
            }
            return false;
        });
        if (!active) {
            return false;
        }
        TestUi.clickLabel(context, ">");
        context.waitTicks(3);
        return true;
    }

    private static void audit(ClientGameTestContext context, String name, List<String> problems) {
        problems.addAll(context.computeOnClient(client -> {
            List<String> found = new ArrayList<>();
            int width = client.gui.screen().width;
            int height = client.gui.screen().height;
            List<AbstractWidget> widgets = new ArrayList<>();
            for (GuiEventListener child : client.gui.screen().children()) {
                if (child instanceof AbstractWidget widget && widget.isVisible()) {
                    widgets.add(widget);
                }
            }
            for (int i = 0; i < widgets.size(); i++) {
                AbstractWidget a = widgets.get(i);
                ScreenRectangle ra = a.getRectangle();
                if (ra.left() < 0 || ra.top() < 0 || ra.right() > width || ra.bottom() > height || ra.width() <= 0) {
                    found.add(name + ": out of screen " + describe(a) + " in " + width + "x" + height);
                }
                for (int j = i + 1; j < widgets.size(); j++) {
                    AbstractWidget b = widgets.get(j);
                    ScreenRectangle rb = b.getRectangle();
                    if (ra.left() < rb.right() && rb.left() < ra.right() && ra.top() < rb.bottom() && rb.top() < ra.bottom()) {
                        found.add(name + ": overlap " + describe(a) + " / " + describe(b));
                    }
                }
            }
            return found;
        }));
    }

    private static String describe(AbstractWidget widget) {
        ScreenRectangle r = widget.getRectangle();
        return "'" + widget.getMessage().getString() + "' " + widget.getClass().getSimpleName() + "@" + r.left() + ","
                + r.top() + " " + r.width() + "x" + r.height();
    }
}

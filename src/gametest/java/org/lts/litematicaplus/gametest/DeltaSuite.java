package org.lts.litematicaplus.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.lts.litematicaplus.gui.DeltaTestAccess;
import org.lts.litematicaplus.gui.HubScreen;
import org.lts.litematicaplus.gui.ListPanel;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.schematic.RegionBuilder;
import org.lts.litematicaplus.schematic.Schematic;
import org.lts.litematicaplus.schematic.SchematicIo;
import org.lts.litematicaplus.schematic.SchematicMetadata;

final class DeltaSuite {
    private DeltaSuite() {}

    static void run(ClientGameTestContext context, TestSingleplayerContext world) {
        BlockPos origin = new BlockPos(6, -60, 6);
        world.getServer().runCommand("tp @p 4 -58 4");
        world.getServer().runCommand("setblock 6 -60 6 minecraft:gold_block");
        world.getServer().runCommand("setblock 7 -60 6 minecraft:gold_block");
        world.getConnection().waitForChunksRender();
        SchematicPlacement original = context.computeOnClient(client -> {
            DeltaTestAccess.register();
            RegionBuilder builder = new RegionBuilder("Main", 0, 0, 0, 2, 1, 1);
            builder.set(0, 0, 0, Blocks.GOLD_BLOCK.defaultBlockState());
            builder.set(1, 0, 0, Blocks.GOLD_BLOCK.defaultBlockState());
            SchematicMetadata metadata = new SchematicMetadata();
            metadata.name = "Delta test";
            metadata.totalBlocks = 2;
            var path = PlacementManager.schematicsDirectory().resolve("Delta-test.litematic");
            try {
                SchematicIo.write(path, new Schematic(metadata, Map.of("Main", builder.build())));
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
            return PlacementManager.get().create(path, origin);
        });
        LitematicaPlusGameTest.settle(context, original);
        SchematicPlacement decoy = context.computeOnClient(client -> {
            PlacementManager manager = PlacementManager.get();
            SchematicPlacement alternate = manager.create(PlacementManager.resolve(original.file()), new BlockPos(25, -60, 25));
            manager.rename(alternate, "Other placement");
            manager.select(alternate);
            return alternate;
        });
        context.setScreen(() -> new HubScreen(null, HubScreen.Tab.DELTA));
        context.waitTicks(12);
        LitematicaPlusGameTest.require(TestUi.hasLabel(context, TestUi.text("litematicaplus.delta.access"))
                && !TestUi.hasLabel(context, TestUi.text("litematicaplus.delta.tab")),
                "the protected hub must stay hidden until the account is approved");
        context.takeScreenshot("delta_access");
        enter(context, "url", System.getProperty("litematicaplus.deltaTest"));
        click(context, "connect");
        String ownerCode = System.getProperty("litematicaplus.deltaOwnerTest");
        if (ownerCode != null) {
            moderateRequests(context);
        }
        click(context, "publish");
        LitematicaPlusGameTest.require(context.computeOnClient(client -> client.gui.screen().children().stream()
                .filter(child -> child instanceof AbstractWidget widget && widget.active)
                .noneMatch(child -> ((AbstractWidget) child).getMessage().getString()
                        .equals(TestUi.text("litematicaplus.delta.confirm_upload")))),
                "the upload picker must wait for an explicit selection");
        clickRow(context);
        context.takeScreenshot("delta_upload_picker");
        click(context, "confirm_upload");
        context.runOnClient(client -> PlacementManager.get().remove(decoy));
        click(context, "copy_coords");
        LitematicaPlusGameTest.require(context.computeOnClient(client -> client.keyboardHandler.getClipboard())
                .equals("6 -60 6"), "the overview should copy the shared coordinates");
        context.takeScreenshot("delta_overview");
        click(context, "back_projects");
        clickRow(context);
        context.waitTicks(55);
        context.takeScreenshot("delta_atlas");
        click(context, "open");
        click(context, "materials", "materials_short");
        TestUi.clickLabel(context, TestUi.text("litematicaplus.tab.overview"));
        click(context, "tab");
        clickRow(context);
        LitematicaPlusGameTest.require(TestUi.hasLabel(context, TestUi.text("litematicaplus.delta.deliver")),
                "returning to the hub should restore the materials page");
        context.setScreen(() -> null);
        context.setScreen(() -> new HubScreen(null, HubScreen.Tab.DELTA));
        clickRow(context);
        LitematicaPlusGameTest.require(context.computeOnClient(client -> DeltaTestAccess.logins()) == 1,
                "switching tabs and reopening the menu should reuse the approved session");
        click(context, "assign");
        clickRow(context);
        enter(context, "task_goal", "2");
        click(context, "assign_confirm");
        click(context, "atlas_return", "return_task");
        click(context, "assign_self", "atlas_take_short");
        click(context, "assign_confirm");
        click(context, "my_tasks", "my_tasks_short");
        clickRow(context);
        context.takeScreenshot("delta_tasks");
        click(context, "mark_collected");
        if (Boolean.getBoolean("litematicaplus.deltaSlowTest")) {
            click(context, "outbox", "outbox_short");
            clickRow(context);
            context.takeScreenshot("delta_outbox_retry");
            click(context, "back_resources");
        }
        context.takeScreenshot("delta_materials");
        clickRow(context);
        click(context, "atlas_correct", "atlas_correct_short");
        enter(context, "reduce_amount", "1");
        click(context, "reduce_delivery");
        context.waitTicks(20);
        context.takeScreenshot("delta_reduction");
        click(context, "points");
        enter(context, "point_name", "Warehouse");
        click(context, "point_add");
        clickRow(context);
        click(context, "point_copy");
        String coordinates = context.computeOnClient(client -> client.keyboardHandler.getClipboard());
        LitematicaPlusGameTest.require(coordinates.split(" ").length == 3, "shared point should copy XYZ");
        click(context, "point_track");
        context.takeScreenshot("delta_points");
        click(context, "overview", "overview_short");
        assertOverviewActionsRemainAvailable(context, ownerCode != null);
        click(context, "place");
        if (Boolean.getBoolean("litematicaplus.deltaSlowTest")) {
            context.waitFor(DeltaTestAccess::receiving, 250);
            context.takeScreenshot("delta_download_partial");
            click(context, "download_cancel");
            LitematicaPlusGameTest.require(context.computeOnClient(client ->
                    client.gui.screen() instanceof HubScreen && PlacementManager.get().placements().size() == 1),
                    "cancelled download must leave the shared placement uncreated");
            click(context, "place");
            context.waitFor(DeltaTestAccess::receiving, 250);
        }
        context.waitFor(client -> client.gui.screen() instanceof HubScreen
                && PlacementManager.get().placements().size() == 2, 500);
        SchematicPlacement downloaded = context.computeOnClient(client -> PlacementManager.get().selected());
        LitematicaPlusGameTest.require(downloaded != original && downloaded.origin().equals(origin),
                "shared placement should download with original world coordinates");
        LitematicaPlusGameTest.settle(context, downloaded);
        click(context, "build");
        context.waitTicks(40);
        click(context, "edit_project_short");
        context.takeScreenshot("delta_project_settings");
        replaceField(context, "project_name", "Delta renamed");
        replaceField(context, "coordinate_x", "9");
        click(context, "save_project");
        click(context, "copy_coords");
        context.waitFor(client -> client.keyboardHandler.getClipboard().equals("9 -60 6"), 250);
        click(context, "place");
        LitematicaPlusGameTest.require(context.computeOnClient(client -> downloaded.origin().equals(new BlockPos(9, -60, 6))
                && downloaded.name().equals("Delta renamed")), "placing again should apply the shared placement settings");
        click(context, "history");
        context.waitTicks(8);
        context.takeScreenshot("delta_history");
        context.getInput().resizeWindow(640, 480);
        context.waitTicks(10);
        click(context, "overview", "overview_short");
        context.takeScreenshot("delta_compact_overview");
        click(context, "materials", "materials_short");
        context.takeScreenshot("delta_compact_materials");
        click(context, "overview", "overview_short");
        click(context, "edit_project_short");
        click(context, "delete_project_short");
        context.takeScreenshot("delta_delete_confirmation");
        click(context, "confirm_delete_project");
        click(context, "publish");
        LitematicaPlusGameTest.require(context.computeOnClient(client -> PlacementManager.get().placements().contains(downloaded)),
                "deleting a shared project must keep its local placement");
        context.setScreen(() -> null);
    }

    private static void assertOverviewActionsRemainAvailable(ClientGameTestContext context, boolean owner) {
        List<String> labels = new ArrayList<>(List.of(TestUi.text("litematicaplus.delta.place"),
                TestUi.text("litematicaplus.delta.build")));
        if (owner) {
            labels.add(TestUi.text("litematicaplus.delta.requests"));
        }
        Predicate<Minecraft> available = client -> client.gui.screen().children().stream()
                .filter(child -> child instanceof AbstractWidget widget && widget.isVisible() && widget.active
                        && labels.contains(widget.getMessage().getString())).count() == labels.size();
        context.waitFor(available, 250);
        for (int tick = 0; tick < 120; tick++) {
            context.waitTicks(1);
            LitematicaPlusGameTest.require(context.computeOnClient(available::test),
                    "background refresh should not disable project actions");
        }
    }

    private static void moderateRequests(ClientGameTestContext context) {
        click(context, "requests");
        enter(context, "nick", "NewInvite");
        click(context, "approve_request");
        click(context, "block_member");
        click(context, "confirm_block");
        context.takeScreenshot("delta_requests_blocked");
        click(context, "unblock_member");
        click(context, "refresh");
        context.takeScreenshot("delta_requests");
        click(context, "back_projects");
    }

    private static void replaceField(ClientGameTestContext context, String key, String value) {
        String label = TestUi.text("litematicaplus.delta." + key);
        context.runOnClient(client -> client.gui.screen().children().stream()
                .filter(child -> child instanceof EditBox field && field.getMessage().getString().equals(label))
                .map(EditBox.class::cast).findFirst().orElseThrow().setValue(value));
    }

    private static void enter(ClientGameTestContext context, String key, String text) {
        click(context, key);
        context.getInput().typeChars(text);
        context.waitTicks(3);
    }

    private static void click(ClientGameTestContext context, String key, String... alternatives) {
        List<String> labels = new ArrayList<>();
        labels.add(TestUi.text("litematicaplus.delta." + key));
        for (String alternative : alternatives) {
            labels.add(TestUi.text("litematicaplus.delta." + alternative));
        }
        context.waitFor(client -> client.gui.screen().children().stream().anyMatch(child ->
                child instanceof AbstractWidget widget && widget.isVisible() && widget.active
                        && labels.contains(widget.getMessage().getString())), 250);
        String label = labels.stream().filter(candidate -> TestUi.hasLabel(context, candidate)).findFirst().orElseThrow();
        TestUi.clickLabel(context, label);
        context.waitTicks(6);
    }

    private static void clickRow(ClientGameTestContext context) {
        context.waitFor(client -> client.gui.screen().children().stream()
                .anyMatch(child -> child instanceof ListPanel<?> list && !list.items().isEmpty()), 250);
        int[] point = context.computeOnClient(client -> {
            var list = client.gui.screen().children().stream().filter(child -> child instanceof ListPanel<?>)
                    .map(child -> (ListPanel<?>) child).findFirst().orElseThrow();
            int scale = client.getWindow().getGuiScale();
            return new int[] {(list.getX() + 10) * scale, (list.getY() + 12) * scale};
        });
        context.getInput().setCursorPos(point[0], point[1]);
        context.waitTicks(2);
        context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
        context.waitTicks(5);
    }
}

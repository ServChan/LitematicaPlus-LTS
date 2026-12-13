package org.lts.litematicaplus.gui;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import org.lts.litematicaplus.Session;

final class DeltaNavigation {
    private record Target(String projectId, String world, DeltaApi.Point point) {}

    private static final String[] DIRECTIONS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};
    private static Target target;

    private DeltaNavigation() {}

    static boolean tracking(DeltaApi.Point point) {
        return target != null && point != null && target.point().id().equals(point.id());
    }

    static void toggle(DeltaApi.Project project, DeltaApi.Point point) {
        target = tracking(point) ? null : new Target(project.id(), project.world(), point);
    }

    static void reconcileProjects(List<DeltaApi.Project> projects) {
        Target current = target;
        if (current != null && projects.stream().noneMatch(project -> project.id().equals(current.projectId()))) {
            clear();
        }
    }

    static void reconcilePoints(String project, List<DeltaApi.Point> points) {
        Target current = target;
        if (current != null && current.projectId().equals(project)
                && points.stream().noneMatch(point -> point.id().equals(current.point().id()))) {
            clear();
        }
    }

    static void clear() {
        target = null;
    }

    static void render(GuiGraphicsExtractor graphics) {
        Minecraft minecraft = Minecraft.getInstance();
        if (target == null || minecraft.player == null || minecraft.level == null
                || minecraft.gui.screen() != null || !DeltaWorld.matches(target.world(), Session.world(minecraft))
                || !target.point().dimension().equals(Session.dimension(minecraft))) {
            return;
        }
        DeltaApi.Point point = target.point();
        double dx = point.x() + 0.5 - minecraft.player.getX();
        double dy = point.y() - minecraft.player.getY();
        double dz = point.z() + 0.5 - minecraft.player.getZ();
        double turn = Math.toDegrees(Math.atan2(-dx, dz)) - minecraft.player.getYRot();
        int sector = Math.floorMod(Math.round(turn / 45), DIRECTIONS.length);
        long distance = Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz));
        Component text = Component.translatable("litematicaplus.delta.navigation_hud",
                DIRECTIONS[sector], point.name(), distance, point.coordinates());
        int limit = graphics.guiWidth() - 20;
        int width = Math.min(limit, minecraft.font.width(text));
        int x = (graphics.guiWidth() - width) / 2;
        graphics.fill(x - 4, 25, x + width + 4, 39, 0xb0000000);
        Ui.clipped(graphics, minecraft.font, text.getString(), x, 28, width, Theme.TEXT_BRIGHT);
    }
}

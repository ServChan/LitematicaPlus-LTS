package org.lts.litematicaplus.compat;

import java.util.function.IntUnaryOperator;
import org.lts.litematicaplus.LitematicaPlusConfig;
import org.lts.litematicaplus.hud.InfoHud;

public final class WorkshopHudSpace implements IntUnaryOperator {
    @Override
    public int applyAsInt(int width) {
        var config = LitematicaPlusConfig.current();
        if (!config.hudEnabled) return 0;
        int panelStart = InfoHud.left(width, config.hudX);
        int panelWidth = width - InfoHud.left(width, 1) - InfoHud.left(width, 0);
        int left = Math.max(0, panelStart - 16);
        int right = Math.max(0, width - panelStart - panelWidth - 16);
        return right >= left ? right : -left;
    }
}

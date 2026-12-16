package org.lts.litematicaplus;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lts.litematicaplus.util.Notify;

public final class NewPlayerHint {
    private static final int DELAY_TICKS = 40;
    private static int readyTicks;

    private NewPlayerHint() {
    }

    static void tick(Minecraft minecraft) {
        if (LitematicaPlusConfig.current().entryHintSeen) {
            return;
        }
        if (minecraft.level == null || minecraft.player == null || minecraft.gui.screen() != null
                || minecraft.gui.overlay() != null) {
            readyTicks = 0;
            return;
        }
        if (++readyTicks < DELAY_TICKS) {
            return;
        }
        Component key = menuBinding();
        Notify.chat(key == null ? Component.translatable("litematicaplus.guide.entry_unbound")
                : Component.translatable("litematicaplus.guide.entry", key));
        markSeen();
    }

    public static void markSeen() {
        if (LitematicaPlusConfig.current().entryHintSeen) {
            return;
        }
        LitematicaPlusConfig config = LitematicaPlusConfig.currentCopy();
        config.entryHintSeen = true;
        LitematicaPlusConfig.save(config);
    }

    public static Component menuBinding() {
        var key = Hotkeys.mapping("open_menu");
        return key == null || key.isUnbound() ? null
                : Hotkeys.label(Hotkeys.modifiers("open_menu"), key.getTranslatedKeyMessage());
    }
}

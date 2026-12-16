package org.lts.litematicaplus.gui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import org.junit.jupiter.api.Test;

class PreviewInputTest {
    @Test
    void panRequiresRightPressAndEndsOnReleaseFocusLossOrSourceChange() {
        var preview = new PreviewWidget(0, 0, 100, 100, null, "");
        preview.setVisible(true);
        preview.setFocused(true);
        var right = new MouseButtonEvent(8, 8, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_RIGHT, 0));
        var left = new MouseButtonEvent(8, 8, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0));
        assertFalse(preview.capturesPan(right));
        preview.onClick(left, false);
        assertFalse(preview.capturesPan(right));
        preview.onClick(right, false);
        assertTrue(preview.capturesPan(right));
        assertFalse(preview.capturesPan(left));
        preview.mouseDragged(right, 15, -5);
        preview.mouseReleased(right);
        assertFalse(preview.capturesPan(right));
        preview.onClick(right, false);
        preview.setFocused(false);
        assertFalse(preview.capturesPan(right));
        preview.setFocused(true);
        preview.onClick(right, false);
        preview.setSource(null, "");
        assertFalse(preview.capturesPan(right));
    }
}

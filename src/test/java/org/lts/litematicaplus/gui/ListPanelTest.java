package org.lts.litematicaplus.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

class ListPanelTest {
    private static ListPanel<Integer> panel(int height) {
        ListPanel<Integer> list = new ListPanel<>(10, 10, 100, height, 20, Component.empty(),
                (graphics, font, item, x, y, width, rowHeight, selected, hovered) -> { });
        list.setItems(List.of(0, 1, 2, 3, 4, 5));
        list.setFocused(true);
        return list;
    }

    private static MouseButtonEvent mouse(double x, double y) {
        return new MouseButtonEvent(x, y, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0));
    }

    @Test
    void keyboardFollowsSelectionAndVisibleRows() {
        var list = panel(42);
        assertTrue(list.keyPressed(new KeyEvent(InputConstants.KEY_END, 0, 0, false)));
        assertEquals(5, list.selectedIndex());
        assertEquals(List.of(4, 5), list.visibleItems());
    }

    @Test
    void disabledOrHiddenPanelDoesNotConsumeKeysOrWheel() {
        var list = panel(42);
        list.active = false;
        assertFalse(list.keyPressed(new KeyEvent(InputConstants.KEY_END, 0, 0, false)));
        assertFalse(list.mouseScrolled(32, 24, 0, -1));
        list.active = true;
        list.setVisible(false);
        assertFalse(list.keyPressed(new KeyEvent(InputConstants.KEY_END, 0, 0, false)));
        assertFalse(list.mouseScrolled(32, 24, 0, -1));
        assertEquals(-1, list.selectedIndex());
        assertEquals(0, list.scroll());
    }

    @Test
    void tinyViewHasContainedMovableThumbAndKeepsTopOfSelectedRow() {
        for (int view = 2; view <= 48; view++) {
            int thumb = ListPanel.thumbHeight(view, 1000);
            assertTrue(thumb > 0 && thumb < view);
        }
        var list = panel(12);
        list.select(4);
        assertEquals(80, list.scroll());
        assertEquals(List.of(4), list.visibleItems());
        list.setScroll(0);
        list.keyPressed(new KeyEvent(InputConstants.KEY_END, 0, 0, false));
        list.setScroll(0);
        list.keyPressed(new KeyEvent(InputConstants.KEY_END, 0, 0, false));
        assertEquals(List.of(5), list.visibleItems());
    }

    @Test
    void navigatingPastParentDirectoryOnlyActivatesOnEnterOrMouseClick() {
        var list = panel(42);
        List<Integer> opened = new java.util.ArrayList<>();
        list.activateOnClick(item -> item == 0).onActivate(opened::add);
        list.keyPressed(new KeyEvent(InputConstants.KEY_DOWN, 0, 0, false));
        assertEquals(0, list.selectedIndex());
        assertTrue(opened.isEmpty());
        list.keyPressed(new KeyEvent(InputConstants.KEY_RETURN, 0, 0, false));
        list.onClick(mouse(50, 35), false);
        assertEquals(List.of(0), opened);
        list.onClick(mouse(50, 35), true);
        list.onClick(mouse(50, 15), false);
        assertEquals(List.of(0, 1, 0), opened);
    }

    @Test
    void bottomFrameMustNotPickHiddenRow() {
        var list = panel(42);
        list.onClick(mouse(50, 51), false);
        assertEquals(-1, list.selectedIndex());
    }

    @Test
    void draggingAcrossTheBarAfterClickingContentDoesNotStartScrolling() {
        var list = panel(42);
        list.onClick(mouse(50, 12), false);
        list.onDrag(mouse(108, 48), 58, 36);
        assertEquals(0, list.scroll());
    }

    @Test
    void grabbingThumbDoesNotJumpAndReleaseEndsCapture() {
        var list = panel(42);
        list.setScroll(40);
        list.onClick(mouse(108, 23), false);
        assertEquals(40, list.scroll());
        list.onDrag(mouse(108, 55), 0, 32);
        assertEquals(list.maxScroll(), list.scroll());
        list.onRelease(mouse(108, 55));
        list.onDrag(mouse(108, 12), 0, -43);
        assertEquals(list.maxScroll(), list.scroll());
    }
}

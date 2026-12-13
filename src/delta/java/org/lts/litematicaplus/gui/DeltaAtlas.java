package org.lts.litematicaplus.gui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.world.item.Items;
import org.lts.litematicaplus.preview.PreviewService;

final class DeltaAtlas {
    static final int SURFACE = 0xff27191e;
    static final int PREVIEW = 0xff38222a;
    static final int BORDER = 0xff66424c;
    static final int ACCENT = 0xffffc0bf;
    static final int MUTED = 0xffe0bfc1;

    private DeltaAtlas() {}

    static void surface(GuiGraphicsExtractor graphics, int x, int y, int width, int height) {
        graphics.fill(x, y, x + width, y + height, SURFACE);
        graphics.outline(x, y, width, height, BORDER);
    }

    static void preview(GuiGraphicsExtractor graphics, Font font, PreviewService.Source source,
            String placeholder, int x, int y, int width, int height) {
        graphics.fill(x, y, x + width, y + height, PREVIEW);
        if (source != null && PreviewService.enabled()) {
            PreviewService.Entry entry = PreviewService.get(source);
            if (entry.status() == PreviewService.Status.READY && entry.texture() != null) {
                int side = Math.min(width, height);
                int size = entry.textureSize();
                graphics.blit(RenderPipelines.GUI_TEXTURED, entry.texture(), x + (width - side) / 2,
                        y + (height - side) / 2, 0.0F, 0.0F, side, side, size, size, size, size);
                return;
            }
            String key = entry.status() == PreviewService.Status.FAILED ? "failed"
                    : entry.status() == PreviewService.Status.EMPTY ? "empty" : "generating";
            placeholder = net.minecraft.network.chat.Component.translatable("litematicaplus.preview." + key).getString();
        }
        int middle = x + width / 2;
        for (int offset = 10; offset < width - 4; offset += 10) {
            graphics.fill(x + offset, y, x + offset + 1, y + height, 0xff492c36);
        }
        for (int offset = 9; offset < height; offset += 9) {
            graphics.fill(x, y + offset, x + width, y + offset + 1, 0xff492c36);
        }
        if (height >= 30) {
            graphics.fakeItem(Items.MAP.getDefaultInstance(), middle - 8, y + (height - 29) / 2);
        }
        Ui.clipped(graphics, font, placeholder, Math.max(x + 3, middle - font.width(placeholder) / 2),
                y + height - 11, width - 6, MUTED);
    }
}

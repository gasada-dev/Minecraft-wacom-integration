package dev.artmap.pen;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

import java.util.concurrent.TimeUnit;

final class PenHints {
    private static final long VISIBLE_NANOS = TimeUnit.SECONDS.toNanos(6);
    private Component hotbarMessage;
    private long shownAt;

    void show(Minecraft mc, PenConfig.HintLocation location, Component message) {
        if (mc.player == null) return;
        if (location == PenConfig.HintLocation.HOTBAR) {
            hotbarMessage = message;
            shownAt = System.nanoTime();
        } else {
            clear();
            mc.gui.hud.getChat().addClientSystemMessage(Component.literal("[ArtMapPen] ").append(message));
        }
    }

    void clear() {
        hotbarMessage = null;
    }

    void render(Minecraft mc, GuiGraphicsExtractor graphics) {
        if (hotbarMessage == null) return;
        if (System.nanoTime() - shownAt >= VISIBLE_NANOS) {
            clear();
            return;
        }
        if (mc.player == null || mc.gui.screen() != null) return;

        int width = mc.getWindow().getGuiScaledWidth();
        int height = mc.getWindow().getGuiScaledHeight();
        if (width < 36 || height < 54) return;
        var font = mc.font;
        var lines = font.split(hotbarMessage, Math.min(320, width - 24));
        int rowHeight = font.lineHeight + 2;
        int boxWidth = 0;
        for (var line : lines) boxWidth = Math.max(boxWidth, font.width(line));

        // Leave room for the vanilla action bar and the rows of status icons.
        int bottom = height - (height >= 144 ? 83 : 43);
        int top = Math.max(4, bottom - lines.size() * rowHeight);
        int left = (width - boxWidth) / 2;
        int visibleBottom = Math.min(height - 29, top + lines.size() * rowHeight);
        graphics.fill(left - 6, top - 4, left + boxWidth + 6, visibleBottom + 2, 0xe0161b23);
        for (var line : lines) {
            if (top + font.lineHeight > visibleBottom) break;
            graphics.text(font, line, (width - font.width(line)) / 2, top, 0xfff5f3ee, true);
            top += rowHeight;
        }
    }
}

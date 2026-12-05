package dev.artmap.pen;

import com.mojang.blaze3d.platform.InputConstants;
import dev.isxander.yacl3.api.Controller;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.api.utils.Dimension;
import dev.isxander.yacl3.gui.AbstractWidget;
import dev.isxander.yacl3.gui.YACLScreen;
import dev.isxander.yacl3.gui.controllers.ControllerWidget;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;

/** Key capture returns the chosen key to YACL as a pending value. */
record PenKeyController(Option<InputConstants.Key> option, BooleanSupplier hasConflict) implements Controller<InputConstants.Key> {
    @Override
    public Component formatValue() {
        Component label = option.pendingValue().getDisplayName();
        return hasConflict.getAsBoolean() ? label.copy().withStyle(ChatFormatting.RED) : label;
    }

    @Override
    public AbstractWidget provideWidget(YACLScreen screen, Dimension<Integer> dimension) {
        return new ControllerWidget<>(this, screen, dimension) {
            @Override protected int getHoveredControlWidth() { return getUnhoveredControlWidth(); }

            @Override
            public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
                return event.button() == InputConstants.MOUSE_BUTTON_LEFT && isMouseOver(event.x(), event.y()) && capture();
            }

            @Override
            public boolean keyPressed(KeyEvent event) {
                return focused && event.isSelection() && capture();
            }

            private boolean capture() {
                if (!isAvailable()) return false;
                playDownSound();
                client.gui.setScreen(new CaptureScreen(screen, option));
                return true;
            }
        };
    }

    private static final class CaptureScreen extends Screen {
        private final Screen parent;
        private final Option<InputConstants.Key> binding;

        CaptureScreen(Screen parent, Option<InputConstants.Key> binding) {
            super(binding.name());
            this.parent = parent;
            this.binding = binding;
        }

        @Override
        protected void init() {
            var layout = new HeaderAndFooterLayout(this);
            layout.addTitleHeader(title, font);
            layout.addToContents(new MultiLineTextWidget(Component.translatable("artmap_pen.config.key_capture"), font)
                    .setMaxWidth(Math.min(286, Math.max(1, width - 28))).setCentered(true));
            var actions = LinearLayout.horizontal().spacing(8);
            int buttonWidth = Math.min(135, Math.max(1, (width - 28) / 2));
            actions.addChild(Button.builder(Component.translatable("artmap_pen.config.key_unbind"),
                    button -> select(InputConstants.UNKNOWN)).width(buttonWidth).build());
            actions.addChild(Button.builder(Component.translatable("gui.cancel"), button -> onClose())
                    .width(buttonWidth).build());
            layout.addToFooter(actions);
            layout.arrangeElements();
            layout.visitWidgets(this::addRenderableWidget);
        }

        @Override
        public boolean keyPressed(KeyEvent event) {
            if (event.isEscape()) onClose();
            else select(InputConstants.getKey(event));
            return true;
        }

        private void select(InputConstants.Key key) {
            binding.requestSet(key);
            onClose();
        }

        @Override public void onClose() { minecraft.gui.setScreen(parent); }
    }
}

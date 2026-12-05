package dev.artmap.pen;

import com.mojang.blaze3d.platform.InputConstants;
import dev.artmap.pen.input.AutoPen;
import dev.artmap.pen.input.PenInput;
import dev.artmap.pen.input.SdlPen;
import dev.artmap.pen.input.WintabPen;
import dev.artmap.pen.math.CanvasAim;
import dev.artmap.pen.math.CanvasViewport;
import dev.artmap.pen.math.CanvasViewport.Point;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;

/**
 * Fabric client-only, no custom packets. ArtMap gets regular player look + item-use actions.
 * F6: sample four canvas corners with the ordinary mouse. F7: display canvas. F8: pen mode.
 * F9: pen debugging. F10: Y flip. No auto-painting on entering the mode.
 */
public final class ArtMapPenClient implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("ArtMapPen");

    private static final String[] CORNERS = {
            "top_left", "top_right", "bottom_right", "bottom_left"
    };
    private PenConfig config;
    private PenInput pen;
    private PenConfig.InputMode activeInputMode;
    private final CanvasAim.Angle[] measured = new CanvasAim.Angle[4];
    private Vec3 measuredEye;
    private CanvasAim calibration;
    private Vec3 referenceEye;
    private ClientLevel currentLevel;
    private String currentWorld;
    private int nextCorner = 0;
    private boolean painting;
    private boolean pressedByPen;
    private boolean side1PreviouslyDown;
    private boolean side2PreviouslyDown;
    private int ticksWithNoPackets;
    private PenInput.Sample lastSample;
    private final DisplayCanvasHud display = new DisplayCanvasHud();
    private final PenHints hints = new PenHints();

    private KeyMapping toggle;
    private KeyMapping toggleDisplay;
    private KeyMapping calibrate;
    private KeyMapping status;
    private KeyMapping flipY;

    private static ArtMapPenClient INSTANCE;

    static PenConfig config() {
        return INSTANCE.config;
    }

    static List<KeyMapping> keyMappings() {
        return List.of(INSTANCE.calibrate, INSTANCE.toggleDisplay, INSTANCE.toggle, INSTANCE.status, INSTANCE.flipY);
    }

    @Override
    public void onInitializeClient() {
        INSTANCE = this;
        config = PenConfig.load();
        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath("artmap_pen", "controls"));
        calibrate = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.artmap_pen.calibrate", InputConstants.Type.KEYBOARD, InputConstants.KEY_F6, category));
        toggleDisplay = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.artmap_pen.toggle_display", InputConstants.Type.KEYBOARD, InputConstants.KEY_F7, category));
        toggle = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.artmap_pen.toggle", InputConstants.Type.KEYBOARD, InputConstants.KEY_F8, category));
        status = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.artmap_pen.debug", InputConstants.Type.KEYBOARD, InputConstants.KEY_F9, category));
        flipY = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.artmap_pen.flip_y", InputConstants.Type.KEYBOARD, InputConstants.KEY_F10, category));
        HudElementRegistry.attachElementBefore(VanillaHudElements.HOTBAR,
                Identifier.fromNamespaceAndPath("artmap_pen", "display_canvas"),
                (graphics, delta) -> renderDisplay(graphics));
        HudElementRegistry.replaceElement(VanillaHudElements.CROSSHAIR, original -> (graphics, delta) -> {
            if (!displayVisible(Minecraft.getInstance())) original.extractRenderState(graphics, delta);
        });
        HudElementRegistry.attachElementAfter(VanillaHudElements.OVERLAY_MESSAGE,
                Identifier.fromNamespaceAndPath("artmap_pen", "hints"), (graphics, delta) -> {
                    if (config.hintLocation == PenConfig.HintLocation.HOTBAR) hints.render(Minecraft.getInstance(), graphics);
                    else hints.clear();
                });
        ClientTickEvents.START_CLIENT_TICK.register(this::onTick);
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> {
            painting = false;
            releaseClick(mc);
            if (pen != null) pen.close();
        });
        LOGGER.info("ArtMap Pen Absolute initialized");
    }

    /** Referenced by SDL mouse mixin, called on client thread only. */
    public static boolean captureMouse() {
        ArtMapPenClient mod = INSTANCE;
        if (mod == null || !mod.painting || !mod.config.cancelPhysicalMouseInput) return false;
        Minecraft mc = Minecraft.getInstance();
        return mc.player != null && mc.gui.screen() == null && mc.isWindowActive();
    }

    /** Keep mouse look suppressed even when the player opts into left clicks. */
    public static boolean captureMouseButton(int button) {
        return captureMouse()
                && !(button == InputConstants.MOUSE_BUTTON_LEFT && INSTANCE.config.allowMouseLeftClick);
    }

    private void onTick(Minecraft mc) {
        if (currentLevel != mc.level) {
            hints.clear();
            if (painting) stop(mc, "world_changed");
            else if (nextCorner != 0) stopPen(mc);
            currentLevel = mc.level;
            currentWorld = worldKey(mc);
            nextCorner = 0;
            restoreCalibration();
        }
        while (calibrate.consumeClick()) captureCorner(mc);
        while (toggle.consumeClick()) toggle(mc);
        while (toggleDisplay.consumeClick()) toggleDisplay(mc);
        while (status.consumeClick()) showStatus(mc);
        while (flipY.consumeClick()) {
            config.flipY = !config.flipY;
            display.resetTrace();
            config.save();
            hint(mc, "flip_y", onOff(config.flipY));
        }
        if (!painting) {
            if (nextCorner != 0) pollCalibration(mc);
            return;
        }
        if (mc.player == null || mc.level == null || calibration == null) {
            stop(mc, "missing_canvas");
            return;
        }
        if (!atViewpoint(mc, referenceEye)) {
            stop(mc, "viewpoint_lost", keyName(toggle));
            return;
        }
        // Do not interact with inventories, chat or other windows.
        if (mc.gui.screen() != null || !mc.isWindowActive() || pen == null
                || (pen.isOpen() && !pen.isMinecraftFocused())) {
            releaseClick(mc);
            display.resetTrace();
            if (pen != null) pen.close();
            return;
        }
        CanvasViewport view = config.displayCanvas ? viewport(mc) : null;
        PenInput.Sample sample;
        try {
            if (!inputReady()) {
                releaseClick(mc);
                if (!openPen(mc)) {
                    stop(mc, "input_open_failed", inputName(), pen.error());
                    return;
                }
            }
            if (view != null && !display.hasMapFrame() && mc.player.tickCount % 10 == 0) {
                display.findMap(mc, referenceEye, calibration);
            }
            sample = pen.poll(config.tipButtonMask, config.pressureThreshold,
                    view == null || !config.showTrail ? null : packet -> previewPacket(view, packet));
        } catch (Throwable e) {
            LOGGER.warn("Pen polling failed", e);
            stop(mc, "input_interrupted");
            return;
        }
        if (sample == null) {
            display.record(null, false);
            if (++ticksWithNoPackets == 100) {
                hint(mc, "no_packets", inputName());
            }
            releaseClick(mc);
            return;
        }
        ticksWithNoPackets = 0;
        lastSample = sample;
        Point position = locate(view, sample.x(), sample.y());
        Point tap = sample.tappedDuringPoll() ? locate(view, sample.tapX(), sample.tapY()) : null;
        boolean touching = sample.touching() && position != null;
        // Aim at a short tap even when the tip moved before the tick.
        Point aim = !touching && tap != null ? tap : position;
        if (aim == null) {
            releaseClick(mc);
            return;
        }
        CanvasAim.Angle look = calibration.aim(aim.u(), aim.v());
        // Preserve the nearest yaw revolution so render interpolation does not spin 360°.
        float yaw = mc.player.getYRot() + Mth.wrapDegrees(look.yaw() - mc.player.getYRot());
        mc.player.setYRot(yaw);
        mc.player.setXRot(look.pitch());
        mc.player.setYHeadRot(yaw);
        boolean side1Now = position != null && sample.armed() && config.sideButton1Mask != 0
                && (sample.buttons() & config.sideButton1Mask) != 0;
        boolean side2Now = position != null && sample.armed() && config.sideButton2Mask != 0
                && (sample.buttons() & config.sideButton2Mask) != 0;
        if (side1Now && !side1PreviouslyDown) useSideButton(mc, config.sideButton1);
        if (side2Now && !side2PreviouslyDown) useSideButton(mc, config.sideButton2);
        side1PreviouslyDown = side1Now;
        side2PreviouslyDown = side2Now;
        KeyMapping key = drawKey(mc);
        // Initial click is the vanilla item-use/attack key, not a custom server packet.
        // Detect short taps that start and finish inside a single 20 Hz tick.
        if (tap != null) KeyMapping.click(KeyMappingHelper.getBoundKeyOf(key));
        setTipDown(mc, touching);
    }

    private Point locate(CanvasViewport view, double x, double y) {
        boolean wintab = activeInputMode == PenConfig.InputMode.WINTAB
                || pen instanceof AutoPen auto && auto.selected() == AutoPen.Source.WINTAB;
        double u = wintab && config.flipX ? 1.0 - x : x;
        double v = wintab && config.flipY ? 1.0 - y : y;
        return view == null ? new Point(u, v) : view.locate(u, v);
    }

    private static CanvasViewport viewport(Minecraft mc) {
        return CanvasViewport.fit(mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
    }

    private void previewPacket(CanvasViewport view, PenInput.Sample packet) {
        if (packet == null) display.record(null, false);
        else display.record(locate(view, packet.x(), packet.y()), packet.touching());
    }

    private boolean displayVisible(Minecraft mc) {
        return painting && config.displayCanvas && inputReady()
                && mc.player != null && mc.level == currentLevel && mc.gui.screen() == null && mc.isWindowActive();
    }

    private void renderDisplay(GuiGraphicsExtractor graphics) {
        Minecraft mc = Minecraft.getInstance();
        if (!displayVisible(mc)) return;
        CanvasViewport view = viewport(mc);
        PenInput.Sample sample;
        try {
            if (!pen.isMinecraftFocused()) return;
            sample = pen.preview(config.tipButtonMask, config.pressureThreshold,
                    config.showTrail ? packet -> previewPacket(view, packet) : null);
        } catch (Throwable e) {
            LOGGER.warn("Pen polling for the display failed", e);
            stop(mc, "input_interrupted");
            return;
        }
        if (sample == null) display.record(null, false);
        Point cursor = sample == null ? null : locate(null, sample.x(), sample.y());
        boolean onCanvas = cursor != null && view.locate(cursor.u(), cursor.v()) != null;
        display.render(mc, graphics, view, cursor, onCanvas && sample.touching(), config);
    }

    private void useSideButton(Minecraft mc, PenConfig.SideAction action) {
        if (action == PenConfig.SideAction.LEFT_CLICK)
            KeyMapping.click(KeyMappingHelper.getBoundKeyOf(mc.options.keyAttack));
        else if (action == PenConfig.SideAction.RIGHT_CLICK)
            KeyMapping.click(KeyMappingHelper.getBoundKeyOf(mc.options.keyUse));
    }

    private KeyMapping drawKey(Minecraft mc) {
        return config.drawButton == PenConfig.DrawButton.LEFT ? mc.options.keyAttack : mc.options.keyUse;
    }

    private void releaseClick(Minecraft mc) {
        setTipDown(mc, false);
        side1PreviouslyDown = false;
        side2PreviouslyDown = false;
    }

    private void setTipDown(Minecraft mc, boolean down) {
        if (down) {
            drawKey(mc).setDown(true);
        } else if (pressedByPen) {
            KeyMapping key = drawKey(mc);
            boolean leftHeld = (!config.cancelPhysicalMouseInput || config.allowMouseLeftClick)
                    && mc.gui.screen() == null && mc.isWindowActive() && mc.mouseHandler.isLeftPressed()
                    && key.matches(InputConstants.Type.MOUSE.getOrCreate(InputConstants.MOUSE_BUTTON_LEFT));
            key.setDown(leftHeld);
        }
        pressedByPen = down;
    }

    private void captureCorner(Minecraft mc) {
        if (mc.player == null || mc.gui.screen() != null || !mc.isWindowActive()) return;
        if (currentWorld == null) {
            hint(mc, "unknown_world");
            return;
        }
        if (painting) stopPen(mc);
        if (nextCorner == 0) {
            measuredEye = mc.player.getEyePosition();
            newInputSession();
            if (config.effectiveInputMode() == PenConfig.InputMode.AUTO) prepareInput(mc);
        }
        if (!atViewpoint(mc, measuredEye)) {
            nextCorner = 0;
            stopPen(mc);
            hint(mc, "calibration_moved", keyName(calibrate));
            return;
        }
        measured[nextCorner] = new CanvasAim.Angle(mc.player.getYRot(), mc.player.getXRot());
        int stored = nextCorner++;
        if (nextCorner < 4) {
            hint(mc, "calibration_next", stored + 1, hintText("corner." + CORNERS[nextCorner]), keyName(calibrate));
            return;
        }
        nextCorner = 0;
        stopPen(mc);
        try {
            calibration = CanvasAim.fromCorners(measured);
        } catch (IllegalArgumentException ex) {
            hint(mc, "calibration_invalid", keyName(calibrate));
            return;
        }
        referenceEye = measuredEye;
        config.calibration = new PenConfig.SavedCalibration(currentWorld,
                referenceEye.x, referenceEye.y, referenceEye.z, measured.clone());
        hint(mc, config.save() ? "calibration_saved" : "calibration_unsaved", keyName(toggle));
    }

    private static String worldKey(Minecraft mc) {
        if (mc.level == null) return null;
        String dimension = mc.level.dimension().identifier().toString();
        IntegratedServer localServer = mc.getSingleplayerServer();
        if (localServer != null) {
            return "local/" + localServer.getWorldPath(LevelResource.ROOT).normalize().getFileName() + "/" + dimension;
        }
        ServerData server = mc.getCurrentServer();
        if (server != null) return "server/" + server.ip + "/" + dimension;
        var connection = mc.getConnection();
        return connection == null ? null : "server/" + connection.getConnection().getRemoteAddress() + "/" + dimension;
    }

    private void restoreCalibration() {
        calibration = null;
        referenceEye = null;
        PenConfig.SavedCalibration saved = config.calibration;
        if (currentWorld == null || saved == null || !currentWorld.equals(saved.world())) return;
        try {
            calibration = saved.restoreAim();
            referenceEye = new Vec3(saved.eyeX(), saved.eyeY(), saved.eyeZ());
        } catch (IllegalArgumentException ex) {
            LOGGER.warn("Could not restore the saved canvas calibration", ex);
        }
    }

    private boolean atViewpoint(Minecraft mc, Vec3 eye) {
        return mc.player.getEyePosition().distanceToSqr(eye)
                <= config.maxEyeMovementBlocks * config.maxEyeMovementBlocks;
    }

    private void pollCalibration(Minecraft mc) {
        if (!(pen instanceof AutoPen)) return;
        if (mc.gui.screen() != null || !mc.isWindowActive() || (pen.isOpen() && !pen.isMinecraftFocused())
                || config.effectiveInputMode() != activeInputMode) {
            pen.close();
            return;
        }
        try {
            if (!pen.isOpen() && (!pen.error().isEmpty() || !pen.open(false))) return;
            lastSample = pen.poll(config.tipButtonMask, config.pressureThreshold, null);
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.warn("Pen polling during calibration failed", failure);
            newInputSession();
        }
    }

    private boolean requestsFullArea() {
        return config.effectiveInputMode().usesWinTabSettings() && config.displayCanvas && config.fullTabletArea;
    }

    private boolean inputReady() {
        return pen != null && activeInputMode == config.effectiveInputMode() && pen.isOpenFor(requestsFullArea());
    }

    private void newInputSession() {
        if (pen != null) pen.close();
        pen = null;
        lastSample = null;
    }

    private SdlPen sdlPen(Minecraft mc) {
        return new SdlPen(mc.getWindow().handle(),
                () -> mc.mouseHandler.isMouseGrabbed() && mc.gui.screen() == null);
    }

    private void prepareInput(Minecraft mc) {
        PenConfig.InputMode mode = config.effectiveInputMode();
        if (pen == null || activeInputMode != mode) {
            if (pen != null) pen.close();
            pen = switch (mode) {
                case AUTO -> new AutoPen(WintabPen::new, () -> sdlPen(mc));
                case WINTAB -> new WintabPen();
                case WINDOWS_INK, MACOS -> sdlPen(mc);
            };
            activeInputMode = mode;
        }
    }

    private boolean openPen(Minecraft mc) {
        prepareInput(mc);
        if (!pen.open(requestsFullArea())) return false;
        lastSample = null;
        ticksWithNoPackets = 0;
        display.close();
        if (config.displayCanvas) display.findMap(mc, referenceEye, calibration);
        return true;
    }

    private void toggleDisplay(Minecraft mc) {
        if (mc.player == null || mc.gui.screen() != null || !mc.isWindowActive()) return;
        boolean enable = !painting || !config.displayCanvas;
        boolean saved = true;
        if (config.displayCanvas != enable) {
            config.displayCanvas = enable;
            saved = config.save();
        }
        if (!painting) {
            toggle(mc);
            if (!saved) hint(mc, "display_unsaved");
            return;
        }
        releaseClick(mc);
        pen.close();
        hint(mc, saved ? (enable ? "display_shown" : "display_hidden") : "display_unsaved");
    }

    private void toggle(Minecraft mc) {
        if (painting) {
            stop(mc, "pen_off");
            return;
        }
        if (mc.player == null || mc.gui.screen() != null || !mc.isWindowActive()) return;
        if (calibration == null) {
            hint(mc, "calibration_required", keyName(calibrate));
            return;
        }
        if (!atViewpoint(mc, referenceEye)) {
            hint(mc, "wrong_viewpoint", keyName(toggle), keyName(calibrate));
            return;
        }
        try {
            newInputSession();
            if (!openPen(mc)) {
                hint(mc, "input_open_failed", inputName(), pen.error());
                return;
            }
            nextCorner = 0;
            painting = true;
            mc.options.keyAttack.setDown(false);
            mc.options.keyUse.setDown(false);
            hint(mc, "pen_ready", keyName(toggleDisplay), keyName(toggle), keyName(status));
        } catch (Throwable ex) {
            if (pen != null) pen.close();
            LOGGER.warn("Cannot open tablet", ex);
            hint(mc, "input_unavailable", inputName());
        }
    }

    private void stop(Minecraft mc, String reason, Object... args) {
        stopPen(mc);
        hint(mc, reason, args);
    }

    private void stopPen(Minecraft mc) {
        painting = false;
        display.close();
        releaseClick(mc);
        if (pen != null) pen.close();
    }

    private void showStatus(Minecraft mc) {
        if (config.effectiveInputMode() == PenConfig.InputMode.AUTO && pen instanceof AutoPen auto
                && !auto.isOpen() && !auto.error().isEmpty()) {
            hint(mc, "input_open_failed", Component.translatable("artmap_pen.config.action.auto"), auto.error());
            return;
        }
        Component coords = lastSample == null ? hintText("awaiting_pen") : Component.literal(String.format(Locale.ROOT,
                "x=%.3f  y=%.3f  pressure=%d  buttons=0x%X  tip=%s",
                lastSample.x(), lastSample.y(), lastSample.pressure(),
                lastSample.buttons(), lastSample.touching()));
        String packets = pen == null ? "-" : String.valueOf(pen.totalPackets());
        Component action = Component.translatable("artmap_pen.config.action."
                + (config.drawButton == PenConfig.DrawButton.LEFT ? "left" : "right"));
        Component area = pen != null && pen.isOpen()
                ? hintText(pen.fullAreaAccepted() ? "area_full" : "area_driver") : Component.literal("—");
        hint(mc, "diagnostics", onOff(painting), onOff(config.displayCanvas),
                hintText(calibration == null ? "calibration_missing" : "calibration_ready"), action,
                keyName(drawKey(mc)), inputName(), area, packets, coords);
    }

    private Component inputName() {
        return switch (config.effectiveInputMode()) {
            case AUTO -> {
                var source = pen instanceof AutoPen auto ? auto.selected() : null;
                yield hintText("auto_source", source == null ? hintText("waiting_for_pen")
                        : Component.literal(source == AutoPen.Source.WINTAB ? "WinTab" : "Windows Ink"));
            }
            case WINTAB -> Component.literal("WinTab");
            case WINDOWS_INK -> Component.literal("Windows Ink");
            case MACOS -> Component.literal("macOS (Cocoa)");
        };
    }

    private static Component keyName(KeyMapping mapping) {
        return mapping.isUnbound() ? hintText("unbound", Component.translatable(mapping.getName()))
                : mapping.getTranslatedKeyMessage();
    }

    private static Component onOff(boolean enabled) {
        return hintText(enabled ? "on" : "off");
    }

    private static Component hintText(String key, Object... args) {
        return Component.translatable("artmap_pen.hint." + key, args);
    }

    private void hint(Minecraft mc, String key, Object... args) {
        hints.show(mc, config.hintLocation, hintText(key, args));
    }
}

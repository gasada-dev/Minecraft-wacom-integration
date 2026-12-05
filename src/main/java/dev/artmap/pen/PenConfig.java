package dev.artmap.pen;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.artmap.pen.math.CanvasAim;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.system.Platform;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Client preferences and the last completed canvas calibration. */
public final class PenConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    static final double MIN_TRAIL_SECONDS = 0.1;
    static final double MAX_TRAIL_SECONDS = 5.0;
    private static final double DEFAULT_TRAIL_SECONDS = 0.35;

    public boolean flipY = true;
    public boolean flipX = false;
    public int tipButtonMask = 1;
    public int pressureThreshold = 1;
    public DrawButton drawButton = DrawButton.RIGHT;
    public boolean cancelPhysicalMouseInput = true;
    public boolean allowMouseLeftClick = false;
    public boolean displayCanvas = false;
    public boolean showTrail = true;
    public int trailColor = 0x8de4ea;
    public boolean showTrailOutline = true;
    public int trailOutlineColor = 0x144451;
    public double trailSeconds = DEFAULT_TRAIL_SECONDS;
    public boolean fullTabletArea = true;
    public InputMode inputMode = InputMode.AUTO;
    public HintLocation hintLocation = HintLocation.CHAT;
    public int sideButton1Mask = 2;
    public int sideButton2Mask = 4;
    public SideAction sideButton1 = SideAction.LEFT_CLICK;
    public SideAction sideButton2 = SideAction.NONE;
    public double maxEyeMovementBlocks = 0.05;
    SavedCalibration calibration;

    public enum DrawButton { RIGHT, LEFT }
    public enum SideAction { NONE, LEFT_CLICK, RIGHT_CLICK }
    public enum InputMode {
        AUTO, WINTAB, WINDOWS_INK, MACOS;

        boolean usesWinTabSettings() { return this == WINTAB || this == AUTO; }

        InputMode on(Platform platform) {
            if (platform == Platform.MACOSX) return MACOS;
            return this == MACOS ? WINTAB : this;
        }
    }
    public enum HintLocation { CHAT, HOTBAR }

    InputMode effectiveInputMode() {
        return inputMode.on(Platform.get());
    }

    record SavedCalibration(String world, double eyeX, double eyeY, double eyeZ, CanvasAim.Angle[] corners) {
        CanvasAim restoreAim() {
            if (world == null || world.isBlank()
                    || !Double.isFinite(eyeX) || !Double.isFinite(eyeY) || !Double.isFinite(eyeZ)) {
                throw new IllegalArgumentException("Invalid saved viewpoint");
            }
            return CanvasAim.fromCorners(corners);
        }
    }

    public static PenConfig load() {
        Path file = configFile();
        try {
            if (Files.isRegularFile(file)) {
                PenConfig c = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), PenConfig.class);
                if (c != null) {
                    if (c.inputMode == null) c.inputMode = InputMode.AUTO;
                    c.trailColor &= 0xffffff;
                    c.trailOutlineColor &= 0xffffff;
                    c.trailSeconds = Double.isFinite(c.trailSeconds)
                            ? Math.clamp(c.trailSeconds, MIN_TRAIL_SECONDS, MAX_TRAIL_SECONDS) : DEFAULT_TRAIL_SECONDS;
                    if (c.hintLocation == null) c.hintLocation = HintLocation.CHAT;
                    if (c.drawButton == null) c.drawButton = DrawButton.RIGHT;
                    c.tipButtonMask = Math.max(0, c.tipButtonMask);
                    c.sideButton1Mask = Math.max(0, c.sideButton1Mask);
                    c.sideButton2Mask = Math.max(0, c.sideButton2Mask);
                    if (c.sideButton1 == null) c.sideButton1 = SideAction.NONE;
                    if (c.sideButton2 == null) c.sideButton2 = SideAction.NONE;
                    c.pressureThreshold = Math.max(1, c.pressureThreshold);
                    if (!Double.isFinite(c.maxEyeMovementBlocks)
                            || c.maxEyeMovementBlocks < 0.001 || c.maxEyeMovementBlocks > 0.35)
                        c.maxEyeMovementBlocks = 0.05;
                    return c;
                }
            }
        } catch (Exception e) {
            ArtMapPenClient.LOGGER.warn("Could not read artmap-pen.json", e);
        }
        PenConfig c = new PenConfig();
        c.save();
        return c;
    }

    public boolean save() {
        Path file = configFile();
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), "artmap-pen-", ".tmp");
            try {
                Files.writeString(temp, GSON.toJson(this), StandardCharsets.UTF_8);
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
            return true;
        } catch (Exception e) {
            ArtMapPenClient.LOGGER.warn("Could not save artmap-pen.json", e);
            return false;
        }
    }

    private static Path configFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("artmap-pen.json");
    }
}

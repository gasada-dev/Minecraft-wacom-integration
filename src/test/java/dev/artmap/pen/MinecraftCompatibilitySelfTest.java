package dev.artmap.pen;

import com.google.gson.Gson;
import com.mojang.blaze3d.platform.InputConstants;
import com.terraformersmc.modmenu.api.UpdateChannel;
import dev.artmap.pen.math.CanvasAim;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.api.LabelOption;
import dev.isxander.yacl3.api.YetAnotherConfigLib;
import net.fabricmc.loader.api.SemanticVersion;
import net.fabricmc.loader.api.VersionParsingException;
import net.minecraft.client.KeyMapping;
import net.minecraft.network.chat.Component;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.lwjgl.system.Platform;

import java.awt.Color;
import java.io.IOException;
import java.util.List;

/** Checks exact mixin descriptors without initializing Minecraft or requiring a GPU. */
public final class MinecraftCompatibilitySelfTest {
    private static void method(String owner, String name, String descriptor) throws IOException {
        boolean[] found = {false};
        try (var stream = MinecraftCompatibilitySelfTest.class.getResourceAsStream("/" + owner + ".class")) {
            if (stream == null) throw new AssertionError("Missing Minecraft class: " + owner);
            new ClassReader(stream).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override public MethodVisitor visitMethod(int access, String methodName,
                        String desc, String signature, String[] exceptions) {
                    if (name.equals(methodName) && descriptor.equals(desc)) found[0] = true;
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        if (!found[0]) throw new AssertionError("Missing mixin target: " + owner + "." + name + descriptor);
    }

    public static void main(String[] args) throws IOException, VersionParsingException {
        method("net/minecraft/client/MouseHandler", "onMove", "(JDDDD)V");
        method("net/minecraft/client/MouseHandler", "onButton",
                "(JLnet/minecraft/client/input/MouseButtonInfo;I)V");
        testSettings();
        testKeyBinding();
        testReleaseUpdates();
        System.out.println("MinecraftCompatibilitySelfTest: OK (mixin targets and display settings)");
    }

    private static void testSettings() {
        var corners = new CanvasAim.Angle[] {
                new CanvasAim.Angle(-5, -5), new CanvasAim.Angle(5, -5),
                new CanvasAim.Angle(5, 5), new CanvasAim.Angle(-5, 5)
        };
        var config = new PenConfig();
        var calibration = new PenConfig.SavedCalibration("local/example/minecraft:overworld", 1, 64, 2, corners);
        config.calibration = calibration;
        var screen = PenConfigScreen.build(config, Platform.WINDOWS);
        var canvas = MinecraftCompatibilitySelfTest.<Boolean>option(screen, "display_canvas");
        var fullArea = option(screen, "full_tablet_area");
        var source = MinecraftCompatibilitySelfTest.<PenConfig.InputMode>option(screen, "input_mode");
        var pressure = option(screen, "pressure_threshold");
        var capture = MinecraftCompatibilitySelfTest.<Boolean>option(screen, "capture_mouse");
        var leftClick = option(screen, "allow_left_click");
        var hints = MinecraftCompatibilitySelfTest.<PenConfig.HintLocation>option(screen, "hint_location");
        var showTrail = MinecraftCompatibilitySelfTest.<Boolean>option(screen, "show_trail");
        var trailColor = MinecraftCompatibilitySelfTest.<Color>option(screen, "trail_color");
        var showOutline = MinecraftCompatibilitySelfTest.<Boolean>option(screen, "show_trail_outline");
        var outlineColor = MinecraftCompatibilitySelfTest.<Color>option(screen, "trail_outline_color");
        var trailSeconds = MinecraftCompatibilitySelfTest.<Double>option(screen, "trail_seconds");

        if (fullArea.available() || !pressure.available() || hints.pendingValue() != PenConfig.HintLocation.CHAT)
            throw new AssertionError("WinTab, canvas and legacy hint defaults");
        canvas.requestSet(true);
        if (config.displayCanvas || !fullArea.available())
            throw new AssertionError("Dependent controls must follow the pending canvas option");
        source.requestSet(PenConfig.InputMode.WINDOWS_INK);
        if (fullArea.available() || pressure.available() || config.inputMode != PenConfig.InputMode.AUTO)
            throw new AssertionError("Only applicable WinTab options should be editable");
        source.forgetPendingValue();
        if (!fullArea.available() || !pressure.available())
            throw new AssertionError("Discarding the source selection restores the dependent controls");
        capture.requestSet(false);
        if (leftClick.available()) throw new AssertionError("Left click exception requires mouse capture");
        hints.requestSet(PenConfig.HintLocation.HOTBAR);
        if (config.hintLocation != PenConfig.HintLocation.CHAT)
            throw new AssertionError("Unsaved hint selection must not change delivery");
        hints.applyValue();
        canvas.applyValue();
        trailColor.requestSet(new Color(0xeda94c));
        outlineColor.requestSet(new Color(0x9b54cf));
        trailSeconds.requestSet(1.75);
        showOutline.requestSet(false);
        showTrail.requestSet(false);
        if (!config.showTrail || !config.showTrailOutline || config.trailColor != 0x8de4ea
                || config.trailOutlineColor != 0x144451 || config.trailSeconds != 0.35)
            throw new AssertionError("Trail changes must wait for save");
        showTrail.applyValue();
        trailColor.applyValue();
        showOutline.applyValue();
        outlineColor.applyValue();
        trailSeconds.applyValue();
        if (!config.displayCanvas || config.calibration != calibration)
            throw new AssertionError("The display setting must preserve existing calibration");

        var gson = new Gson();
        for (var mode : List.of(PenConfig.InputMode.WINTAB, PenConfig.InputMode.WINDOWS_INK)) {
            var oldConfig = gson.fromJson("{\"inputMode\":\"" + mode.name() + "\"}", PenConfig.class);
            if (oldConfig.effectiveInputMode() != mode.on(Platform.get()))
                throw new AssertionError("Preserve recorded manual input source " + mode);
        }
        var restored = gson.fromJson(gson.toJson(config), PenConfig.class);
        if (!restored.displayCanvas || restored.hintLocation != PenConfig.HintLocation.HOTBAR
                || restored.showTrail || restored.trailColor != 0xeda94c
                || restored.showTrailOutline || restored.trailOutlineColor != 0x9b54cf
                || restored.trailSeconds != 1.75
                || !restored.calibration.world().equals(calibration.world())
                || !restored.calibration.restoreAim().aim(0.2, 0.7).equals(calibration.restoreAim().aim(0.2, 0.7)))
            throw new AssertionError("The config must preserve the display setting and saved calibration");
        var legacy = gson.fromJson("{\"trailColor\":123}", PenConfig.class);
        if (!legacy.showTrailOutline || legacy.trailSeconds != new PenConfig().trailSeconds)
            throw new AssertionError("Legacy configuration must receive the new trail defaults");

        config.inputMode = PenConfig.InputMode.WINDOWS_INK;
        var macScreen = PenConfigScreen.build(config, Platform.MACOSX);
        Option<PenConfig.InputMode> macSource = option(macScreen, "input_mode");
        if (macSource.pendingValue() != PenConfig.InputMode.MACOS || macSource.available()
                || option(macScreen, "full_tablet_area").available()
                || option(macScreen, "pressure_threshold").available()
                || config.inputMode != PenConfig.InputMode.WINDOWS_INK)
            throw new AssertionError("macOS uses Cocoa automatically and preserves the Windows preference");
    }

    private static void testKeyBinding() {
        var mapping = new KeyMapping("key.artmap_pen.test", InputConstants.Type.KEYBOARD,
                InputConstants.KEY_F6, KeyMapping.Category.MISC);
        var screen = PenConfigScreen.build(new PenConfig(), Platform.WINDOWS, List.of(mapping));
        var general = screen.categories().getFirst();
        var keys = general.groups().stream()
                .filter(group -> group.name().equals(Component.translatable("artmap_pen.config.keys")))
                .findFirst().orElseThrow();
        if (keys.options().size() != 1
                || screen.categories().stream().flatMap(category -> category.groups().stream())
                        .flatMap(group -> group.options().stream()).anyMatch(LabelOption.class::isInstance))
            throw new AssertionError("Key binding controls belong in Input and canvas without label options");
        Option<InputConstants.Key> option = findOption(screen, Component.translatable(mapping.getName()));
        InputConstants.Key next = InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_F7);
        option.requestSet(next);
        if (!mapping.matches(mapping.getDefaultKey()))
            throw new AssertionError("Key capture must be pending until save");
        option.applyValue();
        if (!mapping.matches(next))
            throw new AssertionError("Settings must edit the same mapping used by Minecraft");
    }

    private static void testReleaseUpdates() throws VersionParsingException {
        String releases = """
                [
                  {"tag_name":"v0.3.1","body":"Fabric mod for Minecraft Java 26.3 on Windows.","assets":[{"name":"artmap-pen-absolute-0.3.1.jar"}]},
                  {"tag_name":"v0.3.2","body":"Fabric mod for Minecraft Java 26.3 on macOS.","assets":[{"name":"artmap-pen-absolute-0.3.2.jar"}]},
                  {"tag_name":"v0.4.0-beta.1","prerelease":true,"body":"Fabric mod for Minecraft Java 26.3 on Windows.","assets":[{"name":"artmap-pen-absolute-0.4.0-beta.1.jar"}]},
                  {"tag_name":"v0.5.0","body":"Fabric mod for Minecraft Java 26.3.1 on Windows.","assets":[{"name":"artmap-pen-absolute-0.5.0.jar"}]},
                  {"tag_name":"v0.6.0","draft":true,"body":"Fabric mod for Minecraft Java 26.3 on Windows.","assets":[{"name":"artmap-pen-absolute-0.6.0.jar"}]},
                  {"tag_name":"v0.7.0","body":"Fabric mod for Minecraft Java 26.3 on Windows.","assets":[{"name":"artmap-pen-absolute-0.7.0-sources.jar"}]}
                ]
                """;
        var installed = SemanticVersion.parse("0.3.1");
        var stable = PenReleaseChecker.findUpdate(releases, installed, "26.3", UpdateChannel.RELEASE);
        var beta = PenReleaseChecker.findUpdate(releases, installed, "26.3", UpdateChannel.BETA);
        if (stable == null || !stable.getDownloadLink().endsWith("/tag/v0.3.2") || stable.getUpdateChannel() != UpdateChannel.RELEASE
                || beta == null || !beta.getDownloadLink().endsWith("/tag/v0.4.0-beta.1")
                || PenReleaseChecker.findUpdate(releases, installed, "26.4", UpdateChannel.ALPHA) != null) {
            throw new AssertionError("Mod Menu must only offer eligible GitHub Releases for the current Minecraft version");
        }
    }

    private static <T> Option<T> option(YetAnotherConfigLib screen, String name) {
        return findOption(screen, Component.translatable("artmap_pen.config." + name));
    }

    @SuppressWarnings("unchecked")
    private static <T> Option<T> findOption(YetAnotherConfigLib screen, Component label) {
        return (Option<T>) screen.categories().stream()
                .flatMap(category -> category.groups().stream())
                .flatMap(group -> group.options().stream())
                .filter(setting -> setting.name().equals(label))
                .findFirst().orElseThrow();
    }
}

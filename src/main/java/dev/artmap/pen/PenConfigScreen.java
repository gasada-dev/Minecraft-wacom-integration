package dev.artmap.pen;

import com.mojang.blaze3d.platform.InputConstants;
import dev.isxander.yacl3.api.ConfigCategory;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.api.OptionDescription;
import dev.isxander.yacl3.api.OptionGroup;
import dev.isxander.yacl3.api.YetAnotherConfigLib;
import dev.isxander.yacl3.api.controller.BooleanControllerBuilder;
import dev.isxander.yacl3.api.controller.ColorControllerBuilder;
import dev.isxander.yacl3.api.controller.ControllerBuilder;
import dev.isxander.yacl3.api.controller.CyclingListControllerBuilder;
import dev.isxander.yacl3.api.controller.DoubleFieldControllerBuilder;
import dev.isxander.yacl3.api.controller.DoubleSliderControllerBuilder;
import dev.isxander.yacl3.api.controller.EnumControllerBuilder;
import dev.isxander.yacl3.api.controller.IntegerFieldControllerBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import org.lwjgl.system.Platform;

import java.awt.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

final class PenConfigScreen {
    private static final PenConfig DEFAULTS = new PenConfig();
    private static final String PREFIX = "artmap_pen.config.";
    private static final SystemToast.SystemToastId SAVE_ERROR = new SystemToast.SystemToastId();

    private PenConfigScreen() {}

    static YetAnotherConfigLib build(PenConfig config) {
        return build(config, Platform.get(), ArtMapPenClient.keyMappings());
    }

    static YetAnotherConfigLib build(PenConfig config, Platform platform) {
        return build(config, platform, List.of());
    }

    static YetAnotherConfigLib build(PenConfig config, Platform platform, List<KeyMapping> keyMappings) {
        boolean mac = platform == Platform.MACOSX;
        List<PenConfig.InputMode> modes = mac ? List.of(PenConfig.InputMode.MACOS)
                : List.of(PenConfig.InputMode.AUTO, PenConfig.InputMode.WINTAB, PenConfig.InputMode.WINDOWS_INK);
        var input = Option.<PenConfig.InputMode>createBuilder()
                .name(text("input_mode"))
                .description(mode -> OptionDescription.of(text("input_mode." + enumKey(mode))))
                .binding(DEFAULTS.inputMode.on(platform), () -> config.inputMode.on(platform),
                        value -> config.inputMode = value)
                .controller(option -> CyclingListControllerBuilder.create(option)
                        .values(modes).formatValue(mode -> text("action." + enumKey(mode))))
                .available(!mac)
                .build();
        List<KeyMapping> changedMappings = new ArrayList<>();
        return YetAnotherConfigLib.createBuilder()
                .title(Component.translatable("modmenu.nameTranslation.artmap_pen"))
                .category(general(config, input, keyMappings, changedMappings))
                .category(buttons(config))
                .category(advanced(config, input))
                .save(() -> {
                    if (!changedMappings.isEmpty()) {
                        KeyMapping.resetMapping();
                        Minecraft.getInstance().options.save();
                        changedMappings.clear();
                    }
                    if (!config.save()) {
                        SystemToast.addOrUpdate(Minecraft.getInstance().gui.toastManager(), SAVE_ERROR,
                                text("save_error"), text("save_error.desc"));
                    }
                })
                .build();
    }

    private static ConfigCategory general(PenConfig config, Option<PenConfig.InputMode> input,
                                          List<KeyMapping> keyMappings, List<KeyMapping> changedMappings) {
        var canvas = toggle("display_canvas", DEFAULTS.displayCanvas,
                () -> config.displayCanvas, value -> config.displayCanvas = value);
        var fullArea = toggle("full_tablet_area", DEFAULTS.fullTabletArea,
                () -> config.fullTabletArea, value -> config.fullTabletArea = value);
        Runnable updateFullArea = () -> fullArea.setAvailable(
                input.pendingValue().usesWinTabSettings() && canvas.pendingValue());
        input.addEventListener((option, event) -> updateFullArea.run());
        canvas.addEventListener((option, event) -> updateFullArea.run());
        updateFullArea.run();

        var showTrail = toggle("show_trail", DEFAULTS.showTrail,
                () -> config.showTrail, value -> config.showTrail = value);
        var trailColor = option("trail_color", new Color(DEFAULTS.trailColor),
                () -> new Color(config.trailColor), value -> config.trailColor = value.getRGB() & 0xffffff,
                opt -> ColorControllerBuilder.create(opt).allowAlpha(false));
        var showOutline = toggle("show_trail_outline", DEFAULTS.showTrailOutline,
                () -> config.showTrailOutline, value -> config.showTrailOutline = value);
        var outlineColor = option("trail_outline_color", new Color(DEFAULTS.trailOutlineColor),
                () -> new Color(config.trailOutlineColor), value -> config.trailOutlineColor = value.getRGB() & 0xffffff,
                opt -> ColorControllerBuilder.create(opt).allowAlpha(false));
        var trailSeconds = option("trail_seconds", DEFAULTS.trailSeconds,
                () -> config.trailSeconds, value -> config.trailSeconds = value,
                opt -> DoubleSliderControllerBuilder.create(opt)
                        .range(PenConfig.MIN_TRAIL_SECONDS, PenConfig.MAX_TRAIL_SECONDS).step(0.05)
                        .formatValue(value -> Component.translatable(PREFIX + "trail_seconds.value",
                                String.format(Locale.ROOT, "%.2f", value))));
        return ConfigCategory.createBuilder()
                .name(text("general"))
                .option(input)
                .group(OptionGroup.createBuilder().name(text("canvas"))
                        .option(canvas)
                        .option(fullArea)
                        .build())
                .group(OptionGroup.createBuilder().name(text("trail"))
                        .option(showTrail)
                        .option(trailColor)
                        .option(showOutline)
                        .option(outlineColor)
                        .option(trailSeconds)
                        .build())
                .group(OptionGroup.createBuilder().name(text("hints"))
                        .option(choice("hint_location", DEFAULTS.hintLocation, PenConfig.HintLocation.class,
                                () -> config.hintLocation, value -> config.hintLocation = value))
                        .build())
                .groupIf(!keyMappings.isEmpty(), () -> keys(keyMappings, changedMappings))
                .build();
    }

    private static OptionGroup keys(List<KeyMapping> mappings, List<KeyMapping> changedMappings) {
        Map<KeyMapping, Option<InputConstants.Key>> options = new LinkedHashMap<>();
        for (KeyMapping mapping : mappings) {
            options.put(mapping, Option.<InputConstants.Key>createBuilder()
                    .name(Component.translatable(mapping.getName()))
                    .description(key -> hasKeyConflict(mapping, key, options)
                            ? OptionDescription.of(text("key_edit.desc"), text("key_conflict"))
                            : OptionDescription.of(text("key_edit.desc")))
                    .binding(mapping.getDefaultKey(), () -> InputConstants.getKey(mapping.saveString()), key -> {
                        mapping.setDown(false);
                        while (mapping.consumeClick()) { }
                        mapping.setKey(key);
                        changedMappings.add(mapping);
                    })
                    .customController(option -> new PenKeyController(option,
                            () -> hasKeyConflict(mapping, option.pendingValue(), options)))
                    .build());
        }
        return OptionGroup.createBuilder()
                .name(text("keys"))
                .description(OptionDescription.of(text("keys.desc")))
                .options(options.values())
                .build();
    }

    private static boolean hasKeyConflict(KeyMapping mapping, InputConstants.Key key,
                                          Map<KeyMapping, Option<InputConstants.Key>> options) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || key.equals(InputConstants.UNKNOWN)) return false;
        for (KeyMapping other : mc.options.keyMappings) {
            if (other == mapping) continue;
            Option<InputConstants.Key> editable = options.get(other);
            if (editable == null ? other.matches(key) : editable.pendingValue().equals(key)) return true;
        }
        return false;
    }

    private static ConfigCategory buttons(PenConfig config) {
        var capture = toggle("capture_mouse", DEFAULTS.cancelPhysicalMouseInput,
                () -> config.cancelPhysicalMouseInput, value -> config.cancelPhysicalMouseInput = value);
        var leftClick = toggle("allow_left_click", DEFAULTS.allowMouseLeftClick,
                () -> config.allowMouseLeftClick, value -> config.allowMouseLeftClick = value);
        leftClick.setAvailable(capture.pendingValue());
        capture.addEventListener((option, event) -> leftClick.setAvailable(option.pendingValue()));

        return ConfigCategory.createBuilder()
                .name(text("buttons"))
                .option(choice("draw_button", DEFAULTS.drawButton, PenConfig.DrawButton.class,
                        () -> config.drawButton, value -> config.drawButton = value))
                .option(choice("side_1", DEFAULTS.sideButton1, PenConfig.SideAction.class,
                        () -> config.sideButton1, value -> config.sideButton1 = value))
                .option(choice("side_2", DEFAULTS.sideButton2, PenConfig.SideAction.class,
                        () -> config.sideButton2, value -> config.sideButton2 = value))
                .group(OptionGroup.createBuilder().name(text("mouse"))
                        .option(capture)
                        .option(leftClick)
                        .build())
                .build();
    }

    private static ConfigCategory advanced(PenConfig config, Option<PenConfig.InputMode> input) {
        List<Option<?>> wintabOptions = List.of(
                toggle("flip_x", DEFAULTS.flipX, () -> config.flipX, value -> config.flipX = value),
                toggle("flip_y", DEFAULTS.flipY, () -> config.flipY, value -> config.flipY = value),
                integer("pressure_threshold", DEFAULTS.pressureThreshold, 1,
                        () -> config.pressureThreshold, value -> config.pressureThreshold = value),
                integer("tip_mask", DEFAULTS.tipButtonMask, 0,
                        () -> config.tipButtonMask, value -> config.tipButtonMask = value));
        Runnable updateWinTab = () -> {
            boolean enabled = input.pendingValue().usesWinTabSettings();
            wintabOptions.forEach(option -> option.setAvailable(enabled));
        };
        input.addEventListener((option, event) -> updateWinTab.run());
        updateWinTab.run();

        return ConfigCategory.createBuilder()
                .name(text("advanced"))
                .group(OptionGroup.createBuilder().name(text("calibration"))
                        .option(option("eye_movement", DEFAULTS.maxEyeMovementBlocks,
                                () -> config.maxEyeMovementBlocks, value -> config.maxEyeMovementBlocks = value,
                                opt -> DoubleFieldControllerBuilder.create(opt).range(0.001, 0.35)))
                        .build())
                .group(OptionGroup.createBuilder().name(text("side_button_masks"))
                        .option(integer("side_1_mask", DEFAULTS.sideButton1Mask, 0,
                                () -> config.sideButton1Mask, value -> config.sideButton1Mask = value))
                        .option(integer("side_2_mask", DEFAULTS.sideButton2Mask, 0,
                                () -> config.sideButton2Mask, value -> config.sideButton2Mask = value))
                        .build())
                .group(OptionGroup.createBuilder().name(text("action.wintab"))
                        .options(wintabOptions)
                        .build())
                .build();
    }

    private static Option<Boolean> toggle(String name, boolean defaultValue,
                                          Supplier<Boolean> read, Consumer<Boolean> write) {
        return option(name, defaultValue, read, write, opt -> BooleanControllerBuilder.create(opt).onOffFormatter());
    }

    private static Option<Integer> integer(String name, int defaultValue, int minimum,
                                           Supplier<Integer> read, Consumer<Integer> write) {
        return option(name, defaultValue, read, write,
                opt -> IntegerFieldControllerBuilder.create(opt).range(minimum, Integer.MAX_VALUE));
    }

    private static <T extends Enum<T>> Option<T> choice(String name, T defaultValue, Class<T> type,
                                                        Supplier<T> read, Consumer<T> write) {
        return option(name, defaultValue, read, write, opt -> enumController(opt, type));
    }

    private static <T extends Enum<T>> EnumControllerBuilder<T> enumController(Option<T> option, Class<T> type) {
        return EnumControllerBuilder.create(option)
                .enumClass(type).formatValue(value -> text("action." + enumKey(value)));
    }

    private static String enumKey(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static <T> Option<T> option(String name, T defaultValue, Supplier<T> read, Consumer<T> write,
                                        Function<Option<T>, ControllerBuilder<T>> controller) {
        return Option.<T>createBuilder().name(text(name))
                .description(OptionDescription.of(text(name + ".desc")))
                .binding(defaultValue, read, write).controller(controller).build();
    }

    private static Component text(String key) {
        return Component.translatable(PREFIX + key);
    }
}

Client-only Fabric mod for Minecraft Java 26.3 on Windows x64 and macOS.

- Designed for Wacom and XP-Pen pen tablets and displays. Tested on XP-Pen Artist 12 Pro, One by Wacom CTL-472 and CTL-472-S, and Wacom CTL-671.
- Windows supports WinTab and Windows Ink. macOS selects Cocoa pen input automatically.
- Four-corner projective calibration: F6 records top left, top right, bottom right, bottom left.
- F8 toggles drawing, F9 shows diagnostics, F10 flips Y. Lift the tip before drawing.
- Uses ordinary Minecraft look and use/attack actions with an existing ArtMap server.
- Input releases on focus loss, menus, invalid/proximity packets and a 500 ms packet timeout.
- The latest calibration persists between sessions.
- Optional display canvas shows the streamed map and an immediate local pen trace.
- F7 toggles the display canvas. The canvas can request the full tablet area in its private WinTab context.
- The Windows Ink input source uses window-relative pen events and follows the driver-selected monitor.
- Configure the display canvas, pen buttons and axes in Mod Menu. YACL is bundled with the mod.
- Settings group pen input, canvas, and buttons. WinTab-only settings follow the selected input source.
- Calibration, mode messages, and diagnostics can appear in chat or above the hotbar.
- Change ArtMap hotkeys in the mod settings. They share the standard Minecraft key mappings.
- Set the temporary trail and outline colors, toggle either layer, and choose a fade time between 0.1 and 5 seconds.
- Hotkeys now appear in Input and canvas, with conflict details in each binding's description.
- Mod Menu includes Russian and English details, a tablet icon, credits to gasada and Nodelll, and GitHub release checks.

The release workflow requires a complete Gradle build, geometry/input tests, Minecraft
26.3 mixin target checks and JAR metadata/nested dependency verification on Windows
and Ubuntu before attaching the JAR. SHA256SUMS accompanies the artifact.

This client-only draft prerelease is for manual testing. See TESTING.md for the
acceptance procedure with your driver and ArtMap server version.

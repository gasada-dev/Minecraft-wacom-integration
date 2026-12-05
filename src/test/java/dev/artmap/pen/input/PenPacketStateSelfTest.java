package dev.artmap.pen.input;

import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;

import java.util.ArrayList;

public final class PenPacketStateSelfTest {
    private static final long NOW = 1_000_000_000L;

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void packet(PenPacketState state, int status, int buttons, int x, int y, int pressure) {
        state.accept(status, buttons, x / 10000.0, y / 10000.0, pressure, 1, 1, NOW);
    }

    public static void main(String[] args) {
        var state = new PenPacketState();
        require(state.finishPoll(NOW) == null, "No synthetic input on startup");
        state.beginPoll();
        packet(state, 0, 1, 1000, 2000, 100);
        require(!state.finishPoll(NOW).touching(), "Tip held on enable must not draw");
        packet(state, 0, 0, 1000, 2000, 0);
        packet(state, 0, 1, 2500, 7500, 100);
        packet(state, 0, 0, 9000, 9000, 0);
        var tap = state.finishPoll(NOW);
        require(tap.tappedDuringPoll() && !tap.touching(), "Short tap survives polling");
        require(tap.tapX() == 0.25 && tap.tapY() == 0.75, "Tap retains contact coordinates");
        state.beginPoll();
        require(!state.finishPoll(NOW).tappedDuringPoll(), "Tap must not repeat");
        packet(state, 0, 0, 5000, 5000, 50);
        require(state.finishPoll(NOW).touching(), "Pressure fallback detects contact");
        state.beginPoll();
        require(state.finishPoll(NOW).touching(), "No-change poll keeps a recent held stroke");
        require(state.finishPoll(NOW + PenPacketState.STALE_NANOS) == null, "Stale input releases stroke");
        packet(state, 0, 1, 5000, 5000, 100);
        require(!state.finishPoll(NOW).touching(), "Stale recovery requires lift");
        for (int invalid : new int[] {1, 2, 4, 8}) {
            packet(state, 0, 0, 0, 0, 0);
            packet(state, 0, 1, 0, 0, 100);
            packet(state, invalid, 1, 0, 0, 100);
            require(state.finishPoll(NOW) == null, "Invalid status must release: " + invalid);
        }
        state.reset();
        packet(state, 0, 0, -100, 20000, 0);
        var clamped = state.finishPoll(NOW);
        require(clamped.x() == 0 && clamped.y() == 1, "Clamp native coordinates");
        require(new WintabPen.LogContext().size() == 172, "LOGCONTEXTA must match WinTab ABI");
        testRenderDrain();
        testTabletArea();
        testWindowInput();
        testAutoSelection();
        System.out.println("PenPacketStateSelfTest: OK");
    }

    private static void testRenderDrain() {
        var driver = new DisplayDriver();
        try (var pen = penFor(driver)) {
            require(pen.open(false), "Open the fallback digitizer context: " + pen.error());
            var trace = new ArrayList<PenInput.Sample>();
            var hover = pen.preview(1, 1, trace::add);
            require(trace.size() == 4 && trace.get(1).touching() && trace.get(2).touching(),
                    "The renderer receives all contact points before a tick");
            require(trace.get(1).x() == 0.25 && trace.get(1).y() == 0.75,
                    "Normalize coordinates and preserve orientation with a negative extent");
            require(hover != null && hover.x() == 0.75 && hover.y() == 0.25 && !hover.touching(),
                    "Latest hover is available to the cursor");
            pen.preview(1, 1, trace::add);
            require(trace.size() == 4, "Previously read packets must not redraw the trace");
            var tap = pen.poll(1, 1, trace::add);
            require(tap.tappedDuringPoll() && tap.tapX() == 0.25 && tap.tapY() == 0.75,
                    "A completed tap fetched by the renderer reaches the next game tick");
            require(!pen.poll(1, 1, trace::add).tappedDuringPoll(), "The next game tick consumes the tap only once");
        }
        require(driver.closed == 1, "Close the opened context");
    }

    private static void testAutoSelection() {
        var tabDriver = new DisplayDriver();
        var inkDriver = new DisplayDriver();
        for (var winner : AutoPen.Source.values()) {
            try (var auto = new AutoPen(() -> penFor(tabDriver), () -> penFor(inkDriver))) {
                tabDriver.sent = inkDriver.sent = true;
                require(auto.open(true) && auto.isOpenFor(true) && auto.selected() == null,
                        "A new session waits for either source, including after switching tablets");
                require(auto.poll(1, 1, null) == null && auto.selected() == null,
                        "Two silent open sources do not select a tablet");
                inkDriver.sent = false;
                tabDriver.sent = winner != AutoPen.Source.WINTAB;
                var trace = new ArrayList<PenInput.Sample>();
                auto.preview(1, 1, packet -> {
                    require(auto.selected() == winner, "Select coordinate rules before rendering");
                    trace.add(packet);
                });
                require(trace.size() == 4 && auto.totalPackets() == 4, "Forward only the winning stream");
                require(auto.poll(1, 1, null).tappedDuringPoll()
                        && !auto.poll(1, 1, null).tappedDuringPoll(), "Deliver the initial short tap once");
                require(auto.fullAreaAccepted() == (winner == AutoPen.Source.WINTAB),
                        "Use full area only with WinTab");
            }
        }
        require(tabDriver.closed == 2 && inkDriver.closed == 2, "Close both candidates each session");
        java.util.function.Supplier<PenInput> missing = () -> { throw new UnsatisfiedLinkError("missing"); };
        for (var winner : AutoPen.Source.values()) {
            java.util.function.Supplier<PenInput> available = () -> penFor(new DisplayDriver());
            try (var auto = new AutoPen(winner == AutoPen.Source.WINTAB ? available : missing,
                    winner == AutoPen.Source.WINDOWS_INK ? available : missing)) {
                require(auto.open(false) && auto.poll(1, 1, null).tappedDuringPoll()
                        && auto.selected() == winner, "Use a single available source");
            }
        }
        try (var auto = new AutoPen(missing, missing)) {
            require(!auto.open(false) && auto.error().contains("WinTab:") && auto.error().contains("Windows Ink:"),
                    "Report both open errors");
        }
    }

    private static void testTabletArea() {
        var driver = new DisplayDriver();
        try (var pen = penFor(driver)) {
            require(pen.open(true) && pen.isOpenFor(true) && pen.fullAreaAccepted(),
                    "Open a private context covering both native axis ranges");
            require(driver.fullContexts == 1 && driver.defaultContexts == 0, "Open the requested area directly");
            require(pen.open(false) && pen.isOpenFor(false) && !pen.fullAreaAccepted(),
                    "Return to the configured driver area when hiding the canvas");
            require(driver.closed == 1 && driver.defaultContexts == 1, "Close the full-area context on transition");
            driver.clampFullArea = true;
            require(pen.open(true) && pen.isOpenFor(true) && !pen.fullAreaAccepted(),
                    "Keep a usable context when the driver clamps the request");
            require(driver.closed == 3 && driver.defaultContexts == 2 && driver.fullContexts == 2,
                    "Close the clamped context before reopening with the driver's defaults");
            driver.reportAxes = false;
            require(pen.open(true) && pen.isOpenFor(true) && !pen.fullAreaAccepted(),
                    "Keep the default area when the driver cannot report both native axes");
            require(driver.defaultContexts == 3 && driver.fullContexts == 2, "Skip the request without axis data");
        }
    }

    private static WintabPen penFor(DisplayDriver driver) {
        var window = new Pointer(1);
        WintabPen.User32 user32 = new WintabPen.User32() {
            @Override public Pointer GetForegroundWindow() { return window; }

            @Override public int GetWindowThreadProcessId(Pointer hwnd, IntByReference processId) {
                processId.setValue(42);
                return 1;
            }
        };
        return new WintabPen(driver, user32, () -> 42);
    }

    private static void testWindowInput() {
        var state = new PenPacketState();
        var hover = SdlPen.acceptWindowPosition(state, 960, 270, 1920, 1080, 0, 0, NOW);
        require(hover.x() == 0.5 && hover.y() == 0.25 && !hover.touching(),
                "Ink positions use the window size and a top-left origin");
        int buttons = SdlPen.buttons(org.lwjgl.sdl.SDLPen.SDL_PEN_INPUT_DOWN
                | org.lwjgl.sdl.SDLPen.SDL_PEN_INPUT_BUTTON_1);
        var contact = SdlPen.acceptWindowPosition(state, 480, 135, 960, 540, buttons, 0, NOW);
        require(contact.x() == hover.x() && contact.y() == hover.y() && contact.touching() && contact.buttons() == 3,
                "Logical size scaling preserves pen position, tip state and barrel button");
        SdlPen.acceptWindowPosition(state, 480, 135, 960, 540, 0, 0, NOW);
        require(state.finishPoll(NOW).tappedDuringPoll() && !state.finishPoll(NOW).touching(),
                "Ink tap survives a down and up in one tick");
        require(SdlPen.acceptWindowPosition(state, -1, 135, 960, 540, buttons, 0, NOW) == null
                        && state.finishPoll(NOW) == null,
                "Ink must release outside the game window rather than draw at the edge");
    }

    private static final class DisplayDriver implements WintabPen.Wintab {
        private final Pointer handle = new Pointer(2);
        private int queueSize = 32;
        private boolean sent;
        private int closed;
        private int defaultContexts;
        private int fullContexts;
        private boolean clampFullArea;
        private boolean reportAxes = true;

        @Override public int WTInfoA(int category, int index, Pointer data) {
            if (category == 100 && reportAxes && (index == 12 || index == 13)) {
                data.write(0, index == 12 ? new int[] {100, 64100, 0, 0}
                        : new int[] {-6000, 30000, 0, 0}, 0, 4);
                return 16;
            }
            if (category != 4 || index != 0) return 0;
            var lc = new WintabPen.LogContext();
            lc.lcInOrgX = 5000;
            lc.lcInOrgY = -3000;
            lc.lcInExtX = 48000;
            lc.lcInExtY = 27000;
            write(lc, data);
            return lc.size();
        }

        @Override public Pointer WTOpenA(Pointer window, Pointer data, int enable) {
            var lc = new WintabPen.LogContext();
            byte[] bytes = data.getByteArray(0, lc.size());
            lc.getPointer().write(0, bytes, 0, bytes.length);
            lc.read();
            require(lc.lcPktData == 0x5c2 && lc.lcPktMode == 0, "WinTab packet layout");
            if (lc.lcInOrgX == 100) {
                fullContexts++;
                require(lc.lcInOrgY == -6000 && lc.lcInExtX == 64000 && lc.lcInExtY == 36000,
                        "Use minimum and maximum for both tablet axes");
                require(lc.lcOutOrgX == lc.lcInOrgX && lc.lcOutOrgY == lc.lcInOrgY
                        && lc.lcOutExtX == lc.lcInExtX && lc.lcOutExtY == lc.lcInExtY,
                        "Keep the full mapping in native units");
                if (clampFullArea) {
                    lc.lcInOrgX = 5000;
                    write(lc, data);
                }
                return handle;
            }
            defaultContexts++;
            require(lc.lcOutOrgX == 5000 && lc.lcOutOrgY == -3000
                    && lc.lcOutExtX == 48000 && lc.lcOutExtY == 27000, "Request native coordinates");
            lc.lcOutOrgX = 6000;
            lc.lcOutOrgY = -4000;
            lc.lcOutExtX = 36000;
            lc.lcOutExtY = -18000;
            write(lc, data);
            return handle;
        }

        @Override public int WTClose(Pointer context) {
            require(handle.equals(context), "Close the correct context");
            closed++;
            return 1;
        }

        @Override public int WTOverlap(Pointer context, int top) { return 1; }
        @Override public int WTQueueSizeGet(Pointer context) { return queueSize; }

        @Override public int WTQueueSizeSet(Pointer context, int packets) {
            queueSize = packets <= 32 ? packets : 0;
            return queueSize == 0 ? 0 : 1;
        }

        @Override public int WTPacketsGet(Pointer context, int maxPackets, Pointer buffer) {
            require(handle.equals(context) && queueSize == 32, "Restore the default queue after resize failure");
            if (sent) return 0;
            int[] packets = {
                    0, 0, 6000, -4000, 0,
                    0, 1, 15000, 500, 2048,
                    0, 1, 24000, 5000, 2048,
                    0, 2, 33000, 9500, 0
            };
            buffer.write(0, packets, 0, packets.length);
            sent = true;
            return 4;
        }

        private static void write(WintabPen.LogContext context, Pointer destination) {
            context.write();
            byte[] bytes = context.getPointer().getByteArray(0, context.size());
            destination.write(0, bytes, 0, bytes.length);
        }
    }
}

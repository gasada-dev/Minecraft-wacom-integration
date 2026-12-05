package dev.artmap.pen.input;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * A polling Wintab32.dll input source for Windows tablet drivers.
 * All methods must be invoked on the Minecraft client thread.
 */
public final class WintabPen implements PenInput {
    private static final int WTI_INTERFACE = 1, WTI_DEFCONTEXT = 3, WTI_DEFSYSCTX = 4;
    private static final int WTI_DEVICES = 100, WTI_CURSORS = 200;
    private static final int IFC_NDEVICES = 4, DVC_X = 12, DVC_Y = 13;
    private static final int AXIS_SIZE = 4 * Integer.BYTES;
    private static final int CXO_SYSTEM = 1, CXO_PEN = 2, CXO_MESSAGES = 4;
    private static final int PK_STATUS = 0x2, PK_BUTTONS = 0x40, PK_X = 0x80, PK_Y = 0x100, PK_PRESSURE = 0x400;
    private static final int PACKET_FIELDS = PK_STATUS | PK_BUTTONS | PK_X | PK_Y | PK_PRESSURE;
    private static final int PACKET_SIZE = 5 * 4;
    private static final int BUFFER_PACKETS = 128;

    private final Wintab wintab;
    private final User32 user32;
    private final Kernel32 kernel32;
    private final Memory packetBuffer = new Memory(PACKET_SIZE * BUFFER_PACKETS);
    private Pointer context;
    private Pointer hwnd;
    private LogContext activeSettings;
    private boolean fullAreaRequested;
    private boolean fullAreaAccepted;
    private final PenPacketState state = new PenPacketState();
    private int totalPackets;
    private String error = "Not initialized";

    public WintabPen() {
        this(loadWintab(), Native.load("user32", User32.class), Native.load("kernel32", Kernel32.class));
    }

    WintabPen(Wintab wintab, User32 user32, Kernel32 kernel32) {
        this.wintab = wintab;
        this.user32 = user32;
        this.kernel32 = kernel32;
    }

    private static Wintab loadWintab() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows"))
            throw new IllegalStateException("WinTab needs Windows with a WinTab-compatible tablet driver");
        return Native.load("Wintab32", Wintab.class);
    }

    public boolean open(boolean requestFullArea) {
        close();
        Pointer window = user32.GetForegroundWindow();
        if (window == null) { error = "Minecraft window not focused"; return false; }
        IntByReference process = new IntByReference();
        user32.GetWindowThreadProcessId(window, process);
        if (process.getValue() != kernel32.GetCurrentProcessId()) {
            error = "Active window does not belong to Minecraft";
            return false;
        }
        LogContext lc = defaultContext();
        if (lc == null) {
            error = "WinTab reported no usable tablet area; check the tablet connection and driver";
            return false;
        }
        if (requestFullArea) {
            TabletArea area = readTabletArea(lc.lcDevice);
            if (area != null) {
                // Only the new digitizer context is changed. Closing it ends the mapping.
                area.applyTo(lc);
                if (openContext(window, lc, area)) {
                    fullAreaRequested = true;
                    fullAreaAccepted = true;
                    return true;
                }
                lc = defaultContext();
                if (lc == null) return false;
            }
        }
        if (!openContext(window, lc, null)) return false;
        fullAreaRequested = requestFullArea;
        return true;
    }

    private boolean openContext(Pointer window, LogContext lc, TabletArea requestedArea) {
        lc.lcOptions &= ~(CXO_SYSTEM | CXO_PEN | CXO_MESSAGES);
        lc.lcPktData = PACKET_FIELDS;
        lc.lcPktMode = 0;                // absolute coordinates
        lc.lcMoveMask = lc.lcPktData;
        lc.lcBtnDnMask = -1;
        lc.lcBtnUpMask = -1;
        // XP-Pen and other drivers can mishandle rescaling. Request native units.
        lc.lcOutOrgX = lc.lcInOrgX;
        lc.lcOutOrgY = lc.lcInOrgY;
        lc.lcOutExtX = lc.lcInExtX;
        lc.lcOutExtY = lc.lcInExtY;
        lc.write();
        context = wintab.WTOpenA(window, lc.getPointer(), 1);
        if (context == null) {
            error = "WinTab WTOpenA failed; check the tablet driver and Windows Ink settings";
            return false;
        }
        try {
            lc.read();
            if (lc.lcPktData != PACKET_FIELDS || lc.lcPktMode != 0 || lc.lcOutExtX == 0 || lc.lcOutExtY == 0) {
                error = "WinTab returned an incompatible absolute packet format or tablet area";
                return false;
            }
            if (requestedArea != null && !requestedArea.matches(lc)) {
                error = "WinTab did not accept the requested tablet area";
                return false;
            }
            wintab.WTOverlap(context, 1);
            int defaultSize = wintab.WTQueueSizeGet(context);
            // A failed resize can discard the original queue.
            if (defaultSize < BUFFER_PACKETS && wintab.WTQueueSizeSet(context, BUFFER_PACKETS) == 0
                    && (defaultSize <= 0 || wintab.WTQueueSizeSet(context, defaultSize) == 0)) {
                error = "WinTab could not allocate a packet queue";
                return false;
            }
            activeSettings = lc;
            hwnd = window;
            error = "OK";
            totalPackets = 0;
            return true;
        } finally {
            if (activeSettings == null) close();
        }
    }

    private LogContext defaultContext() {
        LogContext context = defaultContext(WTI_DEFCONTEXT);
        return context != null ? context : defaultContext(WTI_DEFSYSCTX);
    }

    private LogContext defaultContext(int category) {
        LogContext lc = new LogContext();
        if (wintab.WTInfoA(category, 0, lc.getPointer()) != lc.size()) return null;
        lc.read();
        return lc.lcInExtX != 0 && lc.lcInExtY != 0 ? lc : null;
    }

    private TabletArea readTabletArea(int device) {
        try (Memory data = new Memory(AXIS_SIZE)) {
            if (device == -1) {
                // A virtual context may represent several tablets with different ranges.
                if (wintab.WTInfoA(WTI_INTERFACE, IFC_NDEVICES, data) != Integer.BYTES || data.getInt(0) != 1) {
                    return null;
                }
                device = 0;
            }
            if (device < 0 || device >= WTI_CURSORS - WTI_DEVICES) return null;
            int category = WTI_DEVICES + device;
            Axis x = readAxis(category, DVC_X, data);
            Axis y = readAxis(category, DVC_Y, data);
            return x == null || y == null ? null : new TabletArea(x, y);
        }
    }

    private Axis readAxis(int category, int index, Memory data) {
        if (wintab.WTInfoA(category, index, data) != AXIS_SIZE) return null;
        int minimum = data.getInt(0);
        long extent = (long) data.getInt(Integer.BYTES) - minimum;
        return extent > 0 && extent <= Integer.MAX_VALUE ? new Axis(minimum, (int) extent) : null;
    }

    public boolean isOpen() { return context != null; }
    public boolean isOpenFor(boolean requestFullArea) { return isOpen() && fullAreaRequested == requestFullArea; }
    public boolean fullAreaAccepted() { return fullAreaAccepted; }
    public String error() { return error; }
    public int totalPackets() { return totalPackets; }

    public boolean isMinecraftFocused() {
        return hwnd != null && hwnd.equals(user32.GetForegroundWindow());
    }

    /** Returns recent coordinates/state, or null after proximity loss or a 500 ms input timeout. */
    public Sample poll(int tipButtonMask, int pressureThreshold, Consumer<Sample> observer) {
        Sample sample = preview(tipButtonMask, pressureThreshold, observer);
        state.beginPoll();
        return sample;
    }

    /** Read fresh packets for rendering, leaving the accumulated contact for the next game tick. */
    public Sample preview(int tipButtonMask, int pressureThreshold, Consumer<Sample> observer) {
        if (context == null) return null;
        int iterations = 0;
        while (++iterations <= 4) {
            int count = wintab.WTPacketsGet(context, BUFFER_PACKETS, packetBuffer);
            if (count < 0 || count > BUFFER_PACKETS) {
                state.reset();
                throw new IllegalStateException("Invalid WTPacketsGet count: " + count);
            }
            for (int i = 0; i < count; i++) {
                long offset = (long)i * PACKET_SIZE;
                int status = packetBuffer.getInt(offset);
                int buttons = packetBuffer.getInt(offset + 4);
                double x = normalizeAxis(packetBuffer.getInt(offset + 8), activeSettings.lcOutOrgX, activeSettings.lcOutExtX);
                double y = normalizeAxis(packetBuffer.getInt(offset + 12), activeSettings.lcOutOrgY, activeSettings.lcOutExtY);
                int pressure = packetBuffer.getInt(offset + 16);
                Sample packet = state.accept(status, buttons, x, y, pressure, tipButtonMask,
                        pressureThreshold, System.nanoTime());
                if (observer != null) observer.accept(packet);
                totalPackets++;
            }
            if (count < BUFFER_PACKETS) break;
        }
        return state.finishPoll(System.nanoTime());
    }

    private static double normalizeAxis(int value, int origin, int extent) {
        double coordinate = (value - (double) origin) / Math.abs((double) extent);
        return extent < 0 ? 1.0 - coordinate : coordinate;
    }

    @Override public void close() {
        try {
            if (context != null) wintab.WTClose(context);
        } finally {
            context = null;
            hwnd = null;
            activeSettings = null;
            fullAreaRequested = false;
            fullAreaAccepted = false;
            state.reset();
        }
    }

    private record Axis(int minimum, int extent) {}

    private record TabletArea(Axis x, Axis y) {
        void applyTo(LogContext context) {
            context.lcInOrgX = x.minimum();
            context.lcInOrgY = y.minimum();
            context.lcInExtX = context.lcInExtX < 0 ? -x.extent() : x.extent();
            context.lcInExtY = context.lcInExtY < 0 ? -y.extent() : y.extent();
        }

        boolean matches(LogContext context) {
            return context.lcInOrgX == x.minimum() && context.lcInOrgY == y.minimum()
                    && Math.abs((long) context.lcInExtX) == x.extent()
                    && Math.abs((long) context.lcInExtY) == y.extent();
        }
    }

    public interface Wintab extends StdCallLibrary {
        int WTInfoA(int category, int index, Pointer data);
        Pointer WTOpenA(Pointer window, Pointer context, int enable);
        int WTClose(Pointer context);
        int WTOverlap(Pointer context, int top);
        int WTPacketsGet(Pointer context, int maxPackets, Pointer buffer);
        int WTQueueSizeGet(Pointer context);
        int WTQueueSizeSet(Pointer context, int packets);
    }

    public interface User32 extends StdCallLibrary {
        Pointer GetForegroundWindow();
        int GetWindowThreadProcessId(Pointer hwnd, IntByReference processId);
    }

    public interface Kernel32 extends StdCallLibrary {
        int GetCurrentProcessId();
    }

    /** Matches wintab.h LOGCONTEXTA; all UINT/LONG/BOOL fields are 32-bit on Windows x64. */
    public static final class LogContext extends Structure {
        public byte[] lcName = new byte[40];
        public int lcOptions, lcStatus, lcLocks, lcMsgBase, lcDevice, lcPktRate;
        public int lcPktData, lcPktMode, lcMoveMask, lcBtnDnMask, lcBtnUpMask;
        public int lcInOrgX, lcInOrgY, lcInOrgZ;
        public int lcInExtX, lcInExtY, lcInExtZ;
        public int lcOutOrgX, lcOutOrgY, lcOutOrgZ;
        public int lcOutExtX, lcOutExtY, lcOutExtZ;
        public int lcSensX, lcSensY, lcSensZ;
        public int lcSysMode, lcSysOrgX, lcSysOrgY, lcSysExtX, lcSysExtY;
        public int lcSysSensX, lcSysSensY;

        @Override protected List<String> getFieldOrder() {
            return List.of("lcName", "lcOptions", "lcStatus", "lcLocks", "lcMsgBase",
                    "lcDevice", "lcPktRate", "lcPktData", "lcPktMode", "lcMoveMask",
                    "lcBtnDnMask", "lcBtnUpMask", "lcInOrgX", "lcInOrgY", "lcInOrgZ",
                    "lcInExtX", "lcInExtY", "lcInExtZ", "lcOutOrgX", "lcOutOrgY",
                    "lcOutOrgZ", "lcOutExtX", "lcOutExtY", "lcOutExtZ", "lcSensX",
                    "lcSensY", "lcSensZ", "lcSysMode", "lcSysOrgX", "lcSysOrgY",
                    "lcSysExtX", "lcSysExtY", "lcSysSensX", "lcSysSensY");
        }
    }
}

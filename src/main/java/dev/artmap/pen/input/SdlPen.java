package dev.artmap.pen.input;

import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_EventFilter;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;

import java.util.ArrayDeque;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.lwjgl.sdl.SDLError.SDL_GetError;
import static org.lwjgl.sdl.SDLEvents.*;
import static org.lwjgl.sdl.SDLHints.*;
import static org.lwjgl.sdl.SDLKeyboard.SDL_GetKeyboardFocus;
import static org.lwjgl.sdl.SDLMouse.SDL_CursorVisible;
import static org.lwjgl.sdl.SDLMouse.SDL_GetWindowRelativeMouseMode;
import static org.lwjgl.sdl.SDLMouse.SDL_HideCursor;
import static org.lwjgl.sdl.SDLMouse.SDL_SetWindowRelativeMouseMode;
import static org.lwjgl.sdl.SDLMouse.SDL_ShowCursor;
import static org.lwjgl.sdl.SDLPen.*;
import static org.lwjgl.sdl.SDLVideo.SDL_GetWindowID;
import static org.lwjgl.sdl.SDLVideo.SDL_GetWindowSize;

/** SDL reports Windows Ink and Cocoa pen positions in the target window's logical coordinates. */
public final class SdlPen implements PenInput {
    private static final int MAX_EVENTS = 512;
    private static final int TIP = 1;
    private static final int PROXIMITY_LOST = 1;
    private static final int PRESSURE_MAX = 8191;
    private final long window;
    private final BooleanSupplier minecraftHasGrabbedMouse;
    private final ArrayDeque<Event> events = new ArrayDeque<>();
    private final PenPacketState state = new PenPacketState();
    private SDL_EventFilter watch;
    private String previousPenMouseHint;
    private boolean changedPenMouseHint;
    private boolean releasedRelativeMouse;
    private boolean hidCursor;
    private int totalPackets;
    private int pressure;
    private String error = "Not initialized";

    public SdlPen(long window, BooleanSupplier minecraftHasGrabbedMouse) {
        this.window = window;
        this.minecraftHasGrabbedMouse = minecraftHasGrabbedMouse;
    }

    @Override
    public boolean open(boolean requestFullArea) {
        close();
        Platform platform = Platform.get();
        if (platform != Platform.WINDOWS && platform != Platform.MACOSX) {
            error = "SDL pen input requires Windows or macOS";
            return false;
        }
        int windowId = SDL_GetWindowID(window);
        if (windowId == 0) {
            error = SDL_GetError();
            return false;
        }
        if (platform == Platform.MACOSX && !useAbsoluteCursor()) return false;
        watch = SDL_EventFilter.create((unused, pointer) -> {
            receive(windowId, SDL_Event.create(pointer));
            return true;
        });
        if (!SDL_AddEventWatch(watch, 0)) {
            error = SDL_GetError();
            watch.free();
            watch = null;
            close();
            return false;
        }
        // The native pen events already handle tip and barrel buttons during drawing.
        previousPenMouseHint = SDL_GetHint(SDL_HINT_PEN_MOUSE_EVENTS);
        changedPenMouseHint = SDL_SetHint(SDL_HINT_PEN_MOUSE_EVENTS, "0");
        totalPackets = 0;
        error = "OK";
        return true;
    }

    private boolean useAbsoluteCursor() {
        if (SDL_GetWindowRelativeMouseMode(window)) {
            if (!SDL_SetWindowRelativeMouseMode(window, false)) {
                error = SDL_GetError();
                return false;
            }
            releasedRelativeMouse = true;
        }
        // Cocoa gets tablet coordinates from the cursor location in the game window.
        hidCursor = SDL_CursorVisible() && SDL_HideCursor();
        return true;
    }

    private void receive(int windowId, SDL_Event event) {
        switch (event.type()) {
            case SDL_EVENT_PEN_MOTION -> {
                var pen = event.pmotion();
                if (pen.windowID() == windowId) enqueue(Event.position(pen.x(), pen.y(), pen.pen_state()));
            }
            case SDL_EVENT_PEN_DOWN, SDL_EVENT_PEN_UP -> {
                var pen = event.ptouch();
                if (pen.windowID() == windowId) {
                    int flags = pen.down() ? pen.pen_state() | SDL_PEN_INPUT_DOWN : pen.pen_state() & ~SDL_PEN_INPUT_DOWN;
                    enqueue(Event.position(pen.x(), pen.y(), flags));
                }
            }
            case SDL_EVENT_PEN_BUTTON_DOWN, SDL_EVENT_PEN_BUTTON_UP -> {
                var pen = event.pbutton();
                if (pen.windowID() == windowId) enqueue(Event.position(pen.x(), pen.y(), pen.pen_state()));
            }
            case SDL_EVENT_PEN_AXIS -> {
                var pen = event.paxis();
                if (pen.windowID() == windowId && pen.axis() == SDL_PEN_AXIS_PRESSURE) {
                    enqueue(new Event(pen.x(), pen.y(), pen.pen_state(), pen.value(), System.nanoTime()));
                }
            }
            case SDL_EVENT_PEN_PROXIMITY_OUT -> {
                int target = event.pproximity().windowID();
                if (target == windowId || target == 0) enqueue(Event.lost());
            }
            default -> { }
        }
    }

    private void enqueue(Event event) {
        synchronized (events) {
            if (events.size() >= MAX_EVENTS) {
                events.clear();
                events.addLast(Event.lost());
            }
            events.addLast(event);
        }
    }

    @Override
    public Sample poll(int tipButtonMask, int pressureThreshold, Consumer<Sample> observer) {
        Sample sample = preview(tipButtonMask, pressureThreshold, observer);
        state.beginPoll();
        return sample;
    }

    @Override
    public Sample preview(int tipButtonMask, int pressureThreshold, Consumer<Sample> observer) {
        if (!isOpen()) return null;
        Event[] pending;
        synchronized (events) {
            if (events.isEmpty()) return state.finishPoll(System.nanoTime());
            pending = events.toArray(Event[]::new);
            events.clear();
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var width = stack.mallocInt(1);
            var height = stack.mallocInt(1);
            if (!SDL_GetWindowSize(window, width, height)) {
                state.reset();
                if (observer != null) observer.accept(null);
                return null;
            }
            for (Event event : pending) {
                int buttons = buttons(event.flags());
                if ((buttons & TIP) == 0) pressure = 0;
                else if (event.pressure() >= 0) pressure = Math.round(Math.min(1, event.pressure()) * PRESSURE_MAX);
                Sample sample = acceptWindowPosition(state, event.x(), event.y(),
                        width.get(0), height.get(0), buttons, pressure, event.time());
                if (sample != null) totalPackets++;
                if (observer != null) observer.accept(sample);
            }
        }
        return state.finishPoll(System.nanoTime());
    }

    static Sample acceptWindowPosition(PenPacketState state, double x, double y,
                                       int width, int height, int buttons, int pressure, long now) {
        if (!(width > 0 && height > 0 && x >= 0 && x <= width && y >= 0 && y <= height)) {
            return state.accept(PROXIMITY_LOST, 0, 0, 0, 0, TIP, Integer.MAX_VALUE, now);
        }
        return state.accept(0, buttons, x / width, y / height, pressure, TIP, Integer.MAX_VALUE, now);
    }

    static int buttons(int flags) {
        int buttons = (flags & SDL_PEN_INPUT_DOWN) != 0 ? TIP : 0;
        if ((flags & SDL_PEN_INPUT_BUTTON_1) != 0) buttons |= 2;
        if ((flags & SDL_PEN_INPUT_BUTTON_2) != 0) buttons |= 4;
        if ((flags & SDL_PEN_INPUT_BUTTON_3) != 0) buttons |= 8;
        if ((flags & SDL_PEN_INPUT_BUTTON_4) != 0) buttons |= 16;
        if ((flags & SDL_PEN_INPUT_BUTTON_5) != 0) buttons |= 32;
        return buttons;
    }

    @Override public boolean isOpen() { return watch != null; }
    @Override public boolean isOpenFor(boolean requestFullArea) { return isOpen() && !requestFullArea; }
    @Override public boolean isMinecraftFocused() { return isOpen() && SDL_GetKeyboardFocus() == window; }
    @Override public int totalPackets() { return totalPackets; }
    @Override public String error() { return error; }

    @Override
    public void close() {
        if (watch != null) {
            SDL_RemoveEventWatch(watch, 0);
            watch.free();
            watch = null;
        }
        if (changedPenMouseHint) {
            if (previousPenMouseHint == null) SDL_ResetHint(SDL_HINT_PEN_MOUSE_EVENTS);
            else SDL_SetHint(SDL_HINT_PEN_MOUSE_EVENTS, previousPenMouseHint);
            changedPenMouseHint = false;
            previousPenMouseHint = null;
        }
        if (hidCursor) {
            SDL_ShowCursor();
            hidCursor = false;
        }
        if (releasedRelativeMouse) {
            // Minecraft takes care of grabbing the mouse again after closing a screen.
            if (minecraftHasGrabbedMouse.getAsBoolean()) SDL_SetWindowRelativeMouseMode(window, true);
            releasedRelativeMouse = false;
        }
        synchronized (events) {
            events.clear();
        }
        pressure = 0;
        state.reset();
    }

    private record Event(float x, float y, int flags, float pressure, long time) {
        static Event position(float x, float y, int flags) {
            return new Event(x, y, flags, -1, System.nanoTime());
        }

        static Event lost() {
            return position(Float.NaN, Float.NaN, 0);
        }
    }
}

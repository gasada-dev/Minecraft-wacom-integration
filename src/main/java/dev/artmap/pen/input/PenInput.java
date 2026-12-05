package dev.artmap.pen.input;

import java.util.function.Consumer;

/** One active source of absolute pen events, consumed on the client thread. */
public interface PenInput extends AutoCloseable {
    boolean open(boolean requestFullArea);
    boolean isOpen();
    boolean isOpenFor(boolean requestFullArea);
    boolean isMinecraftFocused();
    int totalPackets();
    String error();
    default boolean fullAreaAccepted() { return false; }
    Sample poll(int tipButtonMask, int pressureThreshold, Consumer<Sample> observer);
    Sample preview(int tipButtonMask, int pressureThreshold, Consumer<Sample> observer);
    @Override void close();

    record Sample(double x, double y, int pressure, int buttons, boolean touching,
                  boolean tappedDuringPoll, double tapX, double tapY, boolean armed) {}
}

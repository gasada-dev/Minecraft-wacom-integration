package dev.artmap.pen.input;

import java.util.function.Consumer;
import java.util.function.Supplier;

/** One drawing or calibration session. A valid WinTab packet wins a same-poll tie. */
public final class AutoPen implements PenInput {
    public enum Source { WINTAB, WINDOWS_INK }

    private final Supplier<PenInput> wintabFactory, inkFactory;
    private PenInput wintab, ink;
    private Source selected;
    private String error = "";
    private boolean fullArea;

    public AutoPen(Supplier<PenInput> wintabFactory, Supplier<PenInput> inkFactory) {
        this.wintabFactory = wintabFactory;
        this.inkFactory = inkFactory;
    }

    public Source selected() { return selected; }

    @Override public boolean open(boolean requestFullArea) {
        close();
        error = "";
        fullArea = requestFullArea;
        if (selected != Source.WINDOWS_INK) wintab = openCandidate(wintabFactory, requestFullArea, "WinTab");
        if (selected != Source.WINTAB) ink = openCandidate(inkFactory, false, "Windows Ink");
        if (isOpen()) error = "";
        return isOpen();
    }

    private PenInput openCandidate(Supplier<PenInput> factory, boolean area, String name) {
        PenInput input = null;
        String reason;
        try {
            input = factory.get();
            if (input.open(area)) return input;
            reason = input.error();
        } catch (RuntimeException | LinkageError failure) {
            reason = failure.toString();
        }
        if (input != null) input.close();
        error += (error.isEmpty() ? "" : " / ") + name + ": " + reason;
        return null;
    }

    @Override public Sample poll(int mask, int threshold, Consumer<Sample> observer) {
        return read(mask, threshold, observer, true);
    }

    @Override public Sample preview(int mask, int threshold, Consumer<Sample> observer) {
        return read(mask, threshold, observer, false);
    }

    private Sample read(int mask, int threshold, Consumer<Sample> observer, boolean consume) {
        if (wintab != null) {
            Sample result = read(wintab, Source.WINTAB, mask, threshold, observer, consume);
            if (selected == Source.WINTAB) return result;
        }
        return ink == null ? null : read(ink, Source.WINDOWS_INK, mask, threshold, observer, consume);
    }

    private Sample read(PenInput input, Source source, int mask, int threshold, Consumer<Sample> observer,
                        boolean consume) {
        Consumer<Sample> listener = selected != null ? observer : packet -> {
            if (selected == null) {
                if (packet == null) return;
                selected = source;
                if (source == Source.WINTAB && ink != null) {
                    ink.close();
                    ink = null;
                } else if (source == Source.WINDOWS_INK && wintab != null) {
                    wintab.close();
                    wintab = null;
                }
            }
            if (observer != null) observer.accept(packet);
        };
        return consume ? input.poll(mask, threshold, listener) : input.preview(mask, threshold, listener);
    }

    @Override public boolean isOpen() { return wintab != null || ink != null; }
    @Override public boolean isOpenFor(boolean area) { return isOpen() && fullArea == area; }
    @Override public boolean isMinecraftFocused() {
        return (wintab != null && wintab.isMinecraftFocused()) || (ink != null && ink.isMinecraftFocused());
    }
    @Override public int totalPackets() {
        if (selected == Source.WINTAB && wintab != null) return wintab.totalPackets();
        if (selected == Source.WINDOWS_INK && ink != null) return ink.totalPackets();
        return 0;
    }
    @Override public boolean fullAreaAccepted() {
        return selected == Source.WINTAB && wintab != null && wintab.fullAreaAccepted();
    }
    @Override public String error() { return error; }
    @Override public void close() {
        try {
            if (wintab != null) wintab.close();
        } finally {
            wintab = null;
            if (ink != null) ink.close();
            ink = null;
        }
    }
}

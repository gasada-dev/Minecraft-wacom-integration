package dev.artmap.pen;

import dev.artmap.pen.math.CanvasAim;
import dev.artmap.pen.math.CanvasViewport;
import dev.artmap.pen.math.CanvasViewport.Point;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.Deque;

/** Presents the live map and a short, client-side trace of the pen over it. */
final class DisplayCanvasHud {
    private static final int MAX_SEGMENTS = 8192;
    private static final float QUARTER_TURN = (float) (Math.PI / 2);
    private static final Component PREVIEW_ONLY = Component.translatable("artmap_pen.display.preview_only");
    private static final Component MAP_UNAVAILABLE = Component.translatable("artmap_pen.display.map_unavailable");

    private final Deque<Segment> trace = new ArrayDeque<>();
    private Point previous;
    private ItemFrame frame;

    void findMap(Minecraft mc, Vec3 eye, CanvasAim calibration) {
        CanvasAim.Angle center = calibration.aim(0.5, 0.5);
        Vec3 end = eye.add(Vec3.directionFromRotation(center.pitch(), center.yaw()).scale(5));
        Vec3 visibleEnd = mc.level.clip(new ClipContext(eye, end,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player)).getLocation();
        frame = null;
        double nearest = Double.POSITIVE_INFINITY;
        for (ItemFrame candidate : mc.level.getEntitiesOfClass(ItemFrame.class, new AABB(eye, visibleEnd).inflate(0.1),
                entity -> entity.getDirection().getAxis().isHorizontal() && entity.getItem().has(DataComponents.MAP_ID))) {
            var hit = candidate.getBoundingBox().inflate(0.025).clip(eye, visibleEnd);
            if (hit.isEmpty()) continue;
            double distance = hit.get().distanceToSqr(eye);
            if (distance < nearest) {
                nearest = distance;
                frame = candidate;
            }
        }
    }

    boolean hasMapFrame() {
        return frame != null && !frame.isRemoved() && frame.getItem().has(DataComponents.MAP_ID);
    }

    void record(Point point, boolean touching) {
        if (point == null || !touching) {
            previous = null;
            return;
        }
        if (!point.equals(previous)) {
            if (trace.size() == MAX_SEGMENTS) trace.removeFirst();
            trace.addLast(new Segment(previous == null ? point : previous, point, System.nanoTime()));
        }
        previous = point;
    }

    void resetTrace() {
        trace.clear();
        previous = null;
    }

    void close() {
        frame = null;
        resetTrace();
    }

    void render(Minecraft mc, GuiGraphicsExtractor graphics, CanvasViewport view, Point cursor, boolean touching,
                PenConfig config) {
        if (view.size() <= 0) return;
        int left = view.left(), top = view.top(), size = view.size();
        graphics.fill(0, 0, view.width(), view.height(), 0xb6191b20);
        graphics.fill(left - 1, top - 1, left + size + 1, top + size + 1, 0xff626a72);
        graphics.fill(left, top, left + size, top + size, 0xfff4efe6);

        boolean liveMap = drawMap(mc, graphics, view);
        if (config.showTrail) drawTrace(graphics, view, config);
        else resetTrace();

        Component status = config.showTrail ? PREVIEW_ONLY : MAP_UNAVAILABLE;
        if (!liveMap && mc.font.width(status) <= view.width() - 8 && view.top() >= mc.font.lineHeight + 2) {
            graphics.text(mc.font, status, 4, 2, 0xfff5f1e8, true);
        }
        if (cursor != null) {
            int x = Math.min((int) Math.round(cursor.u() * view.width()), view.width() - 1);
            int y = Math.min((int) Math.round(cursor.v() * view.height()), view.height() - 1);
            graphics.outline(x - 4, y - 4, 9, 9, 0xff1c3038);
            graphics.outline(x - 3, y - 3, 7, 7, 0xfffbf6e9);
            if (touching) graphics.fill(x - 1, y - 1, x + 2, y + 2, 0xff6ce4e6);
        }
    }

    private void drawTrace(GuiGraphicsExtractor graphics, CanvasViewport view, PenConfig config) {
        long now = System.nanoTime();
        long duration = Math.round(config.trailSeconds * 1_000_000_000L);
        while (!trace.isEmpty() && now - trace.getFirst().time() >= duration) trace.removeFirst();
        if (trace.isEmpty()) return;
        graphics.enableScissor(view.left(), view.top(), view.left() + view.size(), view.top() + view.size());
        // Draw the outline underneath the whole trace so it does not cross the center at each join.
        if (config.showTrailOutline) drawTraceLayer(graphics, view, now, duration, config.trailOutlineColor, 2);
        drawTraceLayer(graphics, view, now, duration, config.trailColor, 1);
        graphics.disableScissor();
    }

    private void drawTraceLayer(GuiGraphicsExtractor graphics, CanvasViewport view,
                                long now, long duration, int color, int radius) {
        for (Segment segment : trace) {
            int alpha = (int) (210 * (1.0 - (double) (now - segment.time()) / duration));
            line(graphics, view, segment, (alpha << 24) | (color & 0xffffff), radius);
        }
    }

    private boolean drawMap(Minecraft mc, GuiGraphicsExtractor graphics, CanvasViewport view) {
        if (!hasMapFrame()) return false;
        var id = frame.getItem().get(DataComponents.MAP_ID);
        var data = mc.level.getMapData(id);
        if (data == null) return false;
        var texture = mc.getMapTextureManager().prepareMapTexture(id, data);
        int size = view.size();
        float half = size / 2.0f;
        graphics.pose().pushMatrix().translate(view.left() + half, view.top() + half)
                .rotate((frame.getRotation() % 4) * QUARTER_TURN).translate(-half, -half);
        graphics.blit(texture, 0, 0, size, size, 0, 1, 0, 1);
        graphics.pose().popMatrix();
        return true;
    }

    private static void line(GuiGraphicsExtractor graphics, CanvasViewport view, Segment segment, int color, int radius) {
        float x = view.screenX(segment.start()), y = view.screenY(segment.start());
        float dx = view.screenX(segment.end()) - x, dy = view.screenY(segment.end()) - y;
        int length = Math.max(1, (int) Math.ceil(Math.hypot(dx, dy)));
        graphics.pose().pushMatrix().translate(x, y).rotate((float) Math.atan2(dy, dx));
        graphics.fill(1 - radius, -radius, length + radius - 1, radius, color);
        graphics.pose().popMatrix();
    }

    private record Segment(Point start, Point end, long time) {}
}

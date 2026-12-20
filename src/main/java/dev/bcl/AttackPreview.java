package dev.bcl;

import net.bettercombat.api.WeaponAttributes.HitBoxShape;
import net.bettercombat.client.collision.TargetFinder;
import net.bettercombat.client.collision.WeaponHitBoxes;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** The viewer faces local +Z, so the attack box starts axis-aligned before camera rotation. */
final class AttackPreview {
    enum Mode { Never, Always, Active }

    Mode mode = Mode.Never;
    Box box;
    private Vec3d origin;
    private float reach;
    private double angle;
    private boolean vertical;

    void prepare(Draft draft, MotionPreview view, float range) {
        box = null;
        if (!Float.isFinite(range) || range <= 0) return;
        reach = range;
        var attack = draft.attack();
        var shape = HitBoxShape.valueOf(Draft.value(attack, "hitbox"));
        var value = attack.getAsJsonPrimitive("angle");
        angle = value != null && value.isNumber() ? Math.clamp(value.getAsDouble(), 0, 360) : 0;
        vertical = shape == HitBoxShape.VERTICAL_PLANE;
        origin = TargetFinder.getInitialTracingPoint(view.player).subtract(view.player.getPos());
        var size = WeaponHitBoxes.createHitbox(shape, reach, angle > 180);
        var center = angle > 180 ? origin : origin.add(0, 0, size.z / 2);
        box = Box.of(center, size.x, size.y, size.z);
    }

    boolean visible(int frame) {
        return box != null && (mode == Mode.Always || mode == Mode.Active && frame == 0);
    }

    // Fit the rotated box even during windup so the camera stays still on the hit tick.
    float fit(Quaternionf rotation, float center, int width, int height, float scale) {
        var corner = new Vector3f();
        for (int i = 0; i < 8; i++) {
            corner.set((float) ((i & 1) == 0 ? box.minX : box.maxX),
                    (float) ((i & 2) == 0 ? box.minY : box.maxY),
                    (float) ((i & 4) == 0 ? box.minZ : box.maxZ)).rotate(rotation);
            scale = Math.min(scale, (width / 2f - 3) / Math.abs(corner.x));
            scale = Math.min(scale, (height / 2f - 7) / Math.abs(corner.y + center));
        }
        return scale;
    }

    void draw(DrawContext ctx, float x, float y, float scale, Quaternionf rotation, float center) {
        var matrices = ctx.getMatrices();
        matrices.push();
        matrices.translate(x, y, 300);
        matrices.scale(scale, scale, -scale);
        matrices.translate(0, center, 0);
        matrices.multiply(rotation);
        var buffers = ctx.getVertexConsumers();
        WorldRenderer.drawBox(matrices, buffers.getBuffer(RenderLayer.getLines()), box, 0.24f, 0.91f, 1f, 0.9f);
        // TargetFinder additionally tests distance and half angle. Draw their central cross-section.
        var arc = buffers.getBuffer(RenderLayer.getDebugLineStrip(2));
        var matrix = matrices.peek().getPositionMatrix();
        double half = Math.toRadians(angle == 0 ? 90 : angle / 2);
        double side = (vertical ? box.getLengthY() : box.getLengthX()) / 2;
        if (angle < 360) arc.vertex(matrix, 0, (float) origin.y, 0).color(0xffffbd52);
        for (int i = -36; i <= 36; i++) {
            double radians = half * i / 36;
            double sin = Math.sin(radians), cos = Math.cos(radians);
            double limit = Math.min(reach, side / Math.abs(sin));
            if (cos > 0) limit = Math.min(limit, box.maxZ / cos);
            if (cos < 0) limit = Math.min(limit, box.minZ / cos);
            float offset = (float) (limit * sin);
            arc.vertex(matrix, vertical ? 0 : offset, (float) origin.y + (vertical ? offset : 0),
                    (float) (limit * cos)).color(0xffffbd52);
        }
        if (angle < 360) arc.vertex(matrix, 0, (float) origin.y, 0).color(0xffffbd52);
        ctx.draw();
        matrices.pop();
    }
}

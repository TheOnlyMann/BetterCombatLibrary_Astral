package dev.bcl;

import com.google.gson.Gson;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.bcl.mixin.ParticleFactoryAccess;
import net.bettercombat.BetterCombatMod;
import net.bettercombat.api.fx.ConditionalTrailAppearance;
import net.bettercombat.api.fx.ParticlePlacement;
import net.bettercombat.api.fx.TrailAppearance;
import net.bettercombat.api.fx.TrailAppearanceOverride;
import net.bettercombat.client.particle.TrailParticles;
import net.bettercombat.particle.SlashParticleEffect;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleTextureSheet;
import net.minecraft.client.render.BufferRenderer;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.Tessellator;
import net.minecraft.particle.ParticleType;
import net.minecraft.util.Arm;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.List;

final class TrailPreview {
    private static final Gson GSON = new Gson();
    private final MinecraftClient client = MinecraftClient.getInstance();
    private final List<Particle> particles = new ArrayList<>();
    private int age;
    float radius;
    String hint;

    void prepare(Draft draft, MotionPreview view, boolean offHand, float reach) {
        particles.clear();
        age = 0;
        hint = "No trail";
        var attack = draft.attack();
        var config = BetterCombatMod.trailConfig.value;
        var parts = attack.getAsJsonArray("trail_particles");
        var placements = new ArrayList<ParticlePlacement>();
        if (parts == null || parts.isEmpty()) {
            var defaults = config.animation_based.get(view.animationId);
            if (defaults != null) placements.addAll(defaults);
        } else {
            for (var part : parts) {
                try {
                    Draft.validatePlacement(part.getAsJsonObject());
                } catch (IllegalArgumentException ex) {
                    hint = "Check offsets";
                    return;
                }
                placements.add(GSON.fromJson(part, ParticlePlacement.class));
            }
        }
        if (placements.isEmpty()) return;

        var attributes = draft.attributes;
        var colors = config.trail_appearance;
        if (attributes.has("trail_appearance")) {
            var appearance = attributes.getAsJsonObject("trail_appearance").deepCopy();
            if (!appearance.has("conditional")) appearance.add("conditional", new com.google.gson.JsonObject());
            ConditionalTrailAppearance custom;
            try {
                custom = GSON.fromJson(appearance, ConditionalTrailAppearance.class);
            } catch (com.google.gson.JsonParseException ex) {
                hint = "Check colors";
                return;
            }
            colors = colors.merge(custom);
        }
        var stack = view.stack();
        var style = TrailAppearanceOverride.apply(view.player, stack, colors.resolve(stack));
        if (style == null) return;
        radius = reach + 0.25f;
        if (!Float.isFinite(radius) || radius <= 0) {
            hint = "Check range";
            return;
        }
        boolean mirror = offHand != (view.player.getMainArm() == Arm.LEFT);
        float sign = mirror ? -1 : 1;
        // Match SlashParticleUtil in player-local coordinates. The viewer rotates both layers together.
        for (var part : placements) {
            var entries = TrailParticles.ENTRIES.get(part.particle_type());
            if (entries == null) continue;
            for (var entry : entries) {
                double x = -part.x_addition() * sign;
                double y = view.player.getStandingEyeHeight() - 0.25 + part.y_addition();
                double z = part.z_addition() + (entry.stabPosition() ? radius - 1.5 : 0);
                float roll = (part.roll_set() + entry.rollOffset() + (mirror ? 180 : 0)) * sign;
                for (var pair : entry.particles()) {
                    add(pair.bottom(), style.primary, x, y, z, part.pitch_addition(), part.local_yaw() * sign, roll);
                    add(pair.top(), style.secondary, x, y, z, part.pitch_addition(), part.local_yaw() * sign, roll);
                }
            }
        }
        if (!particles.isEmpty()) hint = null;
    }

    private void add(ParticleType<SlashParticleEffect> type, TrailAppearance.Part color,
                     double x, double y, double z, float pitch, float yaw, float roll) {
        if (color == null) return;
        var effect = new SlashParticleEffect(type, radius, pitch, 0, yaw, roll, color.glows(), color.color_rgba());
        var pos = client.gameRenderer.getCamera().getPos();
        var particle = ((ParticleFactoryAccess) client.particleManager).bcl$create(effect,
                pos.x + x, pos.y + y, pos.z + z, 0, 0, 0);
        if (particle != null) particles.add(particle);
    }

    boolean visible(int frame) {
        return frame >= 0 && !particles.isEmpty() && frame < particles.getFirst().getMaxAge();
    }

    void draw(DrawContext ctx, int frame, float x, float y, float scale, Quaternionf rotation, float center) {
        if (!visible(frame)) return;
        while (age < frame) {
            particles.forEach(Particle::tick);
            age++;
        }
        var matrices = RenderSystem.getModelViewStack();
        matrices.pushMatrix().mul(ctx.getMatrices().peek().getPositionMatrix())
                .translate(x, y, 50).scale(scale, scale, -scale).translate(0, center, 0).rotate(rotation);
        RenderSystem.applyModelViewMatrix();
        var light = client.gameRenderer.getLightmapTextureManager();
        light.enable();
        try {
            RenderSystem.enableDepthTest();
            RenderSystem.enableCull();
            RenderSystem.setShader(GameRenderer::getParticleProgram);
            var buffer = ParticleTextureSheet.PARTICLE_SHEET_TRANSLUCENT.begin(Tessellator.getInstance(), client.getTextureManager());
            for (var particle : particles) particle.buildGeometry(buffer, client.gameRenderer.getCamera(), 0);
            BufferRenderer.drawWithGlobalProgram(buffer.end());
        } finally {
            light.disable();
            RenderSystem.depthMask(true);
            RenderSystem.disableBlend();
            matrices.popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }
}

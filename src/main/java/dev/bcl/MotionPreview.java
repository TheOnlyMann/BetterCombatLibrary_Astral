package dev.bcl;

import com.google.gson.JsonPrimitive;
import dev.kosmx.playerAnim.core.data.KeyframeAnimation;
import dev.kosmx.playerAnim.minecraftApi.PlayerAnimationAccess;
import dev.kosmx.playerAnim.minecraftApi.PlayerAnimationRegistry;
import net.bettercombat.BetterCombatMod;
import net.bettercombat.client.animation.PlayerAttackAnimatable;
import net.bettercombat.logic.AnimatedHand;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.network.OtherClientPlayerEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.scoreboard.AbstractTeam;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.Team;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Set;

/** The preview player is never added to the world or sent to the server. */
final class MotionPreview {
    private final MinecraftClient client = MinecraftClient.getInstance();
    private Draft draft;
    private String weapon;
    OtherClientPlayerEntity player;
    float yaw = 145;
    private float tilt = -0.55f;
    private boolean dragging;
    private boolean available;
    final TrailPreview trail = new TrailPreview();
    final AttackPreview hitbox = new AttackPreview();
    String animationId;
    private int elapsed;
    private float duration;
    private boolean hold;
    int frame;
    int x, y, width, height;

    void layout(int left, int top, int w, int h, Draft current, Set<String> linked, boolean hold) {
        this.hold = hold;
        x = left;
        y = top;
        width = w;
        height = h;
        dragging = false;
        if (draft != current) {
            draft = current;
            weapon = null;
        }
        if (player == null || player.getWorld() != client.world) {
            var team = new Team(new Scoreboard(), "bcl_preview");
            team.setNameTagVisibilityRule(AbstractTeam.VisibilityRule.NEVER);
            player = new OtherClientPlayerEntity(client.world, client.player.getGameProfile()) {
                @Override public Team getScoreboardTeam() { return team; }
            };
        }
        replay(linked);
    }

    void select(String id) {
        weapon = id;
    }

    ItemStack stack() {
        return player.getMainHandStack().isEmpty() ? player.getOffHandStack() : player.getMainHandStack();
    }

    void replay(Set<String> linked) {
        preview(linked, Draft.value(draft.attack(), "animation"));
    }

    void preview(Set<String> linked, String idToPlay) {
        animationId = idToPlay;
        elapsed = 0;
        var held = client.player.getMainHandStack();
        var heldId = Registries.ITEM.getId(held.getItem()).toString();
        String id = weapon;
        if (id == null) id = linked.isEmpty() || linked.contains(heldId) ? heldId : linked.iterator().next();
        var item = id.equals(heldId) ? held.copy() : Registries.ITEM.get(Identifier.of(id)).getDefaultStack();
        var attack = draft.attack();
        boolean off = attack.has("conditions") && attack.getAsJsonArray("conditions").contains(new JsonPrimitive("OFF_HAND_ONLY"));
        boolean two = draft.attributes.has("two_handed") && draft.attributes.get("two_handed").getAsBoolean();
        player.setMainArm(client.player.getMainArm());
        player.setStackInHand(Hand.MAIN_HAND, off ? ItemStack.EMPTY : item);
        player.setStackInHand(Hand.OFF_HAND, off ? item : ItemStack.EMPTY);
        var animation = Identifier.tryParse(animationId);
        available = animation != null && PlayerAnimationRegistry.getAnimation(animation) instanceof KeyframeAnimation;
        var value = attack.getAsJsonPrimitive("upswing");
        float upswing = value != null && value.isNumber() ? value.getAsFloat() : 0f;
        upswing = Math.clamp(upswing, 0f, 1f) * BetterCombatMod.config.getUpswingMultiplier();
        var speed = Bcl.EXTENSION ? attack.getAsJsonPrimitive("attack_speed_multiplier") : null;
        float multiplier = speed != null && speed.isNumber() ? speed.getAsFloat() : 1f;
        // Bound the synchronous seek to impact in the trail editor.
        duration = multiplier > 0 ? Math.clamp(20f / multiplier, 1f, 200f) : 0f;
        frame = -Math.max(1, Math.round(duration * upswing));
        var attributes = draft.attributes;
        double base = client.player.getAttributeBaseValue(EntityAttributes.PLAYER_ENTITY_INTERACTION_RANGE);
        var range = attributes.getAsJsonPrimitive("attack_range");
        var bonus = attributes.getAsJsonPrimitive("range_bonus");
        double reach = range != null && range.isNumber() && range.getAsDouble() != 0
                ? range.getAsDouble() : base + (bonus != null && bonus.isNumber() ? bonus.getAsDouble() : 0);
        hitbox.prepare(draft, this, (float) reach);
        trail.prepare(draft, this, off, (float) reach);
        var animator = (PlayerAttackAnimatable) player;
        if (!available || duration == 0) {
            animator.stopAttackAnimation(0);
            if (hold) frame = 2;
            return;
        }
        animator.playAttackAnimation(animation.toString(), AnimatedHand.from(off, two), duration,
                Math.clamp(upswing, 0.01f, 0.99f));
        if (hold) while (frame < 2) tick();
    }

    void tick() {
        if (duration == 0 || hold && frame >= 2) return;
        frame++;
        elapsed++;
        // Singleplayer pauses while the editor is open. Advance only the animation layer.
        PlayerAnimationAccess.getPlayerAnimLayer(player).tick();
    }

    boolean finished() {
        return elapsed >= duration + 6;
    }

    boolean contains(double mx, double my) {
        return mx >= x && mx < x + width && my >= y && my < y + height;
    }

    boolean startDrag(double mx, double my) {
        dragging = contains(mx, my);
        return dragging;
    }

    boolean drag(double dx, double dy) {
        if (!dragging) return false;
        yaw = MathHelper.wrapDegrees(yaw + (float) (360 * dx / width));
        tilt = Math.clamp(tilt + (float) (Math.PI * dy / height), -1.5f, 1.5f);
        return true;
    }

    void release() {
        dragging = false;
    }

    void render(DrawContext ctx) {
        ctx.fill(x, y, x + width, y + height, 0xb0121620);
        ctx.drawBorder(x, y, width, height, 0xff596679);
        player.prevBodyYaw = player.bodyYaw = player.prevHeadYaw = player.headYaw = player.prevYaw = 0;
        player.setYaw(0);
        float scale = Math.min(width / 3.5f, (height - 12) / 2.65f);
        var rotation = new Quaternionf().rotateZ((float) Math.PI);
        boolean showRange = !hold && hitbox.mode != AttackPreview.Mode.Never && hitbox.box != null;
        if (trail.hint == null) {
            scale = Math.min(scale, (width - 6) / (trail.radius * 2));
            scale = Math.min(scale, (height - 12) / (2 * trail.radius * Math.abs((float) Math.sin(tilt)) + 0.8f));
        }
        if (trail.hint == null || showRange) rotation.rotateX(tilt);
        rotation.rotateY((float) Math.toRadians(-yaw));
        float cx = x + width / 2f, cy = y + height / 2f - 5;
        float center = player.getHeight() / 2;
        if (showRange) scale = hitbox.fit(rotation, center, width, height, scale);
        ctx.enableScissor(x + 1, y + 1, x + width - 1, y + height - 1);
        try {
            InventoryScreen.drawEntity(ctx, cx, cy, scale, new Vector3f(0, center, 0), rotation, null, player);
            trail.draw(ctx, frame, cx, cy, scale, rotation, center);
            if (!hold && hitbox.visible(frame) && (available || hitbox.mode == AttackPreview.Mode.Always))
                hitbox.draw(ctx, cx, cy, scale, rotation, center);
        } finally {
            ctx.disableScissor();
        }
        String hint = hold ? trail.hint : null;
        if (!available) hint = "Motion unavailable";
        else if (!hold && duration == 0) hint = "Speed is zero";
        if (hint != null) ctx.drawTextWithShadow(client.textRenderer, hint, x + 5, y + height - 12, 0xff978c);
    }
}

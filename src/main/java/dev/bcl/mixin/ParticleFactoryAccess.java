package dev.bcl.mixin;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleManager;
import net.minecraft.particle.ParticleEffect;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ParticleManager.class)
public interface ParticleFactoryAccess {
    // Ask the registered factory for a particle without adding it to the world.
    @Invoker("createParticle")
    Particle bcl$create(ParticleEffect effect, double x, double y, double z, double vx, double vy, double vz);
}

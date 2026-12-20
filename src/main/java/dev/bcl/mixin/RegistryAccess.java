package dev.bcl.mixin;

import net.bettercombat.api.AttributesContainer;
import net.bettercombat.api.WeaponAttributes;
import net.bettercombat.logic.WeaponRegistry;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(value = WeaponRegistry.class, remap = false)
public interface RegistryAccess {
    @Accessor("registrations")
    static Map<Identifier, WeaponAttributes> registrations() { throw new AssertionError(); }

    @Accessor("registrations")
    static void registrations(Map<Identifier, WeaponAttributes> value) { throw new AssertionError(); }

    @Accessor("containers")
    static Map<Identifier, AttributesContainer> containers() { throw new AssertionError(); }

    @Accessor("containers")
    static void containers(Map<Identifier, AttributesContainer> value) { throw new AssertionError(); }
}

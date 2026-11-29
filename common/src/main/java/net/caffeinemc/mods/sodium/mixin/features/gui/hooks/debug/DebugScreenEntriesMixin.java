package net.caffeinemc.mods.sodium.mixin.features.gui.hooks.debug;

import net.caffeinemc.mods.sodium.client.SodiumClientMod;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.core.WritableRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// The debug screen entry registry is filled and frozen during client bootstrap, before mods are initialized, so
// Sodium's entries are registered alongside the vanilla ones.
@Mixin(DebugScreenEntries.class)
public class DebugScreenEntriesMixin {
    @Inject(method = "bootstrap", at = @At("RETURN"))
    private static void sodium$registerEntries(WritableRegistry<DebugScreenEntry> registry, CallbackInfo ci) {
        SodiumClientMod.registerDebugEntries(registry);
    }
}

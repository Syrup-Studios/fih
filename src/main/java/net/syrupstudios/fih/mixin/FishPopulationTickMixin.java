package net.syrupstudios.fih.mixin;

import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ServerLevel;
import net.syrupstudios.fih.FishPopulationSpawner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
public abstract class FishPopulationTickMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void fih$tickFishPopulation(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        FishPopulationSpawner.tick((ServerLevel) (Object) this);
    }
}

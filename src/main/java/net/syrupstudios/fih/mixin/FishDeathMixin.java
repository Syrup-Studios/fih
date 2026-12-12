package net.syrupstudios.fih.mixin;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.AbstractFish;
import net.minecraft.world.entity.player.Player;
import net.syrupstudios.fih.FishPopulation;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
public abstract class FishDeathMixin {
    @Inject(method = "die", at = @At(value = "FIELD", target = "Lnet/minecraft/world/entity/LivingEntity;dead:Z",
            opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER))
    private void fih$countPlayerKill(DamageSource source, CallbackInfo ci) {
        if ((Object) this instanceof AbstractFish fish && source.getEntity() instanceof Player) FishPopulation.take(fish);
    }
}

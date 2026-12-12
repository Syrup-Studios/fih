package net.syrupstudios.fih.mixin;

import net.minecraft.world.entity.animal.AbstractFish;
import net.minecraft.world.entity.animal.Bucketable;
import net.minecraft.world.item.MobBucketItem;
import net.syrupstudios.fih.FishPopulation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(MobBucketItem.class)
public abstract class MobBucketItemMixin {
    @Redirect(method = "spawn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/animal/Bucketable;setFromBucket(Z)V"))
    private void fih$countBucketRelease(Bucketable entity, boolean fromBucket) {
        entity.setFromBucket(fromBucket);
        if (entity instanceof AbstractFish fish) FishPopulation.release(fish);
    }
}

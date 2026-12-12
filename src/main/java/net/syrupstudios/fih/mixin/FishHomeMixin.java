package net.syrupstudios.fih.mixin;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.animal.AbstractFish;
import net.syrupstudios.fih.FishHomeAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractFish.class)
public abstract class FishHomeMixin implements FishHomeAccess {
    @Unique private Home fih$home;

    @Override public Home fih$fishHome() { return fih$home; }
    @Override public void fih$setFishHome(Home home) { fih$home = home; }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void fih$saveFishHome(CompoundTag tag, CallbackInfo ci) {
        if (fih$home == null) return;
        CompoundTag home = new CompoundTag();
        home.putString("dimension", fih$home.dimension().toString());
        home.putLong("region", fih$home.region());
        home.putInt("capacity", fih$home.capacity());
        tag.put("fihFishHome", home);
    }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void fih$loadFishHome(CompoundTag tag, CallbackInfo ci) {
        CompoundTag home = tag.getCompound("fihFishHome");
        ResourceLocation dimension = ResourceLocation.tryParse(home.getString("dimension"));
        int capacity = home.getInt("capacity");
        fih$home = dimension != null && home.contains("region", Tag.TAG_LONG) && capacity > 0
                ? new Home(dimension, home.getLong("region"), capacity) : null;
    }
}

package net.syrupstudios.fih;

import net.minecraft.resources.ResourceLocation;

public interface FishHomeAccess {
    record Home(ResourceLocation dimension, long region, int capacity) {}

    Home fih$fishHome();

    void fih$setFishHome(Home home);
}

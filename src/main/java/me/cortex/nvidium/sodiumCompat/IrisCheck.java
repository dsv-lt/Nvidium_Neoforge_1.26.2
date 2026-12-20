package me.cortex.nvidium.sodiumCompat;

import net.irisshaders.iris.api.v0.IrisApi;
import net.neoforged.fml.loading.FMLLoader;

public class IrisCheck {
    public static final boolean IRIS_LOADED = detectIrisLoaded();

    private static boolean detectIrisLoaded() {
        try {
            var loader = FMLLoader.getCurrent();
            return loader != null
                    && loader.getLoadingModList() != null
                    && loader.getLoadingModList().getModFileById("iris") != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean checkIrisShaders() {
        return IrisApi.getInstance().isShaderPackInUse();
    }

    public static boolean checkIrisShouldDisable() {
        return !(IRIS_LOADED && checkIrisShaders());
    }
}

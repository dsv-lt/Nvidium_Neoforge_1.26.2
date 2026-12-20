package me.cortex.nvidium.mixin.sodium;

import me.cortex.nvidium.sodiumCompat.NvidiumOptionFlags;
import net.caffeinemc.mods.sodium.api.config.option.OptionFlag;
import org.apache.commons.lang3.ArrayUtils;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = OptionFlag.class, remap = false)
public class MixinOptionFlag {
    @Shadow
    @Final
    @Mutable
    private static OptionFlag[] $VALUES;

    @Invoker("<init>")
    public static OptionFlag optionFlagCreator(String internalName, int internalId) {
        throw new AssertionError();
    }

    @Inject(method = "<clinit>", at = @At("TAIL"))
    private static void nvidium$addShaderReloadFlag(CallbackInfo ci) {
        OptionFlag flag = optionFlagCreator("REQUIRES_SHADER_RELOAD", $VALUES.length);
        NvidiumOptionFlags.REQUIRES_SHADER_RELOAD = flag;
        $VALUES = ArrayUtils.add($VALUES, flag);
    }
}

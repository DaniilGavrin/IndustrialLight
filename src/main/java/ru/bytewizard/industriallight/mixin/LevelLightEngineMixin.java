package ru.bytewizard.industriallight.mixin;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.bytewizard.industriallight.light.*;

@Mixin(LevelLightEngine.class)
public abstract class LevelLightEngineMixin implements FieldAccess {
    @Unique private volatile LightField industriallight$field;
    @Override public void industriallight$bind(LightField field){industriallight$field=field;}
    @Inject(method="getRawBrightness",at=@At("RETURN"),cancellable=true)
    private void industriallight$raw(BlockPos pos,int skyDarken,CallbackInfoReturnable<Integer> cir){
        LightField f=industriallight$field;
        if(f!=null){int v=f.level(pos);if(v>cir.getReturnValueI())cir.setReturnValue(v);}
    }
}

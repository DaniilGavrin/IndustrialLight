package ru.bytewizard.industriallight.mixin;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.bytewizard.industriallight.light.*;

@Mixin(LevelLightEngine.class)
public abstract class LevelLightEngineMixin implements FieldAccess {
    @Unique private volatile LightField industriallight$field;
    @Unique private volatile BlockLightOverlay industriallight$overlay;
    @Override public void industriallight$bind(LightField field){
        industriallight$field=field;industriallight$overlay=null;
    }
    @Inject(method="getLayerListener",at=@At("RETURN"),cancellable=true)
    private void industriallight$layer(LightLayer layer,CallbackInfoReturnable<LayerLightEventListener> cir){
        LightField f=industriallight$field;
        if(layer!=LightLayer.BLOCK||f==null)return;
        LayerLightEventListener original=cir.getReturnValue();
        if(original==null)return;
        BlockLightOverlay adapter=industriallight$overlay;
        if(adapter==null||!adapter.matches(original,f)){
            adapter=new BlockLightOverlay(original,f);industriallight$overlay=adapter;
        }
        cir.setReturnValue(adapter);
    }
    @Inject(method="getRawBrightness",at=@At("RETURN"),cancellable=true)
    private void industriallight$raw(BlockPos pos,int skyDarken,CallbackInfoReturnable<Integer> cir){
        LightField f=industriallight$field;
        if(f!=null){int v=f.level(pos);if(v>cir.getReturnValueI())cir.setReturnValue(v);}
    }
}

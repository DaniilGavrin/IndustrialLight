package ru.bytewizard.industriallight.mixin;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.bytewizard.industriallight.client.gpu.SceneChanges;

@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
    @Inject(method="setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",at=@At("RETURN"))
    private void industriallight$changed(BlockPos pos,BlockState state,int flags,int depth,CallbackInfoReturnable<Boolean> ci){
        if(ci.getReturnValueZ())SceneChanges.block(pos);
    }
    @Inject(method="setServerVerifiedBlockState",at=@At("RETURN"))
    private void industriallight$serverChanged(BlockPos pos,BlockState state,int flags,CallbackInfo ci){SceneChanges.block(pos);}
}

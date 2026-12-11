package ru.bytewizard.industriallight.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.bytewizard.industriallight.light.WorldLights;

/** Protect simulation from reading a partially reconstructed startup field.
 * No global tick freeze, no fabricated brightness, no permanent plant immunity. */
@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class BlockStateStartupMixin {
    @Unique private static boolean industriallight$plant(BlockState state){
        return state.getBlock() instanceof BushBlock||state.is(BlockTags.CROPS);
    }
    @Inject(method="randomTick",at=@At("HEAD"),cancellable=true)
    private void industriallight$randomTick(ServerLevel level,BlockPos pos,RandomSource random,CallbackInfo ci){
        // Some modded plants do not extend BushBlock or use the vanilla crops tag.
        // Delay random block ticks inside unresolved light coverage regardless of type.
        if(WorldLights.deferRandomTick(level,pos))ci.cancel();
    }
    @Inject(method="tick",at=@At("HEAD"),cancellable=true)
    private void industriallight$plantTick(ServerLevel level,BlockPos pos,RandomSource random,CallbackInfo ci){
        BlockState state=(BlockState)(Object)this;
        if(industriallight$plant(state)&&WorldLights.deferPlantTick(level,pos)){
            level.scheduleTick(pos,state.getBlock(),1);
            ci.cancel();
        }
    }
    @Inject(method="updateShape",at=@At("HEAD"),cancellable=true)
    private void industriallight$plantShape(Direction direction,BlockState neighbor,LevelAccessor level,BlockPos pos,BlockPos neighborPos,CallbackInfoReturnable<BlockState> cir){
        BlockState state=(BlockState)(Object)this;
        if(level instanceof ServerLevel server&&industriallight$plant(state)&&WorldLights.deferPlantShape(server,pos,state,direction))
            cir.setReturnValue(state);
    }
}

package ru.bytewizard.industriallight.mixin;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.shapes.VoxelShape;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.bytewizard.industriallight.light.WorldLights;

@Mixin(Level.class)
public abstract class LevelMixin {
    @Inject(method="setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",at=@At("HEAD"))
    private void industriallight$before(BlockPos pos,BlockState state,int flags,int depth,CallbackInfoReturnable<Boolean> ci,@Share("oldShape") LocalRef<VoxelShape> oldShape,@Share("oldState") LocalRef<BlockState> oldState){
        if((Object)this instanceof ServerLevel server&&WorldLights.nearby(server,pos)&&server.hasChunkAt(pos)){
            BlockState previous=server.getBlockState(pos);oldState.set(previous);oldShape.set(previous.getCollisionShape(server,pos));
        }
    }
    @Inject(method="setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",at=@At("RETURN"))
    private void industriallight$changed(BlockPos pos,BlockState state,int flags,int depth,CallbackInfoReturnable<Boolean> cir,@Share("oldShape") LocalRef<VoxelShape> oldShape,@Share("oldState") LocalRef<BlockState> oldState){
        if(!cir.getReturnValueZ()||!((Object)this instanceof ServerLevel server)||!WorldLights.nearby(server,pos))return;
        BlockState previous=oldState.get();
        if(previous!=null&&oldShape.get()!=null){
            BlockState current=server.getBlockState(pos);
            VoxelShape shape=current.getCollisionShape(server,pos);
            // Growing crops and other non-colliding state updates do not alter this light model.
            if(oldShape.get().isEmpty()&&shape.isEmpty())return;
            if(previous==current&&oldShape.get()==shape)return;
            // Pure power/state changes are handled by the authoritative source itself.
            if(previous.is(ru.bytewizard.industriallight.IndustrialLight.PROBE.get())&&current.is(previous.getBlock())
                &&previous.getValue(ru.bytewizard.industriallight.ProbeLamp.FACING)==current.getValue(ru.bytewizard.industriallight.ProbeLamp.FACING)
                &&previous.getValue(ru.bytewizard.industriallight.ProbeLamp.LINKED)==current.getValue(ru.bytewizard.industriallight.ProbeLamp.LINKED)
                &&previous.getValue(ru.bytewizard.industriallight.ProbeLamp.TAIL)==current.getValue(ru.bytewizard.industriallight.ProbeLamp.TAIL))return;
            if(previous.is(current.getBlock())&&!net.minecraft.world.phys.shapes.Shapes.joinIsNotEmpty(oldShape.get(),shape,net.minecraft.world.phys.shapes.BooleanOp.NOT_SAME)
                &&ru.bytewizard.industriallight.material.MaterialEncoding.encode(server,pos,previous)==ru.bytewizard.industriallight.material.MaterialEncoding.encode(server,pos,current))return;
            // Fixture addition/removal is an incremental light edit, not a reason to
            // turn off every overlapping source. Their own removal is handled separately.
            boolean wasFixture=previous.is(ru.bytewizard.industriallight.IndustrialLight.PROBE.get());
            boolean isFixture=current.is(ru.bytewizard.industriallight.IndustrialLight.PROBE.get());
            if((isFixture&&oldShape.get().isEmpty())||(wasFixture&&shape.isEmpty())){
                WorldLights.fixtureChanged(server,pos);return;
            }
            // Removing a colliding obstacle cannot introduce a new blocker. Keep the last
            // committed light while rebuilding; old diffuse reflection may briefly persist.
            if(!oldShape.get().isEmpty()&&current.isAir()){
                WorldLights.changed(server,pos,false);return;
            }
        }
        WorldLights.changed(server,pos);
    }
}

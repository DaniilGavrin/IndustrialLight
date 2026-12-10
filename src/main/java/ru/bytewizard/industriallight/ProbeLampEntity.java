package ru.bytewizard.industriallight;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import ru.bytewizard.industriallight.light.WorldLights;

public final class ProbeLampEntity extends BlockEntity {
    public ProbeLampEntity(BlockPos pos,BlockState state){super(IndustrialLight.PROBE_BE.get(),pos,state);}
    @Override public void onLoad(){
        super.onLoad();
        if(getLevel() instanceof ServerLevel server)WorldLights.observe(server,getBlockPos(),getBlockState().getValue(ProbeLamp.POWER));
    }
    public static void tick(Level level,BlockPos pos,BlockState state,ProbeLampEntity entity){
        if(level instanceof ServerLevel server)WorldLights.observe(server,pos,state.getValue(ProbeLamp.POWER));
    }
}

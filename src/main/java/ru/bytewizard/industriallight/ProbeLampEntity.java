package ru.bytewizard.industriallight;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import ru.bytewizard.industriallight.light.*;

public final class ProbeLampEntity extends BlockEntity {
    private int color=0xffffff,range=16,beam=168;
    public ProbeLampEntity(BlockPos pos,BlockState state){super(IndustrialLight.PROBE_BE.get(),pos,state);}
    public LampSpec spec(){return new LampSpec(getBlockState().getValue(ProbeLamp.POWER),color,range,beam);}
    public void configure(int color,int range,int beam){
        if(!(getLevel() instanceof ServerLevel server))return;
        LampSpec s=new LampSpec(getBlockState().getValue(ProbeLamp.POWER),color,range,beam);
        this.color=s.color();this.range=s.range();this.beam=s.beam();
        setChanged();WorldLights.observe(server,getBlockPos(),s);
    }
    public void refresh(ServerLevel server,int power){WorldLights.observe(server,getBlockPos(),new LampSpec(power,color,range,beam));}
    @Override public void onLoad(){
        super.onLoad();
        if(getLevel() instanceof ServerLevel server)WorldLights.observe(server,getBlockPos(),spec());
    }
    public static void tick(Level level,BlockPos pos,BlockState state,ProbeLampEntity entity){
        if(level instanceof ServerLevel server)entity.refresh(server,state.getValue(ProbeLamp.POWER));
    }
    @Override protected void loadAdditional(CompoundTag tag,HolderLookup.Provider registries){
        super.loadAdditional(tag,registries);
        var s=new LampSpec(15,tag.contains("Color")?tag.getInt("Color"):0xffffff,
            tag.contains("Range")?tag.getInt("Range"):16,tag.contains("Beam")?tag.getInt("Beam"):168);
        color=s.color();range=s.range();beam=s.beam();
    }
    @Override protected void saveAdditional(CompoundTag tag,HolderLookup.Provider registries){
        super.saveAdditional(tag,registries);
        tag.putInt("Color",color);tag.putInt("Range",range);tag.putInt("Beam",beam);
    }
}

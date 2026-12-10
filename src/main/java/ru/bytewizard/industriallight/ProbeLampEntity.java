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
    private int color=0xffffff,range=16,beam=120;
    private int visualRgb;
    public ProbeLampEntity(BlockPos pos,BlockState state){super(IndustrialLight.PROBE_BE.get(),pos,state);}
    public int visualRgb(){return visualRgb;}
    public void visual(ServerLevel server,LampSpec effective){
        int rgb=LightMath.pack(effective.power()/15.0,effective.linearColor())&0xffffff;
        if(visualRgb==rgb)return;
        visualRgb=rgb;setChanged();server.sendBlockUpdated(worldPosition,getBlockState(),getBlockState(),2);
    }
    @Override public CompoundTag getUpdateTag(HolderLookup.Provider registries){return saveWithoutMetadata(registries);}
    @Override public net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket getUpdatePacket(){return net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket.create(this);}
    public LampSpec spec(){return new LampSpec(getBlockState().getValue(ProbeLamp.POWER),color,range,beam);}
    public void configure(int color,int range,int beam){
        if(!(getLevel() instanceof ServerLevel server))return;
        LampSpec s=new LampSpec(getBlockState().getValue(ProbeLamp.POWER),color,range,beam);
        this.color=s.color();this.range=s.range();this.beam=s.beam();
        setChanged();WorldLights.observe(server,getBlockPos(),s);
    }
    public void refresh(ServerLevel server,int power){if(ProbeLamp.tail(getBlockState()))return;WorldLights.observe(server,getBlockPos(),new LampSpec(power,color,range,beam));}
    @Override public void onLoad(){
        super.onLoad();
        if(getLevel() instanceof ServerLevel server&&!ProbeLamp.tail(getBlockState()))WorldLights.observe(server,getBlockPos(),spec());
    }
    public static void tick(Level level,BlockPos pos,BlockState state,ProbeLampEntity entity){
        if(level instanceof ServerLevel server){
            if(state.getValue(ProbeLamp.LINKED)){
                BlockPos other=ProbeLamp.partner(pos,state);
                if(level.hasChunkAt(other)&&!ProbeLamp.matched(state,level.getBlockState(other))){
                    // Partner might have been broken while this chunk was unloaded. Never
                    // convert that orphan to an extra paid fixture. Placement fallback is explicit.
                    level.removeBlock(pos,false);return;
                }
                if(ProbeLamp.tail(state)&&!level.hasChunkAt(other)){
                    visualUnavailable(server,entity);return;
                }
            }
            entity.refresh(server,state.getValue(ProbeLamp.POWER));
        }
    }
    private static void visualUnavailable(ServerLevel server,ProbeLampEntity entity){
        entity.visual(server,new LampSpec(0,0,16,120));
    }
    @Override protected void loadAdditional(CompoundTag tag,HolderLookup.Provider registries){
        super.loadAdditional(tag,registries);
        var s=new LampSpec(15,tag.contains("Color")?tag.getInt("Color"):0xffffff,
            tag.contains("Range")?tag.getInt("Range"):16,tag.contains("Beam")?tag.getInt("Beam"):120);
        color=s.color();range=s.range();beam=s.beam();
        visualRgb=tag.getInt("VisualRGB")&0xffffff;
        if(getLevel()!=null&&getLevel().isClientSide)FixtureChanges.mark(getBlockPos());
    }
    @Override protected void saveAdditional(CompoundTag tag,HolderLookup.Provider registries){
        super.saveAdditional(tag,registries);
        tag.putInt("Color",color);tag.putInt("Range",range);tag.putInt("Beam",beam);tag.putInt("VisualRGB",visualRgb);
    }
}

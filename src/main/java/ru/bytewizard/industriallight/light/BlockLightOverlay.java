package ru.bytewizard.industriallight.light;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightEventListener;

/** Read-side adapter. The original engine still owns all mutations and propagation.
 * Server save/network DataLayers remain vanilla; only client render snapshots are combined.
 */
public final class BlockLightOverlay implements LayerLightEventListener {
    private final LayerLightEventListener delegate;
    private final LightField field;
    public BlockLightOverlay(LayerLightEventListener delegate,LightField field){
        this.delegate=delegate;this.field=field;
    }
    public boolean matches(LayerLightEventListener listener,LightField current){return delegate==listener&&field==current;}
    @Override public int getLightValue(BlockPos pos){return Math.max(delegate.getLightValue(pos),field.level(pos));}
    @Override public DataLayer getDataLayerData(SectionPos pos){
        DataLayer original=delegate.getDataLayerData(pos);
        if(!field.renderLayers())return original;
        int[] cells=field.snapshot().get(pos.asLong());
        if(cells==null)return original;
        DataLayer result=original==null?new DataLayer():original.copy();
        BlockLightNibbles.overlay(result.getData(),cells);
        return result;
    }
    @Override public void checkBlock(BlockPos pos){delegate.checkBlock(pos);}
    @Override public boolean hasLightWork(){return delegate.hasLightWork();}
    @Override public int runLightUpdates(){return delegate.runLightUpdates();}
    @Override public void updateSectionStatus(SectionPos pos,boolean empty){delegate.updateSectionStatus(pos,empty);}
    @Override public void setLightEnabled(ChunkPos pos,boolean enabled){delegate.setLightEnabled(pos,enabled);}
    @Override public void propagateLightSources(ChunkPos pos){delegate.propagateLightSources(pos);}
}

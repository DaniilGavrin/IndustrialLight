package ru.bytewizard.industriallight.client.gpu;
import net.minecraft.core.BlockPos;
import ru.bytewizard.industriallight.light.LightField;
import java.util.*;

/** Bounded coalescing bridge from client block/chunk mutations to the render-thread cache. */
public final class SceneChanges {
    private static final Set<Long> SECTIONS=new HashSet<>();
    private static final Set<Long> CHUNKS=new HashSet<>();
    private static boolean overflow;
    private SceneChanges(){}
    public static synchronized void block(BlockPos pos){if(SECTIONS.size()<2048)SECTIONS.add(LightField.section(pos));else overflow=true;}
    public static synchronized void chunk(int x,int z){if(CHUNKS.size()<512)CHUNKS.add(((long)x<<32)|(z&0xffffffffL));else overflow=true;}
    static synchronized void apply(VoxelScene scene){
        if(overflow)scene.reset();
        else{
            for(long key:SECTIONS)scene.invalidate(key);
            for(long key:CHUNKS)scene.invalidateChunk((int)(key>>32),(int)key);
        }
        SECTIONS.clear();CHUNKS.clear();overflow=false;
    }
}

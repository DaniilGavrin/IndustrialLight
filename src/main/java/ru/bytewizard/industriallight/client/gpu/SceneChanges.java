package ru.bytewizard.industriallight.client.gpu;
import net.minecraft.core.BlockPos;
import java.util.*;

/** Bounded coalescing bridge from client block/chunk mutations to the render-thread cache. */
public final class SceneChanges {
    private static final Set<BlockPos> BLOCKS=new HashSet<>();
    private static final Set<Long> CHUNKS=new HashSet<>();
    private static boolean overflow;
    private SceneChanges(){}
    public static synchronized void block(BlockPos pos){if(BLOCKS.size()<512)BLOCKS.add(pos.immutable());else overflow=true;}
    public static synchronized void chunk(int x,int z){if(CHUNKS.size()<512)CHUNKS.add(((long)x<<32)|(z&0xffffffffL));else overflow=true;}
    static void apply(VoxelScene scene,net.minecraft.client.multiplayer.ClientLevel level){
        Set<BlockPos> blocks;Set<Long> chunks;boolean reset;
        synchronized(SceneChanges.class){
            blocks=new HashSet<>(BLOCKS);blocks.addAll(ru.bytewizard.industriallight.FixtureChanges.take());chunks=new HashSet<>(CHUNKS);reset=overflow;
            BLOCKS.clear();CHUNKS.clear();overflow=false;
        }
        if(reset){scene.reset();return;}
        for(long key:chunks)scene.invalidateChunk((int)(key>>32),(int)key);
        if(!blocks.isEmpty()){
            Set<BlockPos> affected=new HashSet<>(blocks);
            for(BlockPos pos:blocks)for(net.minecraft.core.Direction dir:net.minecraft.core.Direction.values())affected.add(pos.relative(dir));
            scene.patch(level,affected);
        }
    }
}

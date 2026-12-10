package ru.bytewizard.industriallight.client.gpu;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import ru.bytewizard.industriallight.material.MaterialEncoding;
import java.util.*;

/** Main-thread cache. Unavailable geometry is opaque and nonreflecting.
 * Two sections per client tick; dirty and nearby sections take precedence.
 */
final class VoxelScene {
    private static final int BUDGET=4;
    private final Map<Long,int[]> sections=new HashMap<>(),materials=new HashMap<>();
    final PbrAtlas atlas=new PbrAtlas();
    private final Map<Long,Long> sampled=new HashMap<>();
    private final Set<Long> dirty=new LinkedHashSet<>();
    private ClientLevel world;
    private int x,y,z;
    private boolean positioned;
    private long clock,scans,revision;
    void reset(){revision++;world=null;sections.clear();materials.clear();sampled.clear();dirty.clear();positioned=false;}
    void invalidate(long key){if(positioned&&inside(key)){if(sections.remove(key)!=null)revision++;materials.remove(key);sampled.remove(key);dirty.add(key);}}
    // Coalesce all edits in each section and publish new immutable arrays once.
    // Neighbour-dependent shapes are refreshed by the caller's six adjacent positions.
    void patch(ClientLevel level,Set<BlockPos> positions){
        if(level==null||level!=world||!positioned)return;
        Map<Long,int[]> changed=new HashMap<>(),changedIds=new HashMap<>();
        for(BlockPos pos:positions){
            long key=SectionPos.asLong(pos.getX()>>4,pos.getY()>>4,pos.getZ()>>4);
            if(!inside(key)||!sections.containsKey(key))continue;
            var chunk=level.getChunkSource().getChunk(pos.getX()>>4,pos.getZ()>>4,ChunkStatus.FULL,false);
            if(chunk==null){invalidate(key);continue;}
            if(level.isOutsideBuildHeight(pos))continue;
            var state=chunk.getBlockState(pos);
            int i=((pos.getY()&15)<<8)|((pos.getZ()&15)<<4)|(pos.getX()&15);
            int encoded=MaterialEncoding.encode(level,pos,state);
            int id=((encoded>>>24)&3)==1&&!MaterialEncoding.fixture(encoded)?atlas.id(state):0;
            int[] old=changed.getOrDefault(key,sections.get(key));
            int[] oldIds=changedIds.getOrDefault(key,materials.get(key));
            if(old==null||oldIds==null){invalidate(key);continue;}
            if(old[i]!=encoded)changed.computeIfAbsent(key,k->old.clone())[i]=encoded;
            if(oldIds[i]!=id)changedIds.computeIfAbsent(key,k->oldIds.clone())[i]=id;
        }
        for(var e:changed.entrySet())if(sections.containsKey(e.getKey())){sections.put(e.getKey(),e.getValue());revision++;}
        for(var e:changedIds.entrySet())if(materials.containsKey(e.getKey())){materials.put(e.getKey(),e.getValue());revision++;}
    }
    void invalidateChunk(int cx,int cz){
        if(!positioned||cx<x||cx>=x+FieldVolume.SECTIONS||cz<z||cz>=z+FieldVolume.SECTIONS)return;
        for(int sy=y;sy<y+FieldVolume.SECTIONS;sy++)invalidate(SectionPos.asLong(cx,sy,cz));
    }
    private boolean inside(long k){
        return SectionPos.x(k)>=x&&SectionPos.x(k)<x+FieldVolume.SECTIONS
            &&SectionPos.y(k)>=y&&SectionPos.y(k)<y+FieldVolume.SECTIONS
            &&SectionPos.z(k)>=z&&SectionPos.z(k)<z+FieldVolume.SECTIONS;
    }
    void tick(ClientLevel level,BlockPos camera){
        if(world!=level){reset();world=level;}
        clock++;
        int r=FieldVolume.SECTIONS/2,ox=(camera.getX()>>4)-r,oy=(camera.getY()>>4)-r,oz=(camera.getZ()>>4)-r;
        if(!positioned||x!=ox||y!=oy||z!=oz){
            x=ox;y=oy;z=oz;positioned=true;
            if(sections.keySet().removeIf(k->!inside(k)))revision++;materials.keySet().removeIf(k->!inside(k));sampled.keySet().removeIf(k->!inside(k));dirty.removeIf(k->!inside(k));
        }
        List<Long> pending=new ArrayList<>();
        for(int dy=0;dy<FieldVolume.SECTIONS;dy++)for(int dz=0;dz<FieldVolume.SECTIONS;dz++)for(int dx=0;dx<FieldVolume.SECTIONS;dx++){
            long key=SectionPos.asLong(x+dx,y+dy,z+dz);
            if(!sampled.containsKey(key)||clock-sampled.get(key)>=Math.max(160,(FieldVolume.SLOTS+BUDGET-1)/BUDGET+40)||dirty.contains(key))pending.add(key);
        }
        pending.sort(Comparator.<Long>comparingInt(k->dirty.contains(k)?0:sampled.containsKey(k)?2:1)
            .thenComparingInt(k->{int a=SectionPos.x(k)-x-r,b=SectionPos.y(k)-y-r,c=SectionPos.z(k)-z-r;return a*a+b*b+c*c;}));
        for(int i=0;i<Math.min(BUDGET,pending.size());i++)scan(level,pending.get(i));
    }
    private void scan(ClientLevel level,long key){
        dirty.remove(key);sampled.put(key,clock);
        int sx=SectionPos.x(key),sy=SectionPos.y(key),sz=SectionPos.z(key);
        var chunk=level.getChunkSource().getChunk(sx,sz,ChunkStatus.FULL,false);
        if(chunk==null){if(sections.remove(key)!=null)revision++;materials.remove(key);return;}
        int by=sy*16;
        if(level.isOutsideBuildHeight(by)||level.isOutsideBuildHeight(by+15)){if(sections.remove(key)!=null)revision++;materials.remove(key);return;}
        int[] data=new int[4096],ids=new int[4096];
        var pos=new BlockPos.MutableBlockPos();
        for(int dy=0;dy<16;dy++)for(int dz=0;dz<16;dz++)for(int dx=0;dx<16;dx++){
            pos.set(sx*16+dx,by+dy,sz*16+dz);
            var state=chunk.getBlockState(pos);
            int index=(dy<<8)|(dz<<4)|dx;
            data[index]=MaterialEncoding.encode(level,pos,state);
            if(((data[index]>>>24)&3)==1&&!MaterialEncoding.fixture(data[index]))ids[index]=atlas.id(state);
        }
        int[] previous=sections.get(key);
        if(!Arrays.equals(previous,data)){sections.put(key,data);revision++;}
        if(!Arrays.equals(materials.get(key),ids)){materials.put(key,ids);revision++;}
        scans++;
    }
    Map<Long,int[]> snapshot(){return sections;}
    Map<Long,int[]> materials(){return materials;}
    int size(){return sections.size();}
    long scans(){return scans;}
    long revision(){return revision;}
}

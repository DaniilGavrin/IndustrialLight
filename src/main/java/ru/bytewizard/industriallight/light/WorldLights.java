package ru.bytewizard.industriallight.light;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.*;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.event.level.*;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import ru.bytewizard.industriallight.IndustrialLight;
import ru.bytewizard.industriallight.ProbeLamp;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Stage 1: bounded direct-light solver. All world reads happen on the server thread.
 * Published sections are immutable; invalidated contributions are withdrawn before rebuilding.
 */
public final class WorldLights {
    public static final int RADIUS=16;
    private static final int BUDGET=1024, SIZE=2*RADIUS+1, CELLS=SIZE*SIZE*RADIUS;
    private static final int GI_BOUNCES=Math.max(0,Math.min(2,Integer.getInteger("industriallight.bounces",1)));
    private static final int GI_RANGE=6, GRID_CELLS=SIZE*SIZE*(RADIUS+1);
    private static final int MAX_ACTIVE_GRIDS=4;
    private static final Map<ServerLevel,WorldLights> WORLDS=Collections.synchronizedMap(new IdentityHashMap<>());
    private final LightField field=new LightField();
    private final Map<BlockPos,Source> sources=new LinkedHashMap<>();
    private final Map<Long,int[]> merged=new HashMap<>();
    private final Set<Long> dirtySections=new HashSet<>();
    private final ArrayDeque<Source> queue=new ArrayDeque<>();
    private final ConcurrentLinkedQueue<BlockPos> changes=new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<ChunkPos> chunks=new ConcurrentLinkedQueue<>();
    private boolean bound;
    private int activeGrids;
    private long solvedCells;
    private final ru.bytewizard.industriallight.network.SectionSync sync=new ru.bytewizard.industriallight.network.SectionSync();
    private static final class Source {
        final BlockPos pos;
        int power,cursor,phase,bounce;
        BounceGrid grid;
        int[] incoming,next;
        boolean queued,invalid=true;
        Map<Long,int[]> complete=Map.of(),building=new HashMap<>();
        Source(BlockPos p,int v){pos=p.immutable();power=v;}
    }
    private WorldLights(){}
    private static WorldLights of(ServerLevel level){synchronized(WORLDS){return WORLDS.computeIfAbsent(level,k->new WorldLights());}}
    private static WorldLights existing(ServerLevel level){return WORLDS.get(level);}
    public static void observe(ServerLevel level,BlockPos pos,int power){
        WorldLights w=of(level);
        Source s=w.sources.get(pos);
        if(s==null){s=new Source(pos,power);w.sources.put(s.pos,s);w.enqueue(s);}
        else if(s.power!=power){s.power=power;s.invalid=true;w.enqueue(s);}
    }
    public static void remove(ServerLevel level,BlockPos pos){
        WorldLights w=existing(level);if(w==null)return;
        Source s=w.sources.remove(pos);if(s!=null){w.withdraw(s);w.queue.remove(s);}
        w.publish();
    }
    public static void changed(ServerLevel level,BlockPos pos){WorldLights w=existing(level);if(w!=null)w.changes.add(pos.immutable());}
    public static void chunkLoad(ChunkEvent.Load event){
        if(event.getLevel() instanceof ServerLevel level){WorldLights w=existing(level);if(w!=null)w.chunks.add(event.getChunk().getPos());}
    }
    public static void chunkUnload(ChunkEvent.Unload event){
        if(event.getLevel() instanceof ServerLevel level){WorldLights w=existing(level);if(w!=null)w.chunks.add(event.getChunk().getPos());}
    }
    public static void levelUnload(LevelEvent.Unload event){
        if(event.getLevel() instanceof ServerLevel level)WORLDS.remove(level);
    }
    public static void tick(LevelTickEvent.Post event){
        if(event.getLevel() instanceof ServerLevel level){WorldLights w=existing(level);if(w!=null)w.update(level);}
    }
    public static int sample(ServerLevel level,BlockPos pos){WorldLights w=existing(level);return w==null?0:w.field.sample(pos);}
    public static String stats(ServerLevel level){
        WorldLights w=existing(level);
        return w==null?"sources=0, pending=0, sections=0":"sources="+w.sources.size()+", pending="+w.queue.size()+", sections="+w.field.sections()+", GI bounces="+GI_BOUNCES+", active grids="+w.activeGrids+", processed cells="+w.solvedCells;
    }
    private void bind(ServerLevel level){
        if(bound)return;
        var engine=level.getLightEngine();
        if((Object)engine instanceof FieldAccess access)access.industriallight$bind(field);
        if(engine.getLayerListener(LightLayer.BLOCK) instanceof FieldAccess access)access.industriallight$bind(field);
        bound=true;
    }
    private void enqueue(Source s){if(!s.queued){s.queued=true;queue.addLast(s);}}
    private void withdraw(Source s){
        dirtySections.addAll(s.complete.keySet());s.complete=Map.of();
        s.building=new HashMap<>();s.cursor=0;s.phase=0;s.bounce=0;releaseGrid(s);
    }
    private void releaseGrid(Source s){
        if(s.grid!=null){activeGrids--;s.grid=null;s.incoming=null;s.next=null;}
    }
    private void update(ServerLevel level){
        bind(level);
        // Coalesce all mutations before any raycasting. No world access from a lighting worker.
        for(BlockPos p;(p=changes.poll())!=null;){
            for(Source s:sources.values())if(Math.abs(p.getX()-s.pos.getX())<=RADIUS
                &&p.getY()<=s.pos.getY()&&p.getY()>=s.pos.getY()-RADIUS
                &&Math.abs(p.getZ()-s.pos.getZ())<=RADIUS){s.invalid=true;enqueue(s);}
        }
        for(ChunkPos c;(c=chunks.poll())!=null;){
            for(Source s:sources.values())if(s.pos.getX()+RADIUS>=c.getMinBlockX()&&s.pos.getX()-RADIUS<=c.getMaxBlockX()
                &&s.pos.getZ()+RADIUS>=c.getMinBlockZ()&&s.pos.getZ()-RADIUS<=c.getMaxBlockZ()){s.invalid=true;enqueue(s);}
        }
        for(var it=sources.values().iterator();it.hasNext();){
            Source s=it.next();
            if(!level.hasChunkAt(s.pos)){withdraw(s);queue.remove(s);it.remove();continue;}
            BlockState state=level.getBlockState(s.pos);
            if(!state.is(IndustrialLight.PROBE.get())){withdraw(s);queue.remove(s);it.remove();continue;}
            int power=state.getValue(ProbeLamp.POWER);
            if(s.power!=power){s.power=power;s.invalid=true;enqueue(s);}
            if(s.invalid){withdraw(s);s.invalid=false;}
        }
        int remaining=BUDGET;
        while(remaining>0&&!queue.isEmpty()){
            Source s=queue.removeFirst();s.queued=false;
            if(s.power==0)continue;
            if(s.phase==1&&s.grid==null){
                if(activeGrids>=MAX_ACTIVE_GRIDS){enqueue(s);remaining--;continue;}
                s.grid=new BounceGrid(SIZE,RADIUS+1,SIZE);activeGrids++;
            }
            int batch=Math.min(128,remaining);
            for(int i=0;i<batch&&s.phase<4;i++,remaining--){step(level,s);solvedCells++;if(s.phase==1&&s.grid==null)break;}
            if(s.phase<4)enqueue(s);
            else {s.complete=Map.copyOf(s.building);s.building=new HashMap<>();releaseGrid(s);dirtySections.addAll(s.complete.keySet());}
        }
        publish();
        sync.tick(level,merged);
    }
    private void step(ServerLevel level,Source s){
        if(s.phase==0){
            solve(level,s,s.cursor++);
            if(s.cursor==CELLS){s.cursor=0;s.phase=GI_BOUNCES==0||s.building.isEmpty()?4:1;}
            return;
        }
        int n=s.cursor++,dx=n%SIZE-RADIUS,dz=n/SIZE%SIZE-RADIUS,dy=n/(SIZE*SIZE);
        BlockPos target=s.pos.offset(dx,-dy,dz);
        if(s.phase==1){
            if(!level.isOutsideBuildHeight(target)&&level.hasChunkAt(target)){
                var state=level.getBlockState(target);
                s.grid.material[n]=ru.bytewizard.industriallight.material.MaterialEncoding.encode(level,target,state);
                int[] section=s.building.get(LightField.section(target));
                if(section!=null)s.grid.direct[n]=section[LightField.index(target)];
            }
            if(s.cursor==GRID_CELLS){s.phase=2;s.cursor=0;s.incoming=s.grid.direct;s.next=new int[GRID_CELLS];}
        }else if(s.phase==2){
            // Same bounded source volume as direct illumination. No lighting through unknown chunks.
            if(dx*dx+dz*dz+dy*dy<=RADIUS*RADIUS)s.next[n]=s.grid.gather(n,s.incoming,GI_RANGE);
            if(s.cursor==GRID_CELLS){s.phase=3;s.cursor=0;}
        }else if(s.phase==3){
            int v=s.next[n];
            if(v!=0){int[] section=s.building.computeIfAbsent(LightField.section(target),k->new int[4096]);int i=LightField.index(target);section[i]=LightMath.add(section[i],v);}
            if(s.cursor==GRID_CELLS){
                s.cursor=0;
                if(++s.bounce>=GI_BOUNCES)s.phase=4;
                else{s.incoming=s.next;s.next=new int[GRID_CELLS];s.phase=2;}
            }
        }
    }
    private void solve(ServerLevel level,Source s,int n){
        int dx=n%SIZE-RADIUS,dz=(n/SIZE)%SIZE-RADIUS,dy=n/(SIZE*SIZE)+1;
        double intensity=LightMath.intensity(dx,dy-.49,dz,s.power,RADIUS);
        int packed=LightMath.pack(intensity,0xffffff);if(packed==0)return;
        BlockPos target=s.pos.offset(dx,-dy,dz);
        if(level.isOutsideBuildHeight(target)||!loaded(level,s.pos,target))return;
        Vec3 start=Vec3.atBottomCenterOf(s.pos).add(0,-.01,0),end=Vec3.atCenterOf(target);
        // Conservative prototype occlusion: collision shapes block the entire direct ray, including glass.
        if(level.clip(new ClipContext(start,end,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,CollisionContext.empty())).getType()!=HitResult.Type.MISS)return;
        s.building.computeIfAbsent(LightField.section(target),k->new int[4096])[LightField.index(target)]=packed;
    }
    private static boolean loaded(ServerLevel level,BlockPos a,BlockPos b){
        int x0=Math.min(a.getX(),b.getX())>>4,x1=Math.max(a.getX(),b.getX())>>4;
        int z0=Math.min(a.getZ(),b.getZ())>>4,z1=Math.max(a.getZ(),b.getZ())>>4;
        for(int x=x0;x<=x1;x++)for(int z=z0;z<=z1;z++)if(!level.hasChunk(x,z))return false;
        return true;
    }
    private void publish(){
        if(dirtySections.isEmpty())return;
        for(long section:dirtySections){
            int[] out=null;
            for(Source s:sources.values()){
                int[] data=s.complete.get(section);if(data==null)continue;
                if(out==null)out=data.clone();
                else for(int i=0;i<4096;i++)out[i]=LightMath.add(out[i],data[i]);
            }
            if(out==null)merged.remove(section);else merged.put(section,out);
        }
        dirtySections.clear();field.publish(merged);
    }
}

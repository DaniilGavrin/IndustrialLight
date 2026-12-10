package ru.bytewizard.industriallight.light;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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

/** Bounded direct and diffuse-light solver. All world reads happen on the server thread.
 * Published sections are immutable. Obstacle removals retain the previous field until replacement; unsafe changes withdraw it.
 */
public final class WorldLights {
    public static final int RADIUS=16;
    private static final int BUDGET=Math.max(128,Math.min(8192,Integer.getInteger("industriallight.cellsPerTick",2048))), GRID_RADIUS=RADIUS+1, SIZE=2*GRID_RADIUS+1, CELLS=SIZE*SIZE*(RADIUS+1);
    private static final long TIME_BUDGET=Math.max(1,Math.min(10,Integer.getInteger("industriallight.solverMillis",3)))*1_000_000L;
    private static final int[] DIRECT_CELLS=java.util.stream.IntStream.range(0,CELLS).filter(n->{
        int dx=n%SIZE-GRID_RADIUS,dz=n/SIZE%SIZE-GRID_RADIUS,dy=n/(SIZE*SIZE);
        double x=Math.max(0,Math.abs(dx)-1.4),z=Math.max(0,Math.abs(dz)-1.4),down=dy+FixtureOptics.ORIGIN-.5;
        return x*x+z*z+down*down<RADIUS*RADIUS;
    }).toArray();
    private int giBounces=1,shadowSamples=1;
    private long settingsRevision=Long.MIN_VALUE;
    private GlobalLights settings;
    private static final int GI_RANGE=6, GI_ABOVE=GI_RANGE, GRID_HEIGHT=RADIUS+1+GI_ABOVE, GRID_CELLS=SIZE*SIZE*GRID_HEIGHT;
    private static final int MAX_ACTIVE_GRIDS=4;
    private static final Map<ServerLevel,WorldLights> WORLDS=Collections.synchronizedMap(new IdentityHashMap<>());
    private final LightField field=new LightField();
    private final Map<BlockPos,Source> sources=new LinkedHashMap<>();
    private final Map<Long,int[]> merged=new HashMap<>();
    private final Map<Long,int[]> directMerged=new HashMap<>();
    private final Set<Long> dirtySections=new HashSet<>();
    private final ArrayDeque<Source> queue=new ArrayDeque<>();
    private record Mutation(BlockPos pos,boolean discard){}
    private final ConcurrentLinkedQueue<Mutation> changes=new ConcurrentLinkedQueue<>();
    private record ChunkChange(ChunkPos pos,boolean discard){}
    private final ConcurrentLinkedQueue<ChunkChange> chunks=new ConcurrentLinkedQueue<>();
    private boolean bound;
    private int activeGrids;
    private long solvedCells;
    private double solverMs;
    private final Map<Long,Set<Source>> sourceIndex=new HashMap<>();
    private final Map<BlockPos,Boolean> invalidatedBlocks=new HashMap<>();
    private final ru.bytewizard.industriallight.network.SectionSync sync=new ru.bytewizard.industriallight.network.SectionSync();
    private static final class Source {
        final BlockPos pos;
        int cursor,phase,bounce,linearColor;
        LampSpec spec,local;
        Direction facing=Direction.EAST;
        boolean extended;
        BounceGrid grid;
        int[] incoming,next;
        final Set<Long> writable=new HashSet<>();
        boolean queued,invalid=true,discardPublished=true,retaining;
        Map<Long,int[]> complete=Map.of(),direct=Map.of(),pendingDirect=Map.of(),building=new HashMap<>();
        Source(BlockPos p,LampSpec local,LampSpec spec){pos=p.immutable();this.local=local;this.spec=spec;linearColor=spec.linearColor();}
    }
    private WorldLights(){}
    private static WorldLights of(ServerLevel level){synchronized(WORLDS){return WORLDS.computeIfAbsent(level,k->new WorldLights());}}
    private static WorldLights existing(ServerLevel level){return WORLDS.get(level);}
    public static void observe(ServerLevel level,BlockPos pos,LampSpec spec){
        WorldLights w=of(level);
        LampSpec effective=w.settings==null?spec:w.settings.apply(spec);
        Source s=w.sources.get(pos);
        if(s==null){s=new Source(pos,spec,effective);w.sources.put(s.pos,s);w.index(s,true);w.enqueue(s);}
        else{s.local=spec;if(!s.spec.equals(effective)){s.spec=effective;s.linearColor=effective.linearColor();w.invalidate(s,true);}}
    }
    public static void remove(ServerLevel level,BlockPos pos){
        WorldLights w=existing(level);if(w==null)return;
        Source s=w.sources.remove(pos);if(s!=null){w.index(s,false);w.withdraw(s);w.queue.remove(s);}
        w.publish();
    }
    public static boolean nearby(ServerLevel level,BlockPos pos){WorldLights w=existing(level);return w!=null&&w.sourceIndex.containsKey(LightField.section(pos));}
    public static void changed(ServerLevel level,BlockPos pos){changed(level,pos,true);}
    public static void changed(ServerLevel level,BlockPos pos,boolean discard){WorldLights w=existing(level);if(w!=null&&w.sourceIndex.containsKey(LightField.section(pos)))w.changes.add(new Mutation(pos.immutable(),discard));}
    public static void chunkLoad(ChunkEvent.Load event){
        if(event.getLevel() instanceof ServerLevel level){WorldLights w=existing(level);if(w!=null)w.chunks.add(new ChunkChange(event.getChunk().getPos(),false));}
    }
    public static void chunkUnload(ChunkEvent.Unload event){
        if(event.getLevel() instanceof ServerLevel level){WorldLights w=existing(level);if(w!=null)w.chunks.add(new ChunkChange(event.getChunk().getPos(),true));}
    }
    public static void levelUnload(LevelEvent.Unload event){
        if(event.getLevel() instanceof ServerLevel level)WORLDS.remove(level);
    }
    public static void tick(LevelTickEvent.Post event){
        if(event.getLevel() instanceof ServerLevel level){WorldLights w=existing(level);if(w!=null)w.update(level);}
    }
    public static int sample(ServerLevel level,BlockPos pos){WorldLights w=existing(level);return w==null?0:w.field.sample(pos);}
    public static int sampleDirect(ServerLevel level,BlockPos pos){
        WorldLights w=existing(level);if(w==null)return 0;
        int[] section=w.directMerged.get(LightField.section(pos));return section==null?0:section[LightField.index(pos)];
    }
    public static void forgetPlayer(java.util.UUID player){synchronized(WORLDS){for(WorldLights w:WORLDS.values())w.sync.forget(player);}}
    public static String stats(ServerLevel level){
        WorldLights w=existing(level);
        return w==null?"sources=0, pending=0, sections=0":"sources="+w.sources.size()+", pending="+w.queue.size()+", sections="+w.field.sections()+", GI bounces="+w.giBounces+", shadow samples="+w.shadowSamples+", GI above="+GI_ABOVE+", active grids="+w.activeGrids+", processed cells="+w.solvedCells+", solver ms="+String.format(java.util.Locale.ROOT,"%.3f",w.solverMs)+", "+w.sync.stats();
    }
    /** Read-only scan of published fields, bounded to 27 nearest sections. */
    public static String giReport(ServerLevel level,BlockPos near){
        WorldLights w=existing(level);
        if(w==null)return "GI: no light field";
        int count=0,best=0;BlockPos bestPos=null;int bestDirect=0,bestCombined=0;
        for(int sx=(near.getX()>>4)-1;sx<=(near.getX()>>4)+1;sx++)for(int sy=(near.getY()>>4)-1;sy<=(near.getY()>>4)+1;sy++)for(int sz=(near.getZ()>>4)-1;sz<=(near.getZ()>>4)+1;sz++){
            long key=net.minecraft.core.SectionPos.asLong(sx,sy,sz);
            int[] d=w.directMerged.get(key),a=w.merged.get(key);if(a==null)continue;
            for(int i=0;i<4096;i++){
                int delta=LightMath.level(a[i])-LightMath.level(d==null?0:d[i]);
                if(delta>0){
                    count++;
                    if(delta>best){best=delta;bestPos=new BlockPos(sx*16+(i&15),sy*16+(i>>8),sz*16+((i>>4)&15));bestDirect=d==null?0:d[i];bestCombined=a[i];}
                }
            }
        }
        return "GI: pending="+w.queue.size()+", cells with increased level="+count+", max delta="+best+
            (bestPos==null?"":", sample="+bestPos.getX()+" "+bestPos.getY()+" "+bestPos.getZ()+", direct="+LightMath.level(bestDirect)+", combined="+LightMath.level(bestCombined));
    }
    private void bind(ServerLevel level){
        if(bound)return;
        var engine=level.getLightEngine();
        if((Object)engine instanceof FieldAccess access)access.industriallight$bind(field);
        bound=true;
    }
    private void index(Source s,boolean add){
        for(int x=(s.pos.getX()-GRID_RADIUS)>>4;x<=(s.pos.getX()+GRID_RADIUS)>>4;x++)
            for(int y=(s.pos.getY()-RADIUS)>>4;y<=(s.pos.getY()+GI_ABOVE)>>4;y++)
                for(int z=(s.pos.getZ()-GRID_RADIUS)>>4;z<=(s.pos.getZ()+GRID_RADIUS)>>4;z++){
                    long key=net.minecraft.core.SectionPos.asLong(x,y,z);
                    if(add)sourceIndex.computeIfAbsent(key,k->new HashSet<>()).add(s);
                    else {Set<Source> set=sourceIndex.get(key);if(set!=null){set.remove(s);if(set.isEmpty())sourceIndex.remove(key);}}
                }
    }
    private void enqueue(Source s){if(!s.queued){s.queued=true;queue.addLast(s);}}
    private void invalidate(Source s,boolean discard){s.invalid=true;s.discardPublished|=discard;enqueue(s);}
    private void resetBuild(Source s){
        s.pendingDirect=Map.of();s.building=new HashMap<>();s.writable.clear();s.cursor=0;s.phase=0;s.bounce=0;releaseGrid(s);
    }
    private void withdraw(Source s){
        dirtySections.addAll(s.complete.keySet());dirtySections.addAll(s.direct.keySet());s.complete=Map.of();s.direct=Map.of();
        s.retaining=false;resetBuild(s);
    }
    private void restart(Source s){
        if(s.discardPublished||!s.spec.emitting())withdraw(s);
        else{resetBuild(s);s.retaining=!s.complete.isEmpty();}
        s.invalid=false;s.discardPublished=false;
    }
    private void commitBuild(Source s){
        dirtySections.addAll(s.complete.keySet());dirtySections.addAll(s.direct.keySet());
        // GI accumulates weak RGB internally; publish only cells with a matching 0..15 level.
        for(long key:s.writable){
            int[] cells=s.building.get(key);
            if(cells==null)continue;
            boolean nonzero=false;
            for(int i=0;i<cells.length;i++){cells[i]=LightMath.quantizeRadiance(cells[i]);nonzero|=cells[i]!=0;}
            if(!nonzero)s.building.remove(key);
        }
        s.complete=Map.copyOf(s.building);s.direct=s.pendingDirect;
        dirtySections.addAll(s.complete.keySet());dirtySections.addAll(s.direct.keySet());
        s.retaining=false;s.pendingDirect=Map.of();s.building=new HashMap<>();s.writable.clear();releaseGrid(s);
    }
    private void releaseGrid(Source s){
        if(s.grid!=null){activeGrids--;s.grid=null;s.incoming=null;s.next=null;}
    }
    private void update(ServerLevel level){
        bind(level);
        settings=GlobalLights.get(level);
        if(settingsRevision!=settings.revision()){
            settingsRevision=settings.revision();giBounces=settings.bounces();shadowSamples=settings.shadowSamples();
            for(Source s:sources.values()){s.spec=settings.apply(s.local);s.linearColor=s.spec.linearColor();invalidate(s,true);}
        }
        // Coalesce all mutations before any raycasting. No world access from a lighting worker.
        for(Mutation m;(m=changes.poll())!=null;)invalidatedBlocks.merge(m.pos(),m.discard(),(a,b)->a||b);
        for(var e:invalidatedBlocks.entrySet()){
            BlockPos p=e.getKey();Set<Source> affected=sourceIndex.get(LightField.section(p));
            if(affected==null)continue;
            for(Source s:affected){
                int dx=p.getX()-s.pos.getX(),dy=p.getY()-s.pos.getY(),dz=p.getZ()-s.pos.getZ();
                if(Math.abs(dx)>GRID_RADIUS||Math.abs(dz)>GRID_RADIUS||dy < -RADIUS||dy>GI_ABOVE)continue;
                // All direct rays and GI samples are contained in this fixed source volume.
                invalidate(s,e.getValue());
            }
        }
        invalidatedBlocks.clear();
        for(ChunkChange change;(change=chunks.poll())!=null;){
            ChunkPos c=change.pos();
            for(Source s:sources.values())if(s.pos.getX()+GRID_RADIUS>=c.getMinBlockX()&&s.pos.getX()-GRID_RADIUS<=c.getMaxBlockX()
                &&s.pos.getZ()+GRID_RADIUS>=c.getMinBlockZ()&&s.pos.getZ()-GRID_RADIUS<=c.getMaxBlockZ()){invalidate(s,change.discard());}
        }
        for(var it=sources.values().iterator();it.hasNext();){
            Source s=it.next();
            if(!level.hasChunkAt(s.pos)){index(s,false);withdraw(s);queue.remove(s);it.remove();continue;}
            BlockState state=level.getBlockState(s.pos);
            if(!state.is(IndustrialLight.PROBE.get())||ProbeLamp.tail(state)){index(s,false);withdraw(s);queue.remove(s);it.remove();continue;}
            Direction facing=state.getValue(ProbeLamp.FACING);
            BlockPos other=s.pos.relative(facing);
            boolean extended=state.getValue(ProbeLamp.LINKED)&&level.hasChunkAt(other)&&ProbeLamp.matched(state,level.getBlockState(other));
            if(s.facing!=facing||s.extended!=extended){s.facing=facing;s.extended=extended;invalidate(s,true);}
            int power=state.getValue(ProbeLamp.POWER);
            if(s.local.power()!=power){s.local=new LampSpec(power,s.local.color(),s.local.range(),s.local.beam());s.spec=settings.apply(s.local);invalidate(s,true);}
            if(level.getBlockEntity(s.pos) instanceof ru.bytewizard.industriallight.ProbeLampEntity entity)entity.visual(level,s.spec);
            if(extended&&level.getBlockEntity(other) instanceof ru.bytewizard.industriallight.ProbeLampEntity tail)tail.visual(level,s.spec);
            if(s.invalid)restart(s);
        }
        int remaining=BUDGET;
        long start=System.nanoTime();
        while(remaining>0&&!queue.isEmpty()&&System.nanoTime()-start<TIME_BUDGET){
            Source s=queue.removeFirst();s.queued=false;
            if(!s.spec.emitting())continue;
            if(s.phase==1&&s.grid==null){
                if(activeGrids>=MAX_ACTIVE_GRIDS){enqueue(s);remaining--;continue;}
                s.grid=new BounceGrid(SIZE,GRID_HEIGHT,SIZE);activeGrids++;
            }
            int batch=Math.min(64,remaining);
            for(int i=0;i<batch&&s.phase<4;i++){step(level,s);solvedCells++;remaining--;if(s.phase==1&&s.grid==null)break;}
            if(s.phase<4)enqueue(s);
            else commitBuild(s);
        }
        solverMs=(System.nanoTime()-start)/1e6;
        publish();
        sync.tick(level,merged);
    }
    private void step(ServerLevel level,Source s){
        if(s.phase==0){
            solve(level,s,DIRECT_CELLS[s.cursor++]);
            if(s.cursor==DIRECT_CELLS.length){
                s.cursor=0;s.phase=giBounces==0||s.building.isEmpty()?4:1;
                s.pendingDirect=Map.copyOf(s.building);
                if(s.phase==1&&!s.retaining){
                    // Initial/unsafe rebuilds still publish direct light early.
                    dirtySections.addAll(s.complete.keySet());dirtySections.addAll(s.direct.keySet());
                    s.direct=s.pendingDirect;s.complete=s.pendingDirect;dirtySections.addAll(s.complete.keySet());
                }
                // Future GI writes must clone arrays shared by pendingDirect as well.
                s.writable.clear();
            }
            return;
        }
        int n=s.cursor++,dx=n%SIZE-GRID_RADIUS,dz=n/SIZE%SIZE-GRID_RADIUS,dy=n/(SIZE*SIZE)-GI_ABOVE;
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
            int dist=dx*dx+dz*dz+dy*dy;
            if(s.extended){int x=dx-s.facing.getStepX(),z=dz-s.facing.getStepZ();dist=Math.min(dist,x*x+z*z+dy*dy);}
            if(dist<=s.spec.range()*s.spec.range())s.next[n]=s.grid.gather(n,s.incoming,GI_RANGE);
            if(s.cursor==GRID_CELLS){s.phase=3;s.cursor=0;}
        }else if(s.phase==3){
            int v=s.next[n];
            if(v!=0){
                long key=LightField.section(target);int[] section=s.building.get(key);
                if(s.writable.add(key)){section=section==null?new int[4096]:section.clone();s.building.put(key,section);}
                int i=LightField.index(target);section[i]=LightMath.addRadiance(section[i],v);
            }
            if(s.cursor==GRID_CELLS){
                s.cursor=0;
                if(++s.bounce>=giBounces)s.phase=4;
                else{s.incoming=s.next;s.next=new int[GRID_CELLS];s.phase=2;}
            }
        }
    }
    private void solve(ServerLevel level,Source s,int n){
        int dx=n%SIZE-GRID_RADIUS,dz=(n/SIZE)%SIZE-GRID_RADIUS,dy=n/(SIZE*SIZE);
        BlockPos target=s.pos.offset(dx,-dy,dz);
        if(level.isOutsideBuildHeight(target)||!loaded(level,s.pos,target))return;
        // A cell containing farmland or a bottom slab still contains free air above
        // its collision shape. Sample that air, not the solid center of the block.
        var shape=level.getBlockState(target).getCollisionShape(level,target);
        double y=.5;
        if(!shape.isEmpty()){
            double top=shape.max(Direction.Axis.Y);
            if(top>=.5&&top<1.0)y=(top+1.0)*.5;
        }
        Vec3 end=new Vec3(target.getX()+.5,target.getY()+y,target.getZ()+.5);
        int packed=segment(level,s,s.pos,end);
        if(s.extended){
            BlockPos second=s.pos.relative(s.facing);
            if(loaded(level,second,target))packed=LightMath.add(packed,segment(level,s,second,end));
        }
        if(packed==0)return;
        s.building.computeIfAbsent(LightField.section(target),k->new int[4096])[LightField.index(target)]=packed;
    }
    private int segment(ServerLevel level,Source s,BlockPos pos,Vec3 end){
        boolean xAxis=s.facing.getAxis()==Direction.Axis.X;
        int r=0,g=0,b=0;
        for(int i=0;i<shadowSamples;i++){
            double along=FixtureOptics.along(i),across=FixtureOptics.across(i);
            Vec3 start=Vec3.atBottomCenterOf(pos).add(xAxis?along:across,FixtureOptics.ORIGIN,xAxis?across:along);
            double intensity=LightMath.intensity(end.x-start.x,start.y-end.y,end.z-start.z,s.spec.power(),s.spec.range(),s.spec.beam());
            int sample=LightMath.pack(intensity,s.linearColor);
            if(sample==0)continue;
            int value=RayTransmission.trace(level,start,end,sample);
            r+=(value>>>16)&255;g+=(value>>>8)&255;b+=value&255;
        }
        double denom=255.0*shadowSamples;
        return LightMath.packRgb(r/denom,g/denom,b/denom);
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
            int[] out=null,directOut=null;
            for(Source s:sourceIndex.getOrDefault(section,Set.of())){
                int[] direct=s.direct.get(section);
                if(direct!=null){if(directOut==null)directOut=direct.clone();else for(int i=0;i<4096;i++)directOut[i]=LightMath.add(directOut[i],direct[i]);}
                int[] data=s.complete.get(section);if(data==null)continue;
                if(out==null)out=data.clone();
                else for(int i=0;i<4096;i++)out[i]=LightMath.add(out[i],data[i]);
            }
            if(directOut==null)directMerged.remove(section);else if(!Arrays.equals(directMerged.get(section),directOut))directMerged.put(section,directOut);
            if(out==null)merged.remove(section);else if(!Arrays.equals(merged.get(section),out))merged.put(section,out);
        }
        dirtySections.clear();field.publish(merged);
    }
}

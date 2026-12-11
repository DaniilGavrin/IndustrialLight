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
 * Published sections are immutable. New sources stream direct light before GI.
 * Geometry edits retain the last committed field; actual source removal/off withdraws its contribution.
 */
public final class WorldLights {
    public static final int RADIUS=16;
    private static final int BUDGET=Math.max(128,Math.min(262144,Integer.getInteger("industriallight.cellsPerTick",65536))), GRID_RADIUS=RADIUS+1, SIZE=2*GRID_RADIUS+1, CELLS=SIZE*SIZE*(RADIUS+1);
    private static final long TIME_BUDGET=Math.max(1,Math.min(100,Integer.getInteger("industriallight.solverMillis",30)))*1_000_000L;
    private static final int[] DIRECT_CELLS=DirectOrder.nearestFirst(SIZE,RADIUS+1,n->{
        int dx=n%SIZE-GRID_RADIUS,dz=n/SIZE%SIZE-GRID_RADIUS,dy=n/(SIZE*SIZE);
        double x=Math.max(0,Math.abs(dx)-1.5),z=Math.max(0,Math.abs(dz)-1.5),down=Math.max(0,dy-.5);
        return x*x+z*z+down*down<RADIUS*RADIUS;
    });
    private int giBounces=1,shadowSamples=1;
    private long settingsRevision=Long.MIN_VALUE;
    private GlobalLights settings;
    private static final int GI_RANGE=6, GI_ABOVE=GI_RANGE, GRID_HEIGHT=RADIUS+1+GI_ABOVE, GRID_CELLS=SIZE*SIZE*GRID_HEIGHT;
    private static final int MAX_ACTIVE_GRIDS=Math.max(1,Math.min(16,Integer.getInteger("industriallight.activeGrids",8)));
    private static final int GI_CACHE_LIMIT=Math.max(0,Math.min(256,Integer.getInteger("industriallight.giCacheSources",64)));
    private record GiCache(BounceGrid grid,int[][] layers){}
    private final Map<Source,GiCache> giCache=new LinkedHashMap<>(16,.75f,true);
    private long localJobs,localRays,localGather;
    private static final Map<ServerLevel,WorldLights> WORLDS=Collections.synchronizedMap(new IdentityHashMap<>());
    private final LightField field=new LightField();
    private final Map<BlockPos,Source> sources=new LinkedHashMap<>();
    private final Map<Long,int[]> merged=new HashMap<>();
    private final Map<Long,int[]> directMerged=new HashMap<>();
    private final Set<Long> dirtySections=new HashSet<>();
    private final ArrayDeque<Source> directQueue=new ArrayDeque<>(),giQueue=new ArrayDeque<>();
    private record Mutation(BlockPos pos,boolean discard,boolean fixture){}
    private final ConcurrentLinkedQueue<Mutation> changes=new ConcurrentLinkedQueue<>();
    private record ChunkChange(ChunkPos pos,boolean discard){}
    private final ConcurrentLinkedQueue<ChunkChange> chunks=new ConcurrentLinkedQueue<>();
    private boolean bound,firstPublish;
    private PersistentLightCache diskCache;
    private long diskHits,diskMisses,diskRestoredSections,diskRefreshes;
    // Load notifications may precede FULL availability. Discover only already
    // available chunks on the server thread, never force a chunk load here.
    private final Set<ChunkPos> undiscovered=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private record PlantUpdate(BlockPos pos,net.minecraft.world.level.block.Block block,Direction direction){}
    private final Set<PlantUpdate> deferredPlants=new LinkedHashSet<>();
    private long deferredRandomTicks,deferredScheduledTicks,deferredShapes,replayedShapes;
    private int activeGrids;
    private long solvedCells;
    private double solverMs,workerMs,lastRebuildMs;
    private long busySince;
    private long workerCells,workerJobs,workerFailures,solidSkips,directWorkerCells,directWorkerJobs,directFallbacks,snapshotCells;
    private static final boolean PARALLEL_DIRECT=!Boolean.getBoolean("industriallight.serialDirect");
    private static final boolean VERIFY_DIRECT=Boolean.getBoolean("industriallight.verifyDirect");
    private static final int MAX_DIRECT_SNAPSHOTS=8;
    private int activeSnapshots;
    private final Map<Long,DirectSnapshot.Cell> collisionCache=new HashMap<>();
    private record Receiver(double height,boolean opaqueFull){}
    // Shared only within this server tick: never cache live world objects on a worker.
    private final Map<Long,Receiver> receiverCache=new HashMap<>();
    private final Map<Long,Boolean> loadedCache=new HashMap<>();
    private final Map<Long,Set<Source>> sourceIndex=new HashMap<>();
    private final Map<BlockPos,Mutation> invalidatedBlocks=new HashMap<>();
    private final ru.bytewizard.industriallight.network.SectionSync sync=new ru.bytewizard.industriallight.network.SectionSync();
    private static final class Source {
        final BlockPos pos;
        int cursor,phase,bounce,linearColor;
        LampSpec spec,local;
        Direction facing=Direction.EAST;
        boolean extended;
        BounceGrid grid;
        BounceGrid.Transport transport;
        LightWorkers.Job giWork,directWork;
        DirectSnapshot snapshot;
        boolean directSerial;
        int[] giIndices;
        boolean workerFallback;
        int[] incoming,next;
        final Set<Long> writable=new HashSet<>();
        final Set<BlockPos> edits=new LinkedHashSet<>(),directEdits=new LinkedHashSet<>();
        Set<BlockPos> patchOriginalEdits,patchOriginalDirectEdits;
        boolean localPatch;
        int[] patchCells;
        BitSet patchGeometry,patchChanged,patchIncomingChanged,patchAffected,patchNextChanged;
        int[][] bounceLayers;
        GiCache patchCache;
        Map<Long,int[]> patchCombined;
        final Set<Long> patchWritable=new HashSet<>();
        boolean queued,invalid=true,discardPublished=true,retaining,giAgain;
        boolean initialReady,cacheTried,cachedReady;
        int cachedCoverage;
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
        else{s.local=spec;if(!s.spec.equals(effective)){s.cachedReady=false;s.spec=effective;s.linearColor=effective.linearColor();w.invalidate(s,!effective.emitting());if(!effective.emitting())w.cache(level).forget(pos);}}
    }
    public static void remove(ServerLevel level,BlockPos pos){
        WorldLights w=existing(level);if(w==null)return;
        w.cache(level).forget(pos);
        Source s=w.sources.remove(pos);if(s!=null){w.index(s,false);w.giCache.remove(s);w.withdraw(s);w.dequeue(s);}
        w.publish();
    }
    public static boolean nearby(ServerLevel level,BlockPos pos){WorldLights w=existing(level);return w!=null&&w.sourceIndex.containsKey(LightField.section(pos));}
    public static void changed(ServerLevel level,BlockPos pos){changed(level,pos,true);}
    public static void changed(ServerLevel level,BlockPos pos,boolean discard){WorldLights w=existing(level);if(w!=null&&w.sourceIndex.containsKey(LightField.section(pos)))w.changes.add(new Mutation(pos.immutable(),discard,false));}
    public static void fixtureChanged(ServerLevel level,BlockPos pos){
        WorldLights w=existing(level);
        if(w!=null&&w.sourceIndex.containsKey(LightField.section(pos)))w.changes.add(new Mutation(pos.immutable(),false,true));
    }
    public static void levelLoad(LevelEvent.Load event){
        if(event.getLevel() instanceof ServerLevel level)of(level);
    }
    public static void chunkLoad(ChunkEvent.Load event){
        if(event.getLevel() instanceof ServerLevel level)of(level).undiscovered.add(event.getChunk().getPos());
    }
    public static void chunkUnload(ChunkEvent.Unload event){
        if(event.getLevel() instanceof ServerLevel level){WorldLights w=existing(level);if(w!=null){w.undiscovered.remove(event.getChunk().getPos());w.chunks.add(new ChunkChange(event.getChunk().getPos(),true));}}
    }
    public static void levelUnload(LevelEvent.Unload event){
        if(event.getLevel() instanceof ServerLevel level){
            WorldLights w=WORLDS.remove(level);
            if(w!=null)for(Source s:w.sources.values())w.releaseGrid(s);
        }
    }
    public static void preTick(LevelTickEvent.Pre event){
        if(event.getLevel() instanceof ServerLevel level){
            WorldLights w=existing(level);
            if(w!=null&&(!w.firstPublish||!w.undiscovered.isEmpty()))w.bootstrapCache(level);
        }
    }
    public static void tick(LevelTickEvent.Post event){
        if(event.getLevel() instanceof ServerLevel level){WorldLights w=existing(level);if(w!=null)w.update(level);}
    }
    /** Readiness is distinct from brightness. Zero remains a valid light value.
     * Only unknown startup/streaming coverage suspends destructive updates. */
    private boolean waitingForLight(BlockPos pos){
        if(!firstPublish)return true;
        if(!undiscovered.isEmpty()){
            int x=pos.getX()>>4,z=pos.getZ()>>4;
            int reach=(GRID_RADIUS+15)/16;
            for(int dx=-reach;dx<=reach;dx++)for(int dz=-reach;dz<=reach;dz++)
                if(undiscovered.contains(new ChunkPos(x+dx,z+dz)))return true;
        }
        Set<Source> nearby=sourceIndex.get(LightField.section(pos));
        if(nearby!=null)for(Source s:nearby){
            if(s.initialReady||s.cachedReady||!s.spec.emitting())continue;
            int dx=pos.getX()-s.pos.getX(),dy=pos.getY()-s.pos.getY(),dz=pos.getZ()-s.pos.getZ();
            if(Math.abs(dx)<=GRID_RADIUS&&Math.abs(dz)<=GRID_RADIUS&&dy>=-RADIUS&&dy<=GI_ABOVE)return true;
        }
        return false;
    }
    public static boolean deferRandomTick(ServerLevel level,BlockPos pos){
        WorldLights w=existing(level);
        if(w==null||!w.waitingForLight(pos))return false;
        w.deferredRandomTicks++;return true;
    }
    public static boolean deferPlantTick(ServerLevel level,BlockPos pos){
        WorldLights w=existing(level);
        if(w==null||!w.waitingForLight(pos))return false;
        w.deferredScheduledTicks++;return true;
    }
    public static boolean deferPlantShape(ServerLevel level,BlockPos pos,BlockState state,Direction direction){
        WorldLights w=existing(level);
        if(w==null||!w.waitingForLight(pos))return false;
        w.deferredPlants.add(new PlantUpdate(pos.immutable(),state.getBlock(),direction));
        w.deferredShapes++;return true;
    }
    private PersistentLightCache cache(ServerLevel level){
        if(diskCache==null)diskCache=PersistentLightCache.get(level);
        return diskCache;
    }
    private void bootstrapCache(ServerLevel level){
        bind(level);
        settings=GlobalLights.get(level);
        if(settingsRevision==Long.MIN_VALUE){giBounces=settings.bounces();shadowSamples=settings.shadowSamples();}
        cache(level);discover(level);
        for(Source s:sources.values())restoreCache(level,s);
        // Pre-tick publication: vanilla/mod simulation can consume restored
        // brightness immediately. Uncovered sources keep the readiness barrier.
        publish();
    }
    private void restoreCache(ServerLevel level,Source s){
        if(s.cacheTried||!level.hasChunkAt(s.pos))return;
        if(!s.complete.isEmpty()||s.cursor!=0||s.phase!=0){s.cacheTried=true;return;}
        BlockState state=level.getBlockState(s.pos);
        if(!state.is(IndustrialLight.PROBE.get())||ProbeLamp.tail(state))return;
        Direction facing=state.getValue(ProbeLamp.FACING);
        BlockPos partner=s.pos.relative(facing);
        // Never restore a linked source before checking the actual partner.
        if(state.getValue(ProbeLamp.LINKED)&&!level.hasChunkAt(partner))return;
        boolean extended=state.getValue(ProbeLamp.LINKED)&&ProbeLamp.matched(state,level.getBlockState(partner));
        s.cacheTried=true;
        LampSpec spec=settings.apply(s.local);
        var e=cache(level).find(s.pos);
        if(e==null||!spec.emitting()||!e.matches(spec,facing,extended,settings.bounces(),settings.shadowSamples())){
            if(e!=null)cache(level).forget(s.pos);
            diskMisses++;return;
        }
        s.spec=spec;s.linearColor=spec.linearColor();s.facing=facing;s.extended=extended;
        s.direct=e.direct();s.complete=e.combined();
        s.cachedCoverage=e.coverage();
        int loaded=PersistentLightCache.coverage(level,s.pos);
        s.cachedReady=(loaded&~s.cachedCoverage)==0;
        s.discardPublished=false;s.retaining=true;
        dirtySections.addAll(s.direct.keySet());dirtySections.addAll(s.complete.keySet());
        diskHits++;diskRestoredSections+=s.complete.size();
        // Keep invalid=true: the normal solver must validate/rebuild every restored field.
    }
    private void discover(ServerLevel level){
        int count=0;
        for(ChunkPos pos:undiscovered){
            var chunk=level.getChunkSource().getChunkNow(pos.x,pos.z);
            if(chunk==null)continue;
            for(BlockPos at:new HashSet<>(chunk.getBlockEntitiesPos())){
                BlockState state=chunk.getBlockState(at);
                if(state.is(IndustrialLight.PROBE.get())&&!ProbeLamp.tail(state)
                    &&chunk.getBlockEntity(at) instanceof ru.bytewizard.industriallight.ProbeLampEntity entity)
                    observe(level,at,entity.spec());
            }
            undiscovered.remove(pos);
            chunks.add(new ChunkChange(pos,false));
            if(++count>=64)break;
        }
    }
    private void replayPlants(ServerLevel level){
        if(deferredPlants.isEmpty())return;
        List<PlantUpdate> ready=new ArrayList<>();
        for(var it=deferredPlants.iterator();it.hasNext()&&ready.size()<256;){
            PlantUpdate p=it.next();
            if(!level.hasChunkAt(p.pos())||!level.hasChunkAt(p.pos().relative(p.direction()))||waitingForLight(p.pos()))continue;
            it.remove();ready.add(p);
        }
        for(PlantUpdate p:ready){
            BlockState state=level.getBlockState(p.pos());
            if(!state.is(p.block()))continue;
            BlockPos neighbor=p.pos().relative(p.direction());
            BlockState next=state.updateShape(p.direction(),level.getBlockState(neighbor),level,p.pos(),neighbor);
            net.minecraft.world.level.block.Block.updateOrDestroy(state,next,level,p.pos(),3);
            replayedShapes++;
        }
    }
    public static int sample(ServerLevel level,BlockPos pos){WorldLights w=existing(level);return w==null?0:w.field.sample(pos);}
    public static int sampleDirect(ServerLevel level,BlockPos pos){
        WorldLights w=existing(level);if(w==null)return 0;
        int[] section=w.directMerged.get(LightField.section(pos));return section==null?0:section[LightField.index(pos)];
    }
    public static void forgetPlayer(java.util.UUID player){synchronized(WORLDS){for(WorldLights w:WORLDS.values())w.sync.forget(player);}}
    public static String stats(ServerLevel level){
        WorldLights w=existing(level);
        return w==null?"sources=0, pending=0, sections=0":"sources="+w.sources.size()+", pending="+w.pending()+", disk cache sources="+(w.diskCache==null?0:w.diskCache.size())+", disk cache MiB="+String.format(java.util.Locale.ROOT,"%.2f",w.diskCache==null?0:w.diskCache.bytes()/1048576.0)+", disk hits="+w.diskHits+", disk misses="+w.diskMisses+", disk restored sections="+w.diskRestoredSections+", disk refreshes="+w.diskRefreshes+", light bootstrap sources="+w.sources.values().stream().filter(s->!s.initialReady&&s.spec.emitting()).count()+", undiscovered chunks="+w.undiscovered.size()+", deferred random ticks="+w.deferredRandomTicks+", deferred plant ticks="+w.deferredScheduledTicks+", deferred plant shapes="+w.deferredShapes+", replayed plant shapes="+w.replayedShapes+", waiting plant shapes="+w.deferredPlants.size()+", direct pending="+w.directQueue.size()+", GI pending="+w.giQueue.size()+", sections="+w.field.sections()+", GI bounces="+w.giBounces+", shadow samples="+w.shadowSamples+", optics=diffuse-area, area samples="+DiffuseAreaLight.samples(w.shadowSamples)+", GI above="+GI_ABOVE+", active grids="+w.activeGrids+", local jobs="+w.localJobs+", local rays="+w.localRays+", local GI="+w.localGather+", GI cache="+w.giCache.size()+", "+LightWorkers.status()+", worker jobs="+w.workerJobs+", worker cells="+w.workerCells+", worker failures="+w.workerFailures+", worker ms="+String.format(java.util.Locale.ROOT,"%.2f",w.workerMs)+", rebuild elapsed ms="+(w.busySince==0?0:(System.nanoTime()-w.busySince)/1_000_000L)+", last rebuild ms="+String.format(java.util.Locale.ROOT,"%.1f",w.lastRebuildMs)+", direct worker jobs="+w.directWorkerJobs+", direct worker cells="+w.directWorkerCells+", direct fallbacks="+w.directFallbacks+", snapshot cells="+w.snapshotCells+", active snapshots="+w.activeSnapshots+", solid skips="+w.solidSkips+", processed cells="+w.solvedCells+", solver ms="+String.format(java.util.Locale.ROOT,"%.3f",w.solverMs)+", "+w.sync.stats();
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
        return "GI: pending="+w.pending()+", cells with increased level="+count+", max delta="+best+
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
    private int pending(){return directQueue.size()+giQueue.size();}
    private void enqueue(Source s){
        if(!s.queued){s.queued=true;(s.phase==0?directQueue:giQueue).addLast(s);}
    }
    private void dequeue(Source s){directQueue.remove(s);giQueue.remove(s);s.queued=false;}
    private Source poll(){
        for(int i=directQueue.size();i>0;i--){
            Source s=directQueue.removeFirst();
            if(!waitingDirect(s))return s;
            directQueue.addLast(s);
        }
        // Do not repeatedly spend the cell budget on GI jobs waiting for a scratch grid.
        for(int i=giQueue.size();i>0;i--){
            Source s=giQueue.removeFirst();
            boolean waiting=s.phase==2&&LightWorkers.enabled()&&!s.workerFallback&&
                (s.giWork!=null?!s.giWork.done():!LightWorkers.available());
            if(!waiting&&(s.phase!=1||s.grid!=null||activeGrids<MAX_ACTIVE_GRIDS))return s;
            giQueue.addLast(s);
        }
        return null;
    }
    private void invalidate(Source s,boolean discard){giCache.remove(s);s.invalid=true;s.discardPublished|=discard;enqueue(s);}
    private void refreshGi(Source s){
        if(giBounces==0||s.invalid||!s.spec.emitting())return;
        if(s.queued){
            // A direct job has not started its geometry capture yet. A GI job might
            // already have captured the edited cell, so finish it and refresh once more.
            if(s.phase>=1)s.giAgain=true;
            return;
        }
        if(s.direct.isEmpty())return;
        resetBuild(s);s.pendingDirect=s.direct;s.building=new HashMap<>(s.direct);
        s.phase=1;s.retaining=true;enqueue(s);
    }
    private void resetBuild(Source s){
        s.pendingDirect=Map.of();s.building=new HashMap<>();s.writable.clear();s.cursor=0;s.phase=0;s.bounce=0;s.giAgain=false;releaseGrid(s);
        clearPatch(s);s.bounceLayers=null;
    }
    private void withdraw(Source s){
        dirtySections.addAll(s.complete.keySet());dirtySections.addAll(s.direct.keySet());s.complete=Map.of();s.direct=Map.of();
        s.retaining=false;resetBuild(s);
    }
    private void restart(Source s){
        dequeue(s);
        if(s.discardPublished||!s.spec.emitting())withdraw(s);
        else{resetBuild(s);s.retaining=!s.complete.isEmpty();}
        s.invalid=false;s.discardPublished=false;s.edits.clear();s.directEdits.clear();
        if(s.spec.emitting()){
            // A genuinely new source should not wait behind distant GI rebuilds.
            if(s.complete.isEmpty()){s.queued=true;directQueue.addFirst(s);}
            else enqueue(s);
        }
    }
    private void publishDirect(Source s,boolean finalPass){
        if(finalPass){
            dirtySections.addAll(s.complete.keySet());dirtySections.addAll(s.direct.keySet());
            dirtySections.addAll(s.building.keySet());
        }else{
            if(s.retaining||s.writable.isEmpty())return;
            dirtySections.addAll(s.writable);
        }
        Map<Long,int[]> next=Map.copyOf(s.building);
        if(finalPass){s.pendingDirect=next;}
        // Retained sources keep the last complete direct+GI field until the new
        // complete result is ready. Never publish a direct-only intermediate dip.
        if(!s.retaining||!finalPass||s.phase==4){s.direct=next;s.complete=next;if(finalPass)s.retaining=false;}
        s.writable.clear(); // later writes copy the published arrays
    }
    private void publishBounce(Source s){
        // Keep weak radiance in the working grid for subsequent bounces. Quantize
        // a separate snapshot so publishing can never mutate previous client data.
        Map<Long,int[]> result=new HashMap<>();
        for(var e:s.building.entrySet()){
            int[] cells=e.getValue().clone();boolean nonzero=false;
            for(int i=0;i<cells.length;i++){cells[i]=LightMath.quantizeRadiance(cells[i]);nonzero|=cells[i]!=0;}
            if(nonzero)result.put(e.getKey(),cells);
        }
        dirtySections.addAll(s.complete.keySet());dirtySections.addAll(result.keySet());
        s.complete=Map.copyOf(result);s.direct=s.pendingDirect;s.retaining=false;
    }
    private void commitBuild(ServerLevel level,Source s){
        boolean again=s.giAgain;
        if(s.grid!=null&&s.bounceLayers!=null&&giBounces>0&&GI_CACHE_LIMIT>0){
            giCache.put(s,new GiCache(s.grid,s.bounceLayers));
            while(giCache.size()>GI_CACHE_LIMIT)giCache.remove(giCache.keySet().iterator().next());
        }
        s.retaining=false;s.pendingDirect=Map.of();s.building=new HashMap<>();s.writable.clear();s.giAgain=false;releaseGrid(s);
        clearPatch(s);s.bounceLayers=null;
        if(!s.edits.isEmpty())beginPatch(s);else if(again)refreshGi(s);
        if(!s.queued&&!s.invalid&&s.edits.isEmpty()){
            s.initialReady=true;s.cachedReady=false;
            if(s.spec.emitting()){
                int coverage=PersistentLightCache.coverage(level,s.pos);
                if(coverage!=0){
                    cache(level).store(s.pos,new PersistentLightCache.Entry(s.spec,s.facing,s.extended,giBounces,shadowSamples,coverage,s.direct,s.complete));
                    diskRefreshes++;
                }
            }else cache(level).forget(s.pos);
        }
    }
    private void clearDirect(Source s){
        if(s.directWork!=null)s.directWork.cancel();s.directWork=null;
        if(s.snapshot!=null){s.snapshot=null;activeSnapshots--;}
    }
    private void releaseGrid(Source s){
        clearDirect(s);s.directSerial=false;
        if(s.giWork!=null)s.giWork.cancel();
        s.giWork=null;s.giIndices=null;s.workerFallback=false;s.transport=null;
        if(s.grid!=null){activeGrids--;s.grid=null;s.incoming=null;s.next=null;}
    }
    private void update(ServerLevel level){
        bind(level);
        receiverCache.clear();loadedCache.clear();collisionCache.clear();
        double mspt=level.getServer().getAverageTickTimeNanos()/1_000_000.0;
        LightWorkers.adapt(mspt);
        // Reserve headroom for the rest of the tick. The configured cap still applies.
        long tickBudget=Math.min(TIME_BUDGET,(long)(Math.max(3,Math.min(LightWorkers.clientPressure()?8:30,45-mspt))*1_000_000L));
        settings=GlobalLights.get(level);
        cache(level);discover(level);
        for(Source s:sources.values())restoreCache(level,s);
        if(settingsRevision!=settings.revision()){
            boolean solverChanged=giBounces!=settings.bounces()||shadowSamples!=settings.shadowSamples();
            settingsRevision=settings.revision();giBounces=settings.bounces();shadowSamples=settings.shadowSamples();
            for(Source s:sources.values()){
                LampSpec next=settings.apply(s.local);
                if(!solverChanged&&next.equals(s.spec))continue;
                s.cachedReady=false;s.spec=next;s.linearColor=next.linearColor();invalidate(s,!next.emitting());
                if(!next.emitting())cache(level).forget(s.pos);
            }
        }
        // Coalesce all mutations before any raycasting. No world access from a lighting worker.
        for(Mutation m;(m=changes.poll())!=null;)invalidatedBlocks.merge(m.pos(),m,
            (a,b)->new Mutation(a.pos(),a.discard()||b.discard(),a.fixture()&&b.fixture()));
        for(var e:invalidatedBlocks.entrySet()){
            BlockPos p=e.getKey();Mutation mutation=e.getValue();Set<Source> affected=sourceIndex.get(LightField.section(p));
            if(affected==null)continue;
            for(Source s:affected){
                int dx=p.getX()-s.pos.getX(),dy=p.getY()-s.pos.getY(),dz=p.getZ()-s.pos.getZ();
                if(Math.abs(dx)>GRID_RADIUS||Math.abs(dz)>GRID_RADIUS||dy < -RADIUS||dy>GI_ABOVE)continue;
                // Geometry edits are queued against the last committed source snapshot.
                // Never withdraw a whole lamp merely because a door changed collision shape.
                if(s.spec.emitting()){
                    s.edits.add(p);
                    // A fixture at/above the emitter is entirely above every downward
                    // direct ray. Recheck its GI material only, as in the previous fix.
                    if(!mutation.fixture()||dy<0)s.directEdits.add(p);
                }
            }
        }
        invalidatedBlocks.clear();
        for(ChunkChange change;(change=chunks.poll())!=null;){
            ChunkPos c=change.pos();
            for(Source s:sources.values())if(s.pos.getX()+GRID_RADIUS>=c.getMinBlockX()&&s.pos.getX()-GRID_RADIUS<=c.getMaxBlockX()
                &&s.pos.getZ()+GRID_RADIUS>=c.getMinBlockZ()&&s.pos.getZ()-GRID_RADIUS<=c.getMaxBlockZ()){
                    if(!change.discard()){
                        s.initialReady=false;
                        if((s.cachedCoverage&PersistentLightCache.bit(s.pos,c.x,c.z))==0)s.cachedReady=false;
                    }
                    invalidate(s,false);
                }
        }
        for(var it=sources.values().iterator();it.hasNext();){
            Source s=it.next();
            if(!level.hasChunkAt(s.pos)){index(s,false);giCache.remove(s);withdraw(s);dequeue(s);it.remove();continue;}
            BlockState state=level.getBlockState(s.pos);
            if(!state.is(IndustrialLight.PROBE.get())||ProbeLamp.tail(state)){cache(level).forget(s.pos);index(s,false);giCache.remove(s);withdraw(s);dequeue(s);it.remove();continue;}
            Direction facing=state.getValue(ProbeLamp.FACING);
            BlockPos other=s.pos.relative(facing);
            boolean extended=state.getValue(ProbeLamp.LINKED)&&level.hasChunkAt(other)&&ProbeLamp.matched(state,level.getBlockState(other));
            if(s.facing!=facing||s.extended!=extended){s.cachedReady=false;s.facing=facing;s.extended=extended;invalidate(s,s.complete.isEmpty());}
            int power=state.getValue(ProbeLamp.POWER);
            if(s.local.power()!=power){
                s.local=new LampSpec(power,s.local.color(),s.local.range(),s.local.beam());
                LampSpec next=settings.apply(s.local);
                if(!next.equals(s.spec)){s.cachedReady=false;s.spec=next;s.linearColor=next.linearColor();invalidate(s,!next.emitting());if(!next.emitting())cache(level).forget(s.pos);}
            }
            if(level.getBlockEntity(s.pos) instanceof ru.bytewizard.industriallight.ProbeLampEntity entity)entity.visual(level,s.spec);
            if(extended&&level.getBlockEntity(other) instanceof ru.bytewizard.industriallight.ProbeLampEntity tail)tail.visual(level,s.spec);
            if(s.invalid)restart(s);
            else if(s.phase==4&&!s.queued&&!s.edits.isEmpty())beginPatch(s);
        }
        int remaining=BUDGET;
        long start=System.nanoTime();
        if(pending()>0&&busySince==0)busySince=start;
        Set<Source> progressive=new LinkedHashSet<>();
        while(remaining>0&&pending()>0&&System.nanoTime()-start<tickBudget){
            Source s=poll();if(s==null)break;s.queued=false;
            if(!s.spec.emitting())continue;
            if(s.phase==1&&s.grid==null){
                s.grid=new BounceGrid(SIZE,GRID_HEIGHT,SIZE);activeGrids++;
            }
            int batch=Math.min(256,remaining);
            for(int i=0;i<batch&&s.phase<4;i++){
                step(level,s);solvedCells++;remaining--;
                if(s.phase==1&&s.grid==null)break;
                if(waitingDirect(s))break;
                if(s.phase==2&&LightWorkers.enabled()&&!s.workerFallback&&(s.giWork!=null||!LightWorkers.available()))break;
                if((i&7)==7&&System.nanoTime()-start>=tickBudget)break;
            }
            if(s.phase==0&&!s.retaining)progressive.add(s);
            if(s.phase<4)enqueue(s);
            else commitBuild(level,s);
        }
        // At most one partial snapshot per source per tick, never per ray.
        for(Source s:progressive)if(s.phase==0)publishDirect(s,false);
        solverMs=(System.nanoTime()-start)/1e6;
        publish();
        firstPublish=true;
        // Only release readiness after the complete server field is published.
        replayPlants(level);
        sync.tick(level,merged);
        if(pending()==0&&busySince!=0){lastRebuildMs=(System.nanoTime()-busySince)/1e6;busySince=0;}
    }
    private void step(ServerLevel level,Source s){
        if(s.phase==2&&LightWorkers.enabled()&&!s.workerFallback&&parallelBounce(s))return;
        if(s.localPatch){stepPatch(level,s);return;}
        if(s.phase==0){
            if(PARALLEL_DIRECT&&LightWorkers.enabled()&&!s.directSerial&&parallelDirect(level,s))return;
            solve(level,s,DIRECT_CELLS[s.cursor++]);
            if(s.cursor==DIRECT_CELLS.length)finishDirect(s);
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
            if(s.cursor==GRID_CELLS){s.phase=2;s.cursor=0;s.incoming=s.grid.direct;s.next=new int[GRID_CELLS];s.bounceLayers=new int[giBounces][];}
        }else if(s.phase==2){
            // Same bounded source volume as direct illumination. No lighting through unknown chunks.
            int dist=dx*dx+dz*dz+dy*dy;
            if(s.extended){int x=dx-s.facing.getStepX(),z=dz-s.facing.getStepZ();dist=Math.min(dist,x*x+z*z+dy*dy);}
            if(dist<=s.spec.range()*s.spec.range())s.next[n]=s.grid.gather(n,s.incoming,GI_RANGE);
            if(s.cursor==GRID_CELLS){s.bounceLayers[s.bounce]=s.next;s.phase=3;s.cursor=0;}
        }else if(s.phase==3){
            int v=s.next[n];
            if(v!=0){
                long key=LightField.section(target);int[] section=s.building.get(key);
                if(s.writable.add(key)){section=section==null?new int[4096]:section.clone();s.building.put(key,section);}
                int i=LightField.index(target);section[i]=LightMath.addRadiance(section[i],v);
            }
            if(s.cursor==GRID_CELLS){
                s.cursor=0;
                if(s.bounce+1>=giBounces&&retryPatch(s))return;
                if(!s.retaining||s.bounce+1>=giBounces){markDirectChanges(s);publishBounce(s);}
                if(++s.bounce>=giBounces)s.phase=4;
                else{s.incoming=s.next;s.next=new int[GRID_CELLS];s.phase=2;}
            }
        }
    }
    private boolean waitingDirect(Source s){
        if(s.phase!=0||s.localPatch||s.directSerial||!PARALLEL_DIRECT||!LightWorkers.enabled())return false;
        if(s.snapshot==null)return !initialDirect(s)&&activeSnapshots>=MAX_DIRECT_SNAPSHOTS;
        if(!s.snapshot.ready())return false;
        if(s.directWork==null)return !LightWorkers.availableDirect();
        if(s.directWork.failure()!=null)return false;
        return !s.directWork.done()&&(VERIFY_DIRECT||s.cursor>=s.directWork.readyPrefix());
    }
    private boolean initialDirect(Source s){return !VERIFY_DIRECT&&!s.retaining&&s.cursor<128;}
    private void finishDirect(Source s){
        clearDirect(s);
        s.cursor=0;s.phase=giBounces==0||s.building.isEmpty()?4:1;
        publishDirect(s,true);
    }
    /** Full direct builds capture on the server in small steps and compute on
     * workers. Local geometry patches retain the exact live-world ray path. */
    private boolean parallelDirect(ServerLevel level,Source s){
        if(s.snapshot==null){
            // Immediate nearby light while the larger immutable scene is captured.
            // Never replace a retained old result with this incomplete prefix.
            if(initialDirect(s)){solve(level,s,DIRECT_CELLS[s.cursor++]);return true;}
            if(activeSnapshots>=MAX_DIRECT_SNAPSHOTS)return true;
            s.snapshot=new DirectSnapshot(level,s.pos,SIZE,RADIUS+1);activeSnapshots++;
        }
        if(!s.snapshot.ready()){
            s.snapshot.capture(level,collisionCache);snapshotCells++;return true;
        }
        if(s.directWork==null){
            final DirectSnapshot snap=s.snapshot;
            final LampSpec spec=s.spec;final int color=s.linearColor,fx=s.facing.getStepX(),fz=s.facing.getStepZ();
            final boolean xAxis=s.facing.getAxis()==Direction.Axis.X,extended=s.extended;
            final int samples=DiffuseAreaLight.samples(shadowSamples);
            s.directWork=LightWorkers.submit(DIRECT_CELLS.length,true,
                i->snap.value(DIRECT_CELLS[i],spec,color,xAxis,extended,fx,fz,samples));
            if(s.directWork!=null)directWorkerJobs++;
            return true;
        }
        LightWorkers.Job job=s.directWork;
        if(job.failure()!=null){
            directFallbacks++;clearDirect(s);s.directSerial=true;
            com.mojang.logging.LogUtils.getLogger().warn("IndustrialLight direct snapshot worker failed; falling back to vanilla raycast",job.failure());
            return false;
        }
        // Optional parity test before publishing any worker result. Compare a
        // spread of points including the endpoints of the distance-ordered list.
        if(VERIFY_DIRECT&&s.cursor==0){
            if(!job.done())return true;
            int[] values=job.result();
            for(int j=0;j<64;j++){
                int i=(int)((long)(values.length-1)*j/63);
                if(values[i]!=directValue(level,s,DIRECT_CELLS[i])){
                    directFallbacks++;clearDirect(s);s.directSerial=true;
                    com.mojang.logging.LogUtils.getLogger().warn("IndustrialLight direct snapshot parity mismatch at source {}; using vanilla raycast",s.pos);
                    return false;
                }
            }
        }
        if(s.cursor<job.readyPrefix()&&(job.done()||!VERIFY_DIRECT)){
            writeDirect(s,DIRECT_CELLS[s.cursor],job.readyValue(s.cursor));s.cursor++;directWorkerCells++;
        }
        if(s.cursor==DIRECT_CELLS.length&&job.done()){
            workerMs=job.millis();finishDirect(s);
        }
        return true;
    }
    /** Snapshot references are read-only for the duration of one bounce. Each
     * slice writes its own output indices. The server never waits for a job. */
    private boolean parallelBounce(Source s){
        if(s.giWork==null){
            final BounceGrid grid=s.grid;
            if(!s.localPatch&&giBounces>1&&s.transport==null)s.transport=grid.new Transport(GI_RANGE);
            final BounceGrid.Transport transport=s.transport;
            final int[] incoming=s.incoming;
            final int[] indices=s.localPatch?s.patchAffected.stream().toArray():null;
            final int range=s.spec.range(),fx=s.facing.getStepX(),fz=s.facing.getStepZ();
            final boolean extended=s.extended;
            int count=indices==null?GRID_CELLS:indices.length;
            s.giWork=LightWorkers.submit(count,i->{
                int n=indices==null?i:indices[i];
                int dx=n%SIZE-GRID_RADIUS,dz=n/SIZE%SIZE-GRID_RADIUS,dy=n/(SIZE*SIZE)-GI_ABOVE;
                int dist=dx*dx+dz*dz+dy*dy;
                if(extended){int x=dx-fx,z=dz-fz;dist=Math.min(dist,x*x+z*z+dy*dy);}
                return dist<=range*range?(transport==null?grid.gather(n,incoming,GI_RANGE):transport.gather(n,incoming)):0;
            });
            if(s.giWork!=null){s.giIndices=indices;workerJobs++;}
            return true;
        }
        if(!s.giWork.done())return true;
        LightWorkers.Job job=s.giWork;s.giWork=null;
        if(job.failure()!=null){
            workerFailures++;s.workerFallback=true;s.giIndices=null;
            com.mojang.logging.LogUtils.getLogger().warn("IndustrialLight worker failed; using serial GI for this build",job.failure());
            return false;
        }
        int[] result=job.result(),indices=s.giIndices;s.giIndices=null;
        workerMs=job.millis();workerCells+=result.length;solvedCells+=result.length-1;
        if(!s.localPatch){
            s.next=result;s.bounceLayers[s.bounce]=result;s.cursor=0;s.phase=3;
        }else{
            localGather+=result.length;
            for(int i=0;i<result.length;i++){
                int n=indices[i],v=result[i];
                if(v!=s.next[n]){s.next[n]=v;s.patchNextChanged.set(n);s.patchChanged.set(n);}
            }
            s.bounceLayers[s.bounce]=s.next;
            if(++s.bounce<giBounces){s.incoming=s.next;s.patchIncomingChanged=s.patchNextChanged;preparePatchBounce(s);}
            else{s.phase=3;s.cursor=0;s.patchCombined=new HashMap<>(s.complete);}
        }
        return true;
    }
    private int directValue(ServerLevel level,Source s,int n){
        int dx=n%SIZE-GRID_RADIUS,dz=(n/SIZE)%SIZE-GRID_RADIUS,dy=n/(SIZE*SIZE);
        BlockPos target=s.pos.offset(dx,-dy,dz);
        if(level.isOutsideBuildHeight(target)||!loaded(level,s.pos,target))return 0;
        // A cell containing farmland or a bottom slab still contains free air above
        // its collision shape. Sample that air, not the solid center of the block.
        Receiver receiver=receiverCache.computeIfAbsent(target.asLong(),key->{
            var state=level.getBlockState(target);
            var shape=state.getCollisionShape(level,target);
            double top=shape.isEmpty()?0:shape.max(Direction.Axis.Y);
            boolean full=!shape.isEmpty()&&net.minecraft.world.level.block.Block.isShapeFullBlock(shape)
                &&!state.is(ru.bytewizard.industriallight.material.MaterialEncoding.TRANSMISSIVE);
            return new Receiver(top,full);
        });
        // The center of a full opaque receiver is blocked for every area ray.
        if(receiver.opaqueFull()){solidSkips++;return 0;}
        double y=DiffuseAreaLight.sampleHeight(dy);
        if(receiver.height()>=.5&&receiver.height()<1.0)y=(receiver.height()+1.0)*.5;
        Vec3 end=new Vec3(target.getX()+.5,target.getY()+y,target.getZ()+.5);
        int packed=segment(level,s,s.pos,end);
        if(s.extended){
            BlockPos second=s.pos.relative(s.facing);
            if(loaded(level,second,target))packed=LightMath.add(packed,segment(level,s,second,end));
        }
        return packed;
    }
    private void solve(ServerLevel level,Source s,int n){
        writeDirect(s,n,directValue(level,s,n));
    }
    private void writeDirect(Source s,int n,int packed){
        if(packed==0)return;
        BlockPos target=directTarget(s,n);
        long key=LightField.section(target);
        int[] cells=s.building.get(key);
        if(s.writable.add(key)){cells=cells==null?new int[4096]:cells.clone();s.building.put(key,cells);}
        cells[LightField.index(target)]=packed;
    }
    private static BlockPos directTarget(Source s,int n){
        return s.pos.offset(n%SIZE-GRID_RADIUS,-(n/(SIZE*SIZE)),n/SIZE%SIZE-GRID_RADIUS);
    }
    private static BlockPos gridTarget(Source s,int n){
        return s.pos.offset(n%SIZE-GRID_RADIUS,GI_ABOVE-n/(SIZE*SIZE),n/SIZE%SIZE-GRID_RADIUS);
    }
    private static int at(Map<Long,int[]> map,BlockPos p){
        int[] a=map.get(LightField.section(p));return a==null?0:a[LightField.index(p)];
    }
    private static void write(Map<Long,int[]> map,Set<Long> writable,BlockPos p,int v){
        long key=LightField.section(p);int[] a=map.get(key);
        if(writable.add(key)){a=a==null?new int[4096]:a.clone();map.put(key,a);}
        a[LightField.index(p)]=v;
    }
    private static void prune(Map<Long,int[]> map,Set<Long> touched){
        for(long key:touched){
            int[] a=map.get(key);if(a==null)continue;
            boolean nonzero=false;for(int v:a)if(v!=0){nonzero=true;break;}
            if(!nonzero)map.remove(key);
        }
    }
    private void clearPatch(Source s){
        s.localPatch=false;s.patchCells=null;s.patchGeometry=null;s.patchChanged=null;
        s.patchIncomingChanged=null;s.patchAffected=null;s.patchNextChanged=null;
        s.patchCache=null;s.patchCombined=null;s.patchWritable.clear();
        s.patchOriginalEdits=null;s.patchOriginalDirectEdits=null;
    }
    private void beginPatch(Source s){
        if(!s.spec.emitting()){s.edits.clear();s.directEdits.clear();return;}
        // Very large edits use a retained full rebuild; bound the footprint planning work.
        if(s.edits.size()>32){invalidate(s,false);restart(s);return;}
        var edits=new LinkedHashSet<>(s.edits);var rayEdits=new LinkedHashSet<>(s.directEdits);
        s.edits.clear();s.directEdits.clear();
        resetBuild(s);s.retaining=true;s.localPatch=true;s.building=new HashMap<>(s.direct);
        s.patchOriginalEdits=edits;s.patchOriginalDirectEdits=rayEdits;
        s.patchCache=giCache.get(s);s.patchGeometry=new BitSet(GRID_CELLS);
        s.patchChanged=new BitSet(GRID_CELLS);s.patchIncomingChanged=new BitSet(GRID_CELLS);
        int[] work=new int[DIRECT_CELLS.length];int count=0;
        for(BlockPos p:edits){
            int x=p.getX()-s.pos.getX()+GRID_RADIUS,y=s.pos.getY()-p.getY()+GI_ABOVE,z=p.getZ()-s.pos.getZ()+GRID_RADIUS;
            if(x>=0&&x<SIZE&&y>=0&&y<GRID_HEIGHT&&z>=0&&z<SIZE)s.patchGeometry.set((y*SIZE+z)*SIZE+x);
        }
        // A changed voxel can affect rays that traverse it, not just its own cell.
        // Include previously blocked rays as well, so opening a door restores light.
        for(int n:DIRECT_CELLS){
            int x=n%SIZE-GRID_RADIUS,y=-(n/(SIZE*SIZE)),z=n/SIZE%SIZE-GRID_RADIUS;
            for(BlockPos p:rayEdits){
                int bx=p.getX()-s.pos.getX(),by=p.getY()-s.pos.getY(),bz=p.getZ()-s.pos.getZ();
                if(LocalLightEdits.touches(x,y,z,0,0,bx,by,bz)
                    ||(s.extended&&LocalLightEdits.touches(x,y,z,s.facing.getStepX(),s.facing.getStepZ(),bx,by,bz))){
                    work[count++]=n;break;
                }
            }
        }
        s.patchCells=Arrays.copyOf(work,count);localJobs++;enqueue(s);
    }
    private void preparePatchBounce(Source s){
        BitSet dependencies=(BitSet)s.patchIncomingChanged.clone();dependencies.or(s.patchGeometry);
        s.patchAffected=LocalLightEdits.expand(dependencies,SIZE,GRID_HEIGHT,GI_RANGE);
        s.patchNextChanged=new BitSet(GRID_CELLS);
        s.next=s.bounceLayers[s.bounce].clone();
        s.cursor=0;s.phase=2;
    }
    /** If a second door transition arrived mid-job, do not publish the stale
     * intermediate result. Rebase both sets of edits on the old committed cache. */
    private boolean retryPatch(Source s){
        if(s.patchOriginalEdits==null||s.edits.isEmpty())return false;
        s.edits.addAll(s.patchOriginalEdits);s.directEdits.addAll(s.patchOriginalDirectEdits);
        s.bounceLayers=null;s.phase=4;return true;
    }
    private void markDirectChanges(Source s){
        for(var e:s.direct.entrySet())if(e.getValue()!=s.pendingDirect.get(e.getKey()))dirtySections.add(e.getKey());
        for(var e:s.pendingDirect.entrySet())if(e.getValue()!=s.direct.get(e.getKey()))dirtySections.add(e.getKey());
    }
    private void finishPatch(Source s){
        if(retryPatch(s))return;
        prune(s.patchCombined,s.patchWritable);
        markDirectChanges(s);dirtySections.addAll(s.patchWritable);
        // Direct cells and their combined direct+indirect result commit in one
        // server-thread transaction. No reader sees a cleared intermediate map.
        s.direct=s.pendingDirect;s.complete=Map.copyOf(s.patchCombined);
        s.phase=4;s.retaining=false;
    }
    private void stepPatch(ServerLevel level,Source s){
        if(s.phase==0){
            if(s.cursor<s.patchCells.length){
                int n=s.patchCells[s.cursor++];BlockPos p=directTarget(s,n);
                int old=at(s.building,p),v=directValue(level,s,n);localRays++;
                if(old!=v){write(s.building,s.writable,p,v);int gridIndex=n+GI_ABOVE*SIZE*SIZE;s.patchChanged.set(gridIndex);s.patchIncomingChanged.set(gridIndex);}
                if(s.cursor<s.patchCells.length)return;
            }
            prune(s.building,s.writable);
            s.pendingDirect=Map.copyOf(s.building);
            // The old complete field stays live while the replacement is built.
            if(giBounces==0){
                if(retryPatch(s))return;
                dirtySections.addAll(s.writable);s.direct=s.pendingDirect;s.complete=s.direct;
                s.phase=4;s.retaining=false;return;
            }
            s.writable.clear();s.cursor=0;s.phase=1;
            if(s.patchCache==null||s.patchCache.layers().length!=giBounces){
                // Cache eviction: full GI only for this source, still no blackout.
                s.localPatch=false;s.patchCache=null;
            }
            return;
        }
        if(s.phase==1){
            GiCache cache=s.patchCache;
            System.arraycopy(cache.grid().material,0,s.grid.material,0,GRID_CELLS);
            System.arraycopy(cache.grid().direct,0,s.grid.direct,0,GRID_CELLS);
            s.bounceLayers=cache.layers().clone();
            for(int n=s.patchGeometry.nextSetBit(0);n>=0;n=s.patchGeometry.nextSetBit(n+1)){
                BlockPos p=gridTarget(s,n);
                int m=ru.bytewizard.industriallight.material.MaterialEncoding.UNKNOWN;
                if(!level.isOutsideBuildHeight(p)&&level.hasChunkAt(p))
                    m=ru.bytewizard.industriallight.material.MaterialEncoding.encode(level,p,level.getBlockState(p));
                s.grid.material[n]=m;
            }
            for(int n=s.patchIncomingChanged.nextSetBit(0);n>=0;n=s.patchIncomingChanged.nextSetBit(n+1))
                s.grid.direct[n]=at(s.pendingDirect,gridTarget(s,n));
            s.incoming=s.grid.direct;preparePatchBounce(s);return;
        }
        if(s.phase==2){
            int n=s.patchAffected.nextSetBit(s.cursor);
            if(n>=0){
                s.cursor=n+1;
                int dx=n%SIZE-GRID_RADIUS,dz=n/SIZE%SIZE-GRID_RADIUS,dy=n/(SIZE*SIZE)-GI_ABOVE;
                int dist=dx*dx+dz*dz+dy*dy;
                if(s.extended){int x=dx-s.facing.getStepX(),z=dz-s.facing.getStepZ();dist=Math.min(dist,x*x+z*z+dy*dy);}
                int v=dist<=s.spec.range()*s.spec.range()?s.grid.gather(n,s.incoming,GI_RANGE):0;localGather++;
                if(v!=s.next[n]){s.next[n]=v;s.patchNextChanged.set(n);s.patchChanged.set(n);}
                return;
            }
            s.bounceLayers[s.bounce]=s.next;
            if(++s.bounce<giBounces){s.incoming=s.next;s.patchIncomingChanged=s.patchNextChanged;preparePatchBounce(s);}
            else{s.phase=3;s.cursor=0;s.patchCombined=new HashMap<>(s.complete);}
            return;
        }
        int n=s.patchChanged.nextSetBit(s.cursor);
        if(n<0){finishPatch(s);return;}
        s.cursor=n+1;
        int v=s.grid.direct[n];
        for(int[] layer:s.bounceLayers)v=LightMath.addRadiance(v,layer[n]);
        v=LightMath.quantizeRadiance(v);BlockPos p=gridTarget(s,n);
        if(v!=at(s.complete,p))write(s.patchCombined,s.patchWritable,p,v);
    }
    private int segment(ServerLevel level,Source s,BlockPos pos,Vec3 end){
        boolean xAxis=s.facing.getAxis()==Direction.Axis.X;
        double r=0,g=0,b=0;
        int count=DiffuseAreaLight.samples(shadowSamples);
        for(int i=0;i<count;i++){
            double along=DiffuseAreaLight.along(i,count),across=DiffuseAreaLight.across(i,count);
            Vec3 start=Vec3.atBottomCenterOf(pos).add(xAxis?along:across,FixtureOptics.ORIGIN,xAxis?across:along);
            double intensity=DiffuseAreaLight.intensity(end.x-start.x,start.y-end.y,end.z-start.z,s.spec.power(),s.spec.range(),s.spec.beam());
            int sample=LightMath.pack(intensity,s.linearColor);
            if(sample==0)continue;
            int value=RayTransmission.trace(level,start,end,sample);
            double weight=DiffuseAreaLight.weight(i,count);
            r+=((value>>>16)&255)*weight;g+=((value>>>8)&255)*weight;b+=(value&255)*weight;
        }
        return LightMath.packRgb(r/255.0,g/255.0,b/255.0);
    }
    private boolean loaded(ServerLevel level,BlockPos a,BlockPos b){
        int x0=Math.min(a.getX(),b.getX())>>4,x1=Math.max(a.getX(),b.getX())>>4;
        int z0=Math.min(a.getZ(),b.getZ())>>4,z1=Math.max(a.getZ(),b.getZ())>>4;
        for(int x=x0;x<=x1;x++)for(int z=z0;z<=z1;z++){
            long key=ChunkPos.asLong(x,z);Boolean available=loadedCache.get(key);
            if(available==null){available=level.hasChunk(x,z);loadedCache.put(key,available);}
            if(!available)return false;
        }
        return true;
    }
    private void publish(){
        if(dirtySections.isEmpty())return;
        for(long section:dirtySections){
            // Sum all source channels before the single normalization step. Sequential
            // channel clipping turns an entire row of purple lamps into white light.
            List<int[]> directInputs=new ArrayList<>(),combinedInputs=new ArrayList<>();
            for(Source s:sourceIndex.getOrDefault(section,Set.of())){
                int[] direct=s.direct.get(section);if(direct!=null)directInputs.add(direct);
                int[] data=s.complete.get(section);if(data!=null)combinedInputs.add(data);
            }
            int[] out=LightMath.combineSections(combinedInputs),directOut=LightMath.combineSections(directInputs);
            if(directOut==null)directMerged.remove(section);else if(!Arrays.equals(directMerged.get(section),directOut))directMerged.put(section,directOut);
            if(out==null)merged.remove(section);else if(!Arrays.equals(merged.get(section),out))merged.put(section,out);
        }
        dirtySections.clear();field.publish(merged);
    }
}

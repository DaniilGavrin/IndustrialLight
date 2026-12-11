package ru.bytewizard.industriallight.light;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;

/** Derived, versioned per-dimension cache. Only complete published source fields
 * are retained. The immutable section arrays can be shared with the solver.
 * Minecraft's SavedData lifecycle writes the compressed NBT on world save/stop.
 * Never a substitute for source discovery or a fresh geometry calculation. */
final class PersistentLightCache extends SavedData {
    static final int VERSION=1;
    private static final long LIMIT=Math.max(0,Math.min(512,Integer.getInteger("industriallight.diskCacheMiB",64)))*1048576L;
    private static final int MAX_ENTRIES=8192,MAX_SECTIONS=64,R=WorldLights.RADIUS+1;
    // Initialize world-storage/data-fixer integration only when a live level
    // requests it. Pure NBT roundtrip checks do not need the game bootstrap.
    private static final class Storage {
        static final Factory<PersistentLightCache> FACTORY=new Factory<>(PersistentLightCache::new,PersistentLightCache::load,DataFixTypes.SAVED_DATA_COMMAND_STORAGE);
    }
    record Entry(LampSpec spec,Direction facing,boolean extended,int bounces,int shadows,int coverage,Map<Long,int[]> direct,Map<Long,int[]> combined){
        long bytes(){return 128L+16448L*(direct.size()+combined.size());}
        boolean matches(LampSpec spec,Direction facing,boolean extended,int bounces,int shadows){
            return this.spec.equals(spec)&&this.facing==facing&&this.extended==extended&&this.bounces==bounces&&this.shadows==shadows;
        }
    }
    private final Map<Long,Entry> entries=new LinkedHashMap<>(16,.75f,true);
    private long bytes;
    static PersistentLightCache get(ServerLevel level){
        return level.getDataStorage().computeIfAbsent(Storage.FACTORY,"industriallight_field_cache");
    }
    Entry find(BlockPos pos){return entries.get(pos.asLong());}
    int size(){return entries.size();}
    long bytes(){return bytes;}
    void forget(BlockPos pos){
        Entry old=entries.remove(pos.asLong());if(old!=null){bytes-=old.bytes();setDirty();}
    }
    void store(BlockPos pos,Entry e){
        forget(pos);
        if(LIMIT==0||e.bytes()>LIMIT||e.direct().size()>MAX_SECTIONS||e.combined().size()>MAX_SECTIONS)return;
        insert(pos.asLong(),e);setDirty();
    }
    private void insert(long pos,Entry e){
        Entry old=entries.put(pos,e);if(old!=null)bytes-=old.bytes();bytes+=e.bytes();
        while(bytes>LIMIT||entries.size()>MAX_ENTRIES){
            var it=entries.entrySet().iterator();bytes-=it.next().getValue().bytes();it.remove();
        }
    }
    /** Relative chunk mask (maximum 4x4) for the source's bounded field. */
    static int bit(BlockPos source,int cx,int cz){
        int x=cx-((source.getX()-R)>>4),z=cz-((source.getZ()-R)>>4);
        return x<0||x>=4||z<0||z>=4?0:1<<(z*4+x);
    }
    static int coverage(ServerLevel level,BlockPos p){
        int mask=0;
        for(int x=(p.getX()-R)>>4;x<=(p.getX()+R)>>4;x++)
            for(int z=(p.getZ()-R)>>4;z<=(p.getZ()+R)>>4;z++)
                if(level.hasChunk(x,z))mask|=bit(p,x,z);
        return mask;
    }
    static PersistentLightCache load(CompoundTag tag,HolderLookup.Provider lookup){
        var cache=new PersistentLightCache();
        if(tag.getInt("Version")!=VERSION||LIMIT==0)return cache;
        ListTag list=tag.getList("Sources",Tag.TAG_COMPOUND);
        if(list.size()>MAX_ENTRIES)return cache;
        for(int i=0;i<list.size();i++){
            CompoundTag n=list.getCompound(i);
            try{
                if(!n.contains("Pos",Tag.TAG_LONG))continue;
                BlockPos pos=BlockPos.of(n.getLong("Pos"));
                int power=n.getInt("Power"),color=n.getInt("Color"),range=n.getInt("Range"),beam=n.getInt("Beam");
                int bounces=n.getInt("Bounces"),shadows=n.getInt("Shadows"),coverage=n.getInt("Coverage");
                if(power<1||power>15||color<=0||color>0xffffff||range<4||range>16||beam<30||beam>170
                    ||bounces<0||bounces>4||(shadows!=1&&shadows!=5)||(coverage&~0xffff)!=0||coverage==0)continue;
                Direction facing=Direction.byName(n.getString("Facing"));
                if(facing==null||!facing.getAxis().isHorizontal())continue;
                Map<Long,int[]> direct=readSections(n,"Direct",pos,coverage),combined=readSections(n,"Combined",pos,coverage);
                Entry e=new Entry(new LampSpec(power,color,range,beam),facing,n.getBoolean("Extended"),bounces,shadows,coverage,direct,combined);
                if(e.bytes()<=LIMIT)cache.insert(pos.asLong(),e);
            }catch(RuntimeException invalid){
                // One malformed source is a cache miss, not a world-load failure.
            }
        }
        return cache;
    }
    private static Map<Long,int[]> readSections(CompoundTag tag,String name,BlockPos pos,int coverage){
        if(!(tag.get(name) instanceof ListTag list)||(!list.isEmpty()&&list.getElementType()!=Tag.TAG_COMPOUND))throw new IllegalArgumentException("invalid section list");
        if(list.size()>MAX_SECTIONS)throw new IllegalArgumentException("section count");
        Map<Long,int[]> map=new HashMap<>();
        for(int i=0;i<list.size();i++){
            CompoundTag n=list.getCompound(i);
            if(!n.contains("Key",Tag.TAG_LONG)||!n.contains("Cells",Tag.TAG_INT_ARRAY))throw new IllegalArgumentException("section data");
            long key=n.getLong("Key");int x=SectionPos.x(key),y=SectionPos.y(key),z=SectionPos.z(key);
            if(x<((pos.getX()-R)>>4)||x>((pos.getX()+R)>>4)||z<((pos.getZ()-R)>>4)||z>((pos.getZ()+R)>>4)
                ||y<((pos.getY()-WorldLights.RADIUS)>>4)||y>((pos.getY()+6)>>4)
                ||(coverage&bit(pos,x,z))==0)throw new IllegalArgumentException("section bounds");
            int[] cells=n.getIntArray("Cells");
            if(cells.length!=4096||map.containsKey(key))throw new IllegalArgumentException("section length/duplicate");
            for(int v:cells)if((v>>>24)>15)throw new IllegalArgumentException("light range");
            map.put(key,cells);
        }
        return Map.copyOf(map);
    }
    private static ListTag writeSections(Map<Long,int[]> map){
        ListTag list=new ListTag();
        for(var e:map.entrySet()){
            CompoundTag n=new CompoundTag();n.putLong("Key",e.getKey());n.putIntArray("Cells",e.getValue());list.add(n);
        }
        return list;
    }
    @Override public CompoundTag save(CompoundTag tag,HolderLookup.Provider lookup){
        tag.putInt("Version",VERSION);ListTag list=new ListTag();
        for(var item:entries.entrySet()){
            Entry e=item.getValue();CompoundTag n=new CompoundTag();n.putLong("Pos",item.getKey());
            n.putInt("Power",e.spec().power());n.putInt("Color",e.spec().color());n.putInt("Range",e.spec().range());n.putInt("Beam",e.spec().beam());
            n.putString("Facing",e.facing().getName());n.putBoolean("Extended",e.extended());
            n.putInt("Bounces",e.bounces());n.putInt("Shadows",e.shadows());n.putInt("Coverage",e.coverage());
            n.put("Direct",writeSections(e.direct()));n.put("Combined",writeSections(e.combined()));list.add(n);
        }
        tag.put("Sources",list);return tag;
    }
}

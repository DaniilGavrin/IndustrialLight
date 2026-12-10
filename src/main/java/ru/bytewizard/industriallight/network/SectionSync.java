package ru.bytewizard.industriallight.network;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import java.util.*;

/** Server-owned per-player differential stream. The source arrays never mutate. */
public final class SectionSync {
    private static final int RADIUS=5, MAX_UPDATES=24;
    private static final class State {
        final ServerPlayer player;
        final Map<Long,int[]> sent=new HashMap<>();
        State(ServerPlayer p){player=p;}
    }
    private final Map<UUID,State> players=new HashMap<>();
    private long sentSections,removedSections,rawCellBytes,encodedCellBytes;
    public void forget(UUID id){players.remove(id);}
    public String stats(){return "sync sent="+sentSections+", removed="+removedSections+", cell bytes="+encodedCellBytes+"/"+rawCellBytes;}
    private void count(int[] data){
        sentSections++;rawCellBytes+=SectionRuns.SIZE*4L;
        int runs=SectionRuns.runs(data);
        if(SectionRuns.useRle(runs)){
            int[] pairs=SectionRuns.encode(data);long bytes=runs<128?1:2;
            for(int i=0;i<pairs.length;i+=2)bytes+=4+(pairs[i]<128?1:2);
            encodedCellBytes+=bytes+1;
        }else encodedCellBytes+=SectionRuns.SIZE*4L+1;
    }
    private static boolean near(ServerPlayer p,long k){
        return Math.abs(SectionPos.x(k)-(p.getBlockX()>>4))<=RADIUS
            &&Math.abs(SectionPos.z(k)-(p.getBlockZ()>>4))<=RADIUS
            &&Math.abs(SectionPos.y(k)-(p.getBlockY()>>4))<=RADIUS;
    }
    public void tick(ServerLevel level,Map<Long,int[]> sections){
        if(level.getGameTime()%2!=0)return;
        Set<UUID> active=new HashSet<>();
        var dim=level.dimension().location();
        for(ServerPlayer p:level.players()){
            active.add(p.getUUID());
            State s=players.get(p.getUUID());
            if(s==null||s.player!=p){
                s=new State(p);players.put(p.getUUID(),s);
                PacketDistributor.sendToPlayer(p,new SectionPacket(dim,0,null,true));
            }
            int budget=MAX_UPDATES;
            for(var it=s.sent.entrySet().iterator();it.hasNext()&&budget>0;){
                var e=it.next();
                if(!near(p,e.getKey())||!sections.containsKey(e.getKey())){
                    PacketDistributor.sendToPlayer(p,new SectionPacket(dim,e.getKey(),null,false));it.remove();removedSections++;budget--;
                }
            }
            if(budget==0)continue;
            List<Long> pending=new ArrayList<>();
            for(var e:sections.entrySet())if(near(p,e.getKey())&&s.sent.get(e.getKey())!=e.getValue())pending.add(e.getKey());
            pending.sort(Comparator.comparingLong(k->{
                long x=SectionPos.x(k)-(p.getBlockX()>>4),y=SectionPos.y(k)-(p.getBlockY()>>4),z=SectionPos.z(k)-(p.getBlockZ()>>4);
                return x*x+y*y+z*z;
            }));
            for(long k:pending){
                if(budget--<=0)break;
                int[] data=sections.get(k);PacketDistributor.sendToPlayer(p,new SectionPacket(dim,k,data,false));s.sent.put(k,data);count(data);
            }
        }
        players.keySet().retainAll(active);
    }
}

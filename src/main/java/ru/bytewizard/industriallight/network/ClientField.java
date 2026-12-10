package ru.bytewizard.industriallight.network;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import ru.bytewizard.industriallight.light.*;
import java.util.*;

/** Common code intentionally contains no Minecraft client classes. */
public final class ClientField {
    private static Level level;
    private static LightField field;
    private static final Map<Long,int[]> sections=new HashMap<>();
    private static final Set<Long> dirty=new LinkedHashSet<>();
    private ClientField(){}
    public static void use(Level next){
        if(level==next)return;
        if(level!=null&&field!=null)field.publish(Map.of());
        level=next;sections.clear();dirty.clear();field=new LightField();
        if(next!=null){
            var engine=next.getLightEngine();
            if((Object)engine instanceof FieldAccess a)a.industriallight$bind(field);
            if(engine.getLayerListener(LightLayer.BLOCK) instanceof FieldAccess a)a.industriallight$bind(field);
        }
    }
    public static void accept(Player p,SectionPacket packet){
        if(p==null||!p.level().isClientSide||!p.level().dimension().location().equals(packet.dimension()))return;
        use(p.level());
        if(packet.reset()){dirty.addAll(sections.keySet());sections.clear();}
        else {
            if(packet.cells()==null)sections.remove(packet.section());
            else sections.put(packet.section(),packet.cells());
            dirty.add(packet.section());
        }
        field.publish(sections);
    }
    /** Render-thread snapshot; section arrays are immutable by contract. */
    public static Map<Long,int[]> snapshot(){return field==null?Map.of():field.snapshot();}
    public static int size(){return sections.size();}
    public static List<Long> takeDirty(int max){
        List<Long> out=new ArrayList<>();
        for(var it=dirty.iterator();it.hasNext()&&out.size()<max;){out.add(it.next());it.remove();}
        return out;
    }
}

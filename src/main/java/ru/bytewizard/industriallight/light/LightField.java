package ru.bytewizard.industriallight.light;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import java.util.Map;

/** Immutable section arrays are published together. Readers may be lighting or render workers. */
public final class LightField {
    private volatile Map<Long,int[]> sections=Map.of();
    private final boolean renderLayers;
    public LightField(){this(false);}
    public LightField(boolean renderLayers){this.renderLayers=renderLayers;}
    public boolean renderLayers(){return renderLayers;}
    public static long section(BlockPos p){return SectionPos.asLong(p.getX()>>4,p.getY()>>4,p.getZ()>>4);}
    public static int index(BlockPos p){return ((p.getY()&15)<<8)|((p.getZ()&15)<<4)|(p.getX()&15);}
    public int sample(BlockPos p){
        int[] values=sections.get(section(p));return values==null?0:values[index(p)];
    }
    public int level(BlockPos p){return LightMath.level(sample(p));}
    /** Immutable map; arrays remain read-only by ownership contract. */
    public Map<Long,int[]> snapshot(){return sections;}
    public int sections(){return sections.size();}
    /** Ownership of arrays transfers here. Callers must never modify published arrays. */
    public void publish(Map<Long,int[]> next){sections=Map.copyOf(next);}
}

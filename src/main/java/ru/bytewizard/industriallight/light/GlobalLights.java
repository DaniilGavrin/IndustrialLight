package ru.bytewizard.industriallight.light;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;

/** Server-wide override stored in overworld saved data. Individual settings remain intact. */
public final class GlobalLights extends SavedData {
    private static final Factory<GlobalLights> FACTORY=new Factory<>(GlobalLights::new,GlobalLights::load,DataFixTypes.SAVED_DATA_COMMAND_STORAGE);
    private int power=-1,color=-1,range=-1,beam=-1;
    private int bounces=Math.max(0,Math.min(4,Integer.getInteger("industriallight.bounces",1)));
    private int shadowSamples=1;
    private long revision;
    public static GlobalLights get(ServerLevel level){
        return level.getServer().overworld().getDataStorage().computeIfAbsent(FACTORY,"industriallight_globals");
    }
    private static GlobalLights load(CompoundTag tag,HolderLookup.Provider lookup){
        var g=new GlobalLights();
        g.power=read(tag,"Power",-1,0,15);g.color=read(tag,"Color",-1,0,0xffffff);
        g.range=read(tag,"Range",-1,4,16);g.beam=read(tag,"Beam",-1,30,170);
        g.bounces=read(tag,"Bounces",g.bounces,0,4);if(g.bounces<0)g.bounces=1;
        g.shadowSamples=tag.getInt("ShadowSamples")==5?5:1;
        return g;
    }
    private static int read(CompoundTag tag,String key,int fallback,int lo,int hi){
        if(!tag.contains(key))return fallback;
        int v=tag.getInt(key);return v==-1?-1:Math.max(lo,Math.min(hi,v));
    }
    @Override public CompoundTag save(CompoundTag tag,HolderLookup.Provider lookup){
        tag.putInt("Power",power);tag.putInt("Color",color);tag.putInt("Range",range);tag.putInt("Beam",beam);
        tag.putInt("Bounces",bounces);tag.putInt("ShadowSamples",shadowSamples);return tag;
    }
    public LampSpec apply(LampSpec local){
        if(power<0&&color<0&&range<0&&beam<0)return local;
        return new LampSpec(power<0?local.power():power,color<0?local.color():color,range<0?local.range():range,beam<0?local.beam():beam);
    }
    public int bounces(){return bounces;}
    public int shadowSamples(){return shadowSamples;}
    public long revision(){return revision;}
    public void set(String key,int v){
        int previous=switch(key){
            case "power"->power;case "color"->color;case "range"->range;case "beam"->beam;
            case "bounces"->bounces;case "shadows"->shadowSamples;
            default->throw new IllegalArgumentException(key);
        };
        if(key.equals("shadows"))v=v==5?5:1;
        if(previous==v)return;
        switch(key){
            case "power"->power=v;case "color"->color=v;case "range"->range=v;case "beam"->beam=v;
            case "bounces"->bounces=v;case "shadows"->shadowSamples=v;
            default->throw new IllegalArgumentException(key);
        }
        revision++;setDirty();
    }
    public void reset(){
        if(power==-1&&color==-1&&range==-1&&beam==-1&&bounces==1&&shadowSamples==1)return;
        power=color=range=beam=-1;bounces=1;shadowSamples=1;revision++;setDirty();
    }
    public String status(){return "Global override: power="+value(power)+", color="+(color<0?"local":String.format("#%06X",color))+
        ", range="+value(range)+", beam="+value(beam)+", GI bounces="+bounces+", shadow samples="+shadowSamples;}
    private static String value(int v){return v<0?"local":Integer.toString(v);}
}

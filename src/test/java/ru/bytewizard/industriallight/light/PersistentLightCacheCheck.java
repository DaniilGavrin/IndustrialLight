package ru.bytewizard.industriallight.light;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.SharedConstants;

/** Native NBT and coordinate checks only. This JavaExec does not launch FML,
 * so registry/bootstrap initialization must remain outside this test. */
public final class PersistentLightCacheCheck {
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[] args){
        SharedConstants.tryDetectVersion();
        // No blocks, registries, world or data storage are needed for this codec.
        var pos=new BlockPos(-17,-31,47);
        int coverage=PersistentLightCache.bit(pos,pos.getX()>>4,pos.getZ()>>4);
        check(coverage!=0,"negative chunk coordinate mask");
        check(PersistentLightCache.bit(pos,1000,1000)==0,"out-of-range coverage");
        var spec=new LampSpec(15,0xaa55ff,16,170);
        long section=LightField.section(pos);int[] direct=new int[4096],combined=new int[4096];
        direct[123]=LightMath.pack(.55,spec.linearColor());combined[123]=LightMath.pack(.75,spec.linearColor());
        var entry=new PersistentLightCache.Entry(spec,Direction.WEST,true,4,5,coverage,Map.of(section,direct),Map.of(section,combined));
        var original=PersistentLightCache.load(new CompoundTag(),null);
        original.store(pos,entry);
        CompoundTag tag=original.save(new CompoundTag(),null);
        var restored=PersistentLightCache.load(tag,null);
        var saved=restored.find(pos);
        check(saved!=null,"missing saved source");
        check(saved.matches(spec,Direction.WEST,true,4,5),"matching source");
        check(!saved.matches(new LampSpec(0,0xaa55ff,16,170),Direction.WEST,true,4,5),"off source matched");
        check(!saved.matches(spec,Direction.EAST,true,4,5),"wrong orientation");
        check(!saved.matches(spec,Direction.WEST,false,4,5),"missing tail");
        check(!saved.matches(spec,Direction.WEST,true,3,5),"wrong bounce setting");
        check(Arrays.equals(direct,saved.direct().get(section))&&Arrays.equals(combined,saved.combined().get(section)),"field roundtrip");
        check(saved.coverage()==coverage,"coverage roundtrip");
        CompoundTag wrongVersion=tag.copy();wrongVersion.putInt("Version",999);
        check(PersistentLightCache.load(wrongVersion,null).size()==0,"version mismatch");
        CompoundTag corrupted=tag.copy();
        corrupted.getList("Sources",Tag.TAG_COMPOUND).getCompound(0).getList("Direct",Tag.TAG_COMPOUND).getCompound(0).putIntArray("Cells",new int[7]);
        check(PersistentLightCache.load(corrupted,null).size()==0,"corrupt section accepted");
        CompoundTag invalidLight=tag.copy();int[] invalid=new int[4096];invalid[42]=0x10000000;
        invalidLight.getList("Sources",Tag.TAG_COMPOUND).getCompound(0).getList("Combined",Tag.TAG_COMPOUND).getCompound(0).putIntArray("Cells",invalid);
        check(PersistentLightCache.load(invalidLight,null).size()==0,"invalid gameplay level accepted");
        restored.forget(pos);check(restored.size()==0,"removed source persisted");
        check(PersistentLightCache.load(restored.save(new CompoundTag(),null),null).size()==0,"removed source restored");
        System.out.println("PASS: persistent source NBT roundtrip, settings/partner validation, corruption and removal");
    }
}

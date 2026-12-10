package ru.bytewizard.industriallight.material;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/** High byte: bits 0..1 kind, bit 2 metallic, bits 3..7 roughness. RGB: approximate sRGB albedo. */
public final class MaterialEncoding {
    public static final int UNKNOWN=0x02000000;
    public static final TagKey<Block> METALLIC=tag("metallic");
    public static final TagKey<Block> SMOOTH=tag("smooth");
    public static final TagKey<Block> TRANSMISSIVE=tag("transmissive");
    private static TagKey<Block> tag(String name){return TagKey.create(Registries.BLOCK,ResourceLocation.fromNamespaceAndPath("industriallight",name));}
    private MaterialEncoding(){}
    public static int transmission(BlockGetter level,BlockPos pos,BlockState state){
        int rgb=state.getMapColor(level,pos).col&0xffffff;
        return 0x03000000|(rgb==0?0xffffff:rgb);
    }
    public static int encode(BlockGetter level,BlockPos pos,BlockState state){
        if(state.is(ru.bytewizard.industriallight.IndustrialLight.PROBE.get())&&state.getValue(ru.bytewizard.industriallight.ProbeLamp.POWER)>0)return 0x01ffffff;
        if(state.is(TRANSMISSIVE))return transmission(level,pos,state);
        if(state.isAir()||state.getCollisionShape(level,pos).isEmpty())return 0;
        int rgb=state.getMapColor(level,pos).col&0xffffff;
        if(rgb==0)rgb=0x808080;
        boolean metal=state.is(METALLIC);
        int roughness=metal?9:state.is(SMOOTH)?13:25;
        return ((1|(metal?4:0)|(roughness<<3))<<24)|rgb;
    }
}

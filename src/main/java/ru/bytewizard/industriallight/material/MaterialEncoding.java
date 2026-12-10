package ru.bytewizard.industriallight.material;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/** High byte: 0 free, 1 obstacle, 2 unknown. RGB: approximate sRGB albedo, not a PBR texture. */
public final class MaterialEncoding {
    public static final int UNKNOWN=0x02000000;
    private MaterialEncoding(){}
    public static int encode(BlockGetter level,BlockPos pos,BlockState state){
        if(state.isAir()||state.getCollisionShape(level,pos).isEmpty())return 0;
        int rgb=state.getMapColor(level,pos).col&0xffffff;
        if(rgb==0)rgb=0x808080;
        return 0x01000000|rgb;
    }
}

package ru.bytewizard.industriallight.light;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import ru.bytewizard.industriallight.material.MaterialEncoding;

/** Exact collision ray segments with bounded per-cell transmission; no chunk loading requested.
 * Caller verifies the entire segment's chunks are loaded. Refraction is not simulated.
 */
final class RayTransmission {
    private RayTransmission(){}
    static int trace(ServerLevel level,Vec3 origin,Vec3 end,int packed){
        Vec3 delta=end.subtract(origin),start=origin;
        double t=0;
        for(int i=0;i<32&&packed!=0;i++){
            var hit=level.clip(new ClipContext(start,end,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,CollisionContext.empty()));
            if(hit.getType()==HitResult.Type.MISS)return packed;
            var pos=hit.getBlockPos();
            if(!level.hasChunkAt(pos))return 0;
            var state=level.getBlockState(pos);
            if(!state.is(MaterialEncoding.TRANSMISSIVE))return 0;
            packed=LightMath.filter(packed,MaterialEncoding.transmission(level,pos,state));
            double exit=LightMath.exitCell(origin.x,origin.y,origin.z,delta.x,delta.y,delta.z,pos.getX(),pos.getY(),pos.getZ());
            if(!Double.isFinite(exit)||exit>=1.0)return packed;
            if(exit+1e-7<=t)return 0;
            t=exit+1e-7;
            start=origin.add(delta.scale(t));
        }
        return 0;
    }
}

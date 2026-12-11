package ru.bytewizard.industriallight.light;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import ru.bytewizard.industriallight.material.MaterialEncoding;
import java.util.List;
import java.util.Map;

/** Server-thread capture of collision geometry. After capture, the worker sees
 * only immutable AABBs and scalar values, not BlockStates, chunks or the level.
 * Uses the vanilla pure voxel traversal routine and collision AABB clip, not
 * Level.clip (which can query live world data). */
final class DirectSnapshot {
    record Cell(List<AABB> boxes,double top,int filter,boolean fullOpaque,boolean unknown){}
    private static final Cell UNKNOWN=new Cell(List.of(),0,0,false,true);
    private static final Cell AIR=new Cell(List.of(),0,0,false,false);
    private static final Cell SOLID=new Cell(List.of(new AABB(0,0,0,1,1,1)),1,0,true,false);
    private final int sx,sy,sz,width,height,radius;
    private final int minX,minY,minZ,minChunkX,minChunkZ,chunkWidth,chunkDepth;
    private final boolean[] loaded;
    private final Cell[] cells;
    private int captured;
    DirectSnapshot(ServerLevel level,BlockPos origin,int width,int height){
        sx=origin.getX();sy=origin.getY();sz=origin.getZ();this.width=width;this.height=height;radius=width/2;
        minX=sx-radius;minY=sy-height+1;minZ=sz-radius;
        minChunkX=minX>>4;minChunkZ=minZ>>4;
        chunkWidth=((minX+width-1)>>4)-minChunkX+1;
        chunkDepth=((minZ+width-1)>>4)-minChunkZ+1;
        loaded=new boolean[chunkWidth*chunkDepth];
        for(int z=0;z<chunkDepth;z++)for(int x=0;x<chunkWidth;x++)loaded[z*chunkWidth+x]=level.hasChunk(minChunkX+x,minChunkZ+z);
        cells=new Cell[width*width*height];
    }
    boolean ready(){return captured==cells.length;}
    void capture(ServerLevel level,Map<Long,Cell> shared){
        if(ready())return;
        int n=captured++,x=minX+n%width,z=minZ+n/width%width,y=minY+n/(width*width);
        if(!chunkLoaded(x>>4,z>>4)||level.isOutsideBuildHeight(y)){cells[n]=UNKNOWN;return;}
        BlockPos p=new BlockPos(x,y,z);
        cells[n]=shared.computeIfAbsent(p.asLong(),key->read(level,p));
    }
    private static Cell read(ServerLevel level,BlockPos p){
        var state=level.getBlockState(p);
        var shape=state.getCollisionShape(level,p,CollisionContext.empty());
        if(shape.isEmpty())return AIR;
        int filter=state.is(MaterialEncoding.TRANSMISSIVE)?MaterialEncoding.transmission(level,p,state):0;
        if(filter==0&&net.minecraft.world.level.block.Block.isShapeFullBlock(shape))return SOLID;
        return new Cell(List.copyOf(shape.toAabbs()),shape.max(Direction.Axis.Y),filter,false,false);
    }
    private boolean chunkLoaded(int x,int z){
        int a=x-minChunkX,b=z-minChunkZ;
        return a>=0&&b>=0&&a<chunkWidth&&b<chunkDepth&&loaded[b*chunkWidth+a];
    }
    private boolean loadedBetween(int ax,int az,int bx,int bz){
        for(int x=Math.min(ax,bx)>>4;x<=Math.max(ax,bx)>>4;x++)
            for(int z=Math.min(az,bz)>>4;z<=Math.max(az,bz)>>4;z++)if(!chunkLoaded(x,z))return false;
        return true;
    }
    private Cell cell(int x,int y,int z){
        x-=minX;y-=minY;z-=minZ;
        if(x<0||y<0||z<0||x>=width||y>=height||z>=width)return UNKNOWN;
        Cell c=cells[(y*width+z)*width+x];return c==null?UNKNOWN:c;
    }
    private record Ray(Vec3 start,Vec3 end,Vec3 inside){}
    private record Hit(int x,int y,int z,int filter){}
    private Hit hit(Ray ray,BlockPos p){
        Cell c=cell(p.getX(),p.getY(),p.getZ());
        if(c.unknown)return new Hit(p.getX(),p.getY(),p.getZ(),0);
        if(c.boxes.isEmpty())return null;
        double x=ray.inside.x-p.getX(),y=ray.inside.y-p.getY(),z=ray.inside.z-p.getZ();
        // Mirrors the initial inside-shape test used by VoxelShape.clip.
        for(AABB box:c.boxes)if(box.contains(x,y,z))return new Hit(p.getX(),p.getY(),p.getZ(),c.filter);
        if(AABB.clip(c.boxes,ray.start,ray.end,p)!=null)return new Hit(p.getX(),p.getY(),p.getZ(),c.filter);
        return null;
    }
    private int trace(Vec3 origin,Vec3 end,int packed){
        Vec3 delta=end.subtract(origin),start=origin;double t=0;
        for(int i=0;i<32&&packed!=0;i++){
            Vec3 remaining=end.subtract(start);
            if(remaining.lengthSqr()<1e-7)return packed;
            Ray ray=new Ray(start,end,start.add(remaining.scale(.001)));
            Hit hit=BlockGetter.traverseBlocks(start,end,ray,this::hit,r->null);
            if(hit==null)return packed;
            if(hit.filter==0)return 0;
            packed=LightMath.filter(packed,hit.filter);
            double exit=LightMath.exitCell(origin.x,origin.y,origin.z,delta.x,delta.y,delta.z,hit.x,hit.y,hit.z);
            if(!Double.isFinite(exit)||exit>=1)return packed;
            if(exit+1e-7<=t)return 0;
            t=exit+1e-7;start=origin.add(delta.scale(t));
        }
        return 0;
    }
    int value(int n,LampSpec spec,int linearColor,boolean xAxis,boolean extended,int fx,int fz,int samples){
        int dx=n%width-radius,dz=n/width%width-radius,dy=n/(width*width);
        int x=sx+dx,y=sy-dy,z=sz+dz;
        Cell receiver=cell(x,y,z);
        if(receiver.unknown||receiver.fullOpaque||!loadedBetween(sx,sz,x,z))return 0;
        double h=DiffuseAreaLight.sampleHeight(dy);
        if(receiver.top>=.5&&receiver.top<1)h=(receiver.top+1)*.5;
        Vec3 end=new Vec3(x+.5,y+h,z+.5);
        int packed=segment(sx,sz,end,spec,linearColor,xAxis,samples);
        if(extended&&loadedBetween(sx+fx,sz+fz,x,z))
            packed=LightMath.add(packed,segment(sx+fx,sz+fz,end,spec,linearColor,xAxis,samples));
        return packed;
    }
    private int segment(int x,int z,Vec3 end,LampSpec spec,int color,boolean xAxis,int count){
        double r=0,g=0,b=0;
        for(int i=0;i<count;i++){
            double along=DiffuseAreaLight.along(i,count),across=DiffuseAreaLight.across(i,count);
            Vec3 start=new Vec3(x+.5+(xAxis?along:across),sy+FixtureOptics.ORIGIN,z+.5+(xAxis?across:along));
            int sample=LightMath.pack(DiffuseAreaLight.intensity(end.x-start.x,start.y-end.y,end.z-start.z,spec.power(),spec.range(),spec.beam()),color);
            if(sample==0)continue;
            int value=trace(start,end,sample);
            double weight=DiffuseAreaLight.weight(i,count);
            r+=((value>>>16)&255)*weight;g+=((value>>>8)&255)*weight;b+=(value&255)*weight;
        }
        return LightMath.packRgb(r/255.0,g/255.0,b/255.0);
    }
}

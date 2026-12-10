package ru.bytewizard.industriallight.client.gpu;

import net.minecraft.core.SectionPos;
import org.lwjgl.system.MemoryUtil;
import ru.bytewizard.industriallight.light.VolumeLayout;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.Map;
import static org.lwjgl.opengl.GL32C.*;

/** Toroidal section-aligned volume. World section mod 5 is its physical slot.
 * Moving the camera reuses overlapping data instead of relocating it.
 * CPU arrays x,z,y map directly to GPU axes x,z,y.
 */
final class FieldVolume implements AutoCloseable {
    // Odd dimensions keep the camera section centered. Default 112^3, optional 80^3 or 144^3.
    static final int SECTIONS=2*Math.max(2,Math.min(4,Integer.getInteger("industriallight.volumeRadius",3)))+1,
        SIZE=SECTIONS*16,BYTES=SIZE*SIZE*SIZE*4,SLOTS=SECTIONS*SECTIONS*SECTIONS;
    private static final int[] UNPACK={GL_UNPACK_ALIGNMENT,GL_UNPACK_ROW_LENGTH,GL_UNPACK_IMAGE_HEIGHT,GL_UNPACK_SKIP_ROWS,GL_UNPACK_SKIP_PIXELS,GL_UNPACK_SKIP_IMAGES,GL_UNPACK_SWAP_BYTES};
    private final int empty;
    private final long[] keys=new long[SLOTS];
    private final int[][] data=new int[SLOTS][];
    private final boolean[] valid=new boolean[SLOTS];
    private IntBuffer staging;
    int texture,x,y,z;
    long uploads;
    private Map<Long,int[]> lastSnapshot;
    private long lastRevision=Long.MIN_VALUE;
    private boolean positioned;
    void update(int sx,int sy,int sz,Map<Long,int[]> snapshot){update(sx,sy,sz,snapshot,0);}
    FieldVolume(){this(0);}
    FieldVolume(int empty){this.empty=empty;}
    int offsetX(){return VolumeLayout.offset(x,SECTIONS);}
    int offsetY(){return VolumeLayout.offset(y,SECTIONS);}
    int offsetZ(){return VolumeLayout.offset(z,SECTIONS);}
    void update(int sx,int sy,int sz,Map<Long,int[]> snapshot,long revision){
        int ox=sx-SECTIONS/2,oy=sy-SECTIONS/2,oz=sz-SECTIONS/2;
        if(texture!=0&&positioned&&x==ox&&y==oy&&z==oz&&lastSnapshot==snapshot&&lastRevision==revision)return;
        x=ox;y=oy;z=oz;
        int previous=glGetInteger(GL_TEXTURE_BINDING_3D),pbo=glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        int[] old=new int[UNPACK.length];for(int i=0;i<old.length;i++)old[i]=glGetInteger(UNPACK[i]);
        try{
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER,0);
            for(int i=0;i<old.length;i++)glPixelStorei(UNPACK[i],i==0?1:0);
            if(texture==0){
                texture=glGenTextures();glBindTexture(GL_TEXTURE_3D,texture);
                glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
                glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_WRAP_R,GL_CLAMP_TO_EDGE);
                glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MAX_LEVEL,0);
                glTexImage3D(GL_TEXTURE_3D,0,GL_R32UI,SIZE,SIZE,SIZE,0,GL_RED_INTEGER,GL_UNSIGNED_INT,(IntBuffer)null);
                if(glGetTexLevelParameteri(GL_TEXTURE_3D,0,GL_TEXTURE_WIDTH)!=SIZE)throw new IllegalStateException("R32UI allocation failed");
                staging=MemoryUtil.memAllocInt(4096);
            }else glBindTexture(GL_TEXTURE_3D,texture);
            for(int dy=0;dy<SECTIONS;dy++)for(int dz=0;dz<SECTIONS;dz++)for(int dx=0;dx<SECTIONS;dx++){
                int wx=x+dx,wy=y+dy,wz=z+dz;
                int px=VolumeLayout.slot(wx,SECTIONS),py=VolumeLayout.slot(wy,SECTIONS),pz=VolumeLayout.slot(wz,SECTIONS);
                int slot=(py*SECTIONS+pz)*SECTIONS+px;
                long key=SectionPos.asLong(wx,wy,wz);
                int[] cells=snapshot.get(key);
                if(valid[slot]&&data[slot]==cells&&(cells==null||keys[slot]==key)){keys[slot]=key;continue;}
                staging.clear();
                if(cells==null)for(int i=0;i<4096;i++)staging.put(empty);else staging.put(cells);
                staging.flip();
                glTexSubImage3D(GL_TEXTURE_3D,0,px*16,pz*16,py*16,16,16,16,GL_RED_INTEGER,GL_UNSIGNED_INT,staging);
                keys[slot]=key;data[slot]=cells;valid[slot]=true;uploads++;
            }
            lastSnapshot=snapshot;lastRevision=revision;positioned=true;
        }finally{
            glBindTexture(GL_TEXTURE_3D,previous);glBindBuffer(GL_PIXEL_UNPACK_BUFFER,pbo);
            for(int i=0;i<old.length;i++)glPixelStorei(UNPACK[i],old[i]);
        }
    }
    int sections(){int count=0;for(int[] a:data)if(a!=null)count++;return count;}
    public void close(){
        if(texture!=0)glDeleteTextures(texture);texture=0;
        if(staging!=null)MemoryUtil.memFree(staging);staging=null;
        Arrays.fill(valid,false);Arrays.fill(data,null);lastSnapshot=null;positioned=false;
    }
}

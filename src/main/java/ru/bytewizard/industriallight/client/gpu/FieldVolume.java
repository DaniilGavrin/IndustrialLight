package ru.bytewizard.industriallight.client.gpu;

import net.minecraft.core.SectionPos;
import org.lwjgl.system.MemoryUtil;
import java.nio.IntBuffer;
import java.util.*;
import static org.lwjgl.opengl.GL32C.*;

/** Five sections per axis. CPU storage x,z,y maps directly to GPU axes x,z,y. */
final class FieldVolume implements AutoCloseable {
    static final int SECTIONS=5,SIZE=SECTIONS*16,BYTES=SIZE*SIZE*SIZE*4;
    private static final int[] UNPACK={GL_UNPACK_ALIGNMENT,GL_UNPACK_ROW_LENGTH,GL_UNPACK_IMAGE_HEIGHT,GL_UNPACK_SKIP_ROWS,GL_UNPACK_SKIP_PIXELS,GL_UNPACK_SKIP_IMAGES,GL_UNPACK_SWAP_BYTES};
    private final int empty;
    FieldVolume(){this(0);}
    FieldVolume(int empty){this.empty=empty;}
    private final Map<Long,int[]> uploaded=new HashMap<>();
    private IntBuffer staging;
    int texture,x,y,z;
    long uploads;
    private boolean positioned;
    void update(int sx,int sy,int sz,Map<Long,int[]> snapshot){
        int ox=sx-SECTIONS/2,oy=sy-SECTIONS/2,oz=sz-SECTIONS/2;
        boolean reset=!positioned||ox!=x||oy!=y||oz!=z;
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
            if(reset){uploaded.clear();x=ox;y=oy;z=oz;positioned=true;}
            for(int dy=0;dy<SECTIONS;dy++)for(int dz=0;dz<SECTIONS;dz++)for(int dx=0;dx<SECTIONS;dx++){
                long key=SectionPos.asLong(x+dx,y+dy,z+dz);
                int[] cells=snapshot.get(key);
                if(!reset&&uploaded.get(key)==cells)continue;
                staging.clear();
                if(cells==null)for(int i=0;i<4096;i++)staging.put(empty);else staging.put(cells);
                staging.flip();
                glTexSubImage3D(GL_TEXTURE_3D,0,dx*16,dz*16,dy*16,16,16,16,GL_RED_INTEGER,GL_UNSIGNED_INT,staging);
                if(cells==null)uploaded.remove(key);else uploaded.put(key,cells);
                uploads++;
            }
        }finally{
            glBindTexture(GL_TEXTURE_3D,previous);glBindBuffer(GL_PIXEL_UNPACK_BUFFER,pbo);
            for(int i=0;i<old.length;i++)glPixelStorei(UNPACK[i],old[i]);
        }
    }
    int sections(){return uploaded.size();}
    public void close(){
        if(texture!=0)glDeleteTextures(texture);texture=0;
        if(staging!=null)MemoryUtil.memFree(staging);staging=null;
        uploaded.clear();positioned=false;
    }
}

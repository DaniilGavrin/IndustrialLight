package ru.bytewizard.industriallight.client.gpu;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.system.MemoryUtil;
import java.nio.ByteBuffer;
import java.util.*;
import static org.lwjgl.opengl.GL32C.*;

/** Bounded, representative-sprite PBR atlas. Three 256x256 planes; 16x16 texels per tile.
 * Optional labPBR-style _n and _s maps. No changes to Minecraft's atlas.
 */
final class PbrAtlas implements AutoCloseable {
    static final int SIDE=256,HEIGHT=768,BYTES=SIDE*HEIGHT*4,MAX=256,TILE=16;
    private static final int[] UNPACK={GL_UNPACK_ALIGNMENT,GL_UNPACK_ROW_LENGTH,GL_UNPACK_IMAGE_HEIGHT,GL_UNPACK_SKIP_ROWS,GL_UNPACK_SKIP_PIXELS,GL_UNPACK_SKIP_IMAGES,GL_UNPACK_SWAP_BYTES};
    private final Map<BlockState,Integer> states=new IdentityHashMap<>();
    private final Map<ResourceLocation,Integer> sprites=new HashMap<>();
    private final ArrayDeque<ResourceLocation> pending=new ArrayDeque<>();
    private final byte[] pixels=new byte[BYTES];
    private long revision,uploaded=-1;
    private int maps,next=1;
    int texture;
    int id(BlockState state){
        Integer cached=states.get(state);if(cached!=null)return cached;
        ResourceLocation sprite;
        try{sprite=Minecraft.getInstance().getBlockRenderer().getBlockModelShaper().getParticleIcon(state).contents().name();}
        catch(RuntimeException ex){states.put(state,0);return 0;}
        Integer id=sprites.get(sprite);
        if(id==null){if(next>=MAX){states.put(state,0);return 0;}id=next++;sprites.put(sprite,id);pending.addLast(sprite);}
        states.put(state,id);return id;
    }
    void tick(){
        for(int i=0;i<2&&!pending.isEmpty();i++){
            var sprite=pending.removeFirst();int id=sprites.get(sprite);
            boolean base=read(sprite,"",id,0);
            boolean normal=read(sprite,"_n",id,1);
            boolean spec=read(sprite,"_s",id,2);
            if(base||normal||spec){revision++;if(normal||spec)maps++;}
        }
    }
    private boolean read(ResourceLocation sprite,String suffix,int id,int plane){
        var path=ResourceLocation.fromNamespaceAndPath(sprite.getNamespace(),"textures/"+sprite.getPath()+suffix+".png");
        var resource=Minecraft.getInstance().getResourceManager().getResource(path);
        if(resource.isEmpty())return false;
        try(var stream=resource.get().open();var image=NativeImage.read(stream)){
            int w=image.getWidth(),h=image.getHeight();
            if(w<=0||h<=0||w>4096||h>4096)return false;
            // Animated square sprites use their first frame; representative mapping only.
            h=Math.min(h,w);
            for(int y=0;y<TILE;y++)for(int x=0;x<TILE;x++){
                int rgba=image.getPixelRGBA(x*w/TILE,y*h/TILE);
                int dst=(((id/16)*TILE+y+plane*SIDE)*SIDE+(id%16)*TILE+x)*4;
                pixels[dst]=(byte)rgba;pixels[dst+1]=(byte)(rgba>>>8);
                pixels[dst+2]=(byte)(rgba>>>16);pixels[dst+3]=(byte)255;
            }
            return true;
        }catch(java.io.IOException|RuntimeException ex){return false;}
    }
    void upload(){
        if(texture!=0&&uploaded==revision)return;
        int previous=glGetInteger(GL_TEXTURE_BINDING_2D),pbo=glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        int[] old=new int[UNPACK.length];for(int i=0;i<old.length;i++)old[i]=glGetInteger(UNPACK[i]);
        ByteBuffer data=MemoryUtil.memAlloc(BYTES);
        try{
            data.put(pixels).flip();glBindBuffer(GL_PIXEL_UNPACK_BUFFER,0);
            for(int i=0;i<old.length;i++)glPixelStorei(UNPACK[i],i==0?1:0);
            if(texture==0){
                texture=glGenTextures();glBindTexture(GL_TEXTURE_2D,texture);
                glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
                glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAX_LEVEL,0);
                glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
                glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,SIDE,HEIGHT,0,GL_RGBA,GL_UNSIGNED_BYTE,data);
            }else{
                glBindTexture(GL_TEXTURE_2D,texture);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,SIDE,HEIGHT,GL_RGBA,GL_UNSIGNED_BYTE,data);
            }
            uploaded=revision;
        }finally{
            glBindTexture(GL_TEXTURE_2D,previous);glBindBuffer(GL_PIXEL_UNPACK_BUFFER,pbo);
            for(int i=0;i<old.length;i++)glPixelStorei(UNPACK[i],old[i]);MemoryUtil.memFree(data);
        }
    }
    long revision(){return revision;}
    String status(){return "material sprites="+sprites.size()+", PBR maps="+maps+", pending textures="+pending.size();}
    void reset(){states.clear();sprites.clear();pending.clear();Arrays.fill(pixels,(byte)0);next=1;maps=0;revision++;}
    public void close(){if(texture!=0)glDeleteTextures(texture);texture=0;uploaded=-1;}
}

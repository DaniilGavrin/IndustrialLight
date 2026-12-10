package ru.bytewizard.industriallight.client.gpu;

import org.joml.Matrix4f;
import net.minecraft.world.phys.Vec3;
import java.nio.ByteBuffer;
import static org.lwjgl.opengl.GL32C.*;

/** Private half-resolution ping-pong targets. Alpha stores radial depth; bloom has no history. */
final class EffectTargets implements AutoCloseable {
    private int fbo,blurFbo,readIndex;
    private final int[] effects=new int[2],normals=new int[2],paths=new int[2];
    private boolean pathEnabled;
    int glow,blurredGlow,width,height,frame;
    boolean valid;
    final Matrix4f previous=new Matrix4f();
    Vec3 previousCamera=Vec3.ZERO;
    private long lightRevision,geometryRevision;
    int previousTexture(){return effects[readIndex];}
    int currentTexture(){return effects[1-readIndex];}
    int previousNormal(){return normals[readIndex];}
    int previousPath(){return paths[readIndex];}
    long bytes(){return (long)width*height*8*(pathEnabled?8:6);}
    void invalidate(){valid=false;frame=0;}
    void ensure(int w,int h,boolean path){
        int ew=(w+1)/2,eh=(h+1)/2;
        if(fbo!=0&&ew==width&&eh==height&&pathEnabled==path)return;
        close();
        width=ew;height=eh;pathEnabled=path;
        fbo=glGenFramebuffers();
        effects[0]=texture(false);effects[1]=texture(false);normals[0]=texture(false);normals[1]=texture(false);glow=texture(true);blurredGlow=texture(true);
        if(pathEnabled){paths[0]=texture(false);paths[1]=texture(false);}
        blurFbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,blurFbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,blurredGlow,0);
        glDrawBuffer(GL_COLOR_ATTACHMENT0);glReadBuffer(GL_COLOR_ATTACHMENT0);
        if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw new IllegalStateException("Bloom framebuffer incomplete");
        bind();
        invalidate();
    }
    private int texture(boolean smooth){
        int id=glGenTextures();
        glBindTexture(GL_TEXTURE_2D,id);
        int filter=smooth?GL_LINEAR:GL_NEAREST;
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,filter);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,filter);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAX_LEVEL,0);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA16F,width,height,0,GL_RGBA,GL_FLOAT,(ByteBuffer)null);
        return id;
    }
    void bind(){
        glBindFramebuffer(GL_FRAMEBUFFER,fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,currentTexture(),0);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT1,GL_TEXTURE_2D,glow,0);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT2,GL_TEXTURE_2D,normals[1-readIndex],0);
        if(pathEnabled){
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT3,GL_TEXTURE_2D,paths[1-readIndex],0);
            glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT0,GL_COLOR_ATTACHMENT1,GL_COLOR_ATTACHMENT2,GL_COLOR_ATTACHMENT3});
        }else glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT0,GL_COLOR_ATTACHMENT1,GL_COLOR_ATTACHMENT2});
        glReadBuffer(GL_COLOR_ATTACHMENT0);
        if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)
            throw new IllegalStateException("Half-resolution effects framebuffer incomplete");
        glViewport(0,0,width,height);
    }
    void bindBlur(){glBindFramebuffer(GL_FRAMEBUFFER,blurFbo);glViewport(0,0,width,height);}
    boolean reusable(Vec3 camera,long light,long geometry){
        return valid&&light==lightRevision&&geometry==geometryRevision&&camera.distanceToSqr(previousCamera)<16.0;
    }
    void finish(Matrix4f vp,Vec3 camera,long light,long geometry){
        readIndex=1-readIndex;previous.set(vp);previousCamera=camera;
        lightRevision=light;geometryRevision=geometry;
        valid=true;frame=(frame+1)%1024;
    }
    public void close(){
        if(fbo!=0)glDeleteFramebuffers(fbo);if(blurFbo!=0)glDeleteFramebuffers(blurFbo);
        if(effects[0]!=0)glDeleteTextures(effects[0]);
        if(effects[1]!=0)glDeleteTextures(effects[1]);
        if(glow!=0)glDeleteTextures(glow);if(blurredGlow!=0)glDeleteTextures(blurredGlow);
        for(int id:normals)if(id!=0)glDeleteTextures(id);
        for(int id:paths)if(id!=0)glDeleteTextures(id);
        paths[0]=paths[1]=0;pathEnabled=false;
        normals[0]=normals[1]=0;
        fbo=blurFbo=effects[0]=effects[1]=glow=blurredGlow=width=height=readIndex=0;
        invalidate();
    }
}

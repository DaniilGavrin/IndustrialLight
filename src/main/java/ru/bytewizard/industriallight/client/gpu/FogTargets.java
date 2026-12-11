package ru.bytewizard.industriallight.client.gpu;

import java.nio.ByteBuffer;
import static org.lwjgl.opengl.GL32C.*;

/** Independent quarter-resolution radiance/transmittance and radial depth. */
final class FogTargets implements AutoCloseable {
    private int fbo;
    int color,depth,width,height;
    long bytes(){return (long)width*height*10;}
    void ensure(int w,int h){
        int fw=(w+3)/4,fh=(h+3)/4;
        if(fbo!=0&&fw==width&&fh==height)return;
        close();width=fw;height=fh;
        fbo=glGenFramebuffers();
        color=texture(GL_RGBA16F,GL_RGBA);depth=texture(GL_R16F,GL_RED);
        glBindFramebuffer(GL_FRAMEBUFFER,fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,color,0);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT1,GL_TEXTURE_2D,depth,0);
        glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT0,GL_COLOR_ATTACHMENT1});glReadBuffer(GL_COLOR_ATTACHMENT0);
        if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)
            throw new IllegalStateException("Cinematic fog framebuffer incomplete");
    }
    private int texture(int internal,int format){
        int id=glGenTextures();glBindTexture(GL_TEXTURE_2D,id);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAX_LEVEL,0);
        glTexImage2D(GL_TEXTURE_2D,0,internal,width,height,0,format,GL_FLOAT,(ByteBuffer)null);
        return id;
    }
    void bind(){glBindFramebuffer(GL_FRAMEBUFFER,fbo);glViewport(0,0,width,height);}
    public void close(){
        if(fbo!=0)glDeleteFramebuffers(fbo);
        if(color!=0)glDeleteTextures(color);
        if(depth!=0)glDeleteTextures(depth);
        fbo=color=depth=width=height=0;
    }
}

package ru.bytewizard.industriallight.client.gpu;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import ru.bytewizard.industriallight.network.ClientField;
import java.nio.*;
import static org.lwjgl.opengl.GL32C.*;

/** Experimental screen-space surface response. No terrain shader replacement, no depth writes.
 * Uses the same server field as gameplay, not a second light solver.
 */
public final class SurfacePass {
    private static final Logger LOG=LogUtils.getLogger();
    public enum Mode { OFF, LIGHT, DEBUG }
    private static Mode mode=Boolean.getBoolean("industriallight.disableSurface")?Mode.OFF:Mode.LIGHT;
    private static final FieldVolume volume=new FieldVolume();
    private static final PassTimer timer=new PassTimer();
    private static int program,vao,fbo,color,width,height;
    private static Object world;
    private static boolean failed;
    private static double cpuMs;
    private static String detail="pending";
    private static final int[] CAPS={GL_DEPTH_TEST,GL_STENCIL_TEST,GL_SCISSOR_TEST,GL_CULL_FACE,GL_DITHER,
        GL_FRAMEBUFFER_SRGB,GL_COLOR_LOGIC_OP,GL_RASTERIZER_DISCARD,GL_SAMPLE_ALPHA_TO_COVERAGE,GL_SAMPLE_COVERAGE};
    private static final String VERTEX="""
        #version 150
        void main() {
            vec2 p=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));
            gl_Position=vec4(p*2.0-1.0,0.0,1.0);
        }
        """;
    private static final String FRAGMENT="""
        #version 150
        uniform sampler2D sceneColor;
        uniform sampler2D sceneDepth;
        uniform usampler3D field;
        uniform mat4 inverseViewProjection;
        uniform vec3 cameraLocal;
        uniform ivec2 extent;
        uniform int debugMode;
        out vec4 result;

        vec3 positionAt(ivec2 pixel,float d) {
            vec2 uv=(vec2(pixel)+0.5)/vec2(extent);
            vec4 p=inverseViewProjection*vec4(uv*2.0-1.0,d*2.0-1.0,1.0);
            return p.xyz/p.w;
        }
        vec4 sampleField(vec3 p) {
            ivec3 cell=ivec3(floor(p));
            if(any(lessThan(cell,ivec3(0)))||any(greaterThanEqual(cell,ivec3(80))))return vec4(0.0);
            uint v=texelFetch(field,cell.xzy,0).r;
            return vec4(float((v>>16u)&255u)/255.0,float((v>>8u)&255u)/255.0,
                        float(v&255u)/255.0,float(v>>24u)/15.0);
        }
        void main() {
            ivec2 pixel=ivec2(gl_FragCoord.xy);
            vec4 base=texelFetch(sceneColor,pixel,0);
            float d=texelFetch(sceneDepth,pixel,0).r;
            vec3 p=positionAt(pixel,min(d,0.999999));
            vec3 dx=dFdx(p),dy=dFdy(p);
            result=base;
            if(d>=0.999999||any(isnan(p))||any(isinf(p)))return;
            if(length(p)>72.0)return;
            vec3 normal=cross(dx,dy);
            float n2=dot(normal,normal);
            if(n2<1e-10||n2>100.0||any(isnan(normal))||any(isinf(normal)))return;
            normal*=inversesqrt(n2);
            if(dot(normal,-p)<0.0)normal=-normal;
            // Sample the air just in front of the visible face, not the solid block.
            vec4 lighting=sampleField(p+cameraLocal+normal*0.08);
            vec4 farther=sampleField(p+cameraLocal+normal*0.35);
            if(farther.a>lighting.a)lighting=farther;
            if(lighting.a<=0.0)return;
            if(debugMode!=0){
                result=vec4(mix(base.rgb,vec3(lighting.a,0.22+0.65*lighting.a,0.05),0.72),base.a);
                return;
            }
            // First integration pass: gentle linear-space surface response.
            // Vanilla already contains the scalar light: avoid adding a second full direct term.
            // Not a physically based relighting, BRDF or GI yet.
            vec3 linear=pow(max(base.rgb,vec3(0.0)),vec3(2.2));
            vec3 gain=vec3(1.0)+lighting.rgb*0.35;
            vec3 enhanced=pow(clamp(linear*gain,0.0,1.0),vec3(1.0/2.2));
            result=vec4(enhanced,base.a);
        }
        """;
    private SurfacePass(){}
    public static void mode(Mode next){mode=next;failed=false;detail="mode "+next;}
    public static String status(){
        return String.format(java.util.Locale.ROOT,"Surface=%s (%s), GPU sections=%d, uploads=%d, allocated=%.2f MiB (field + HDR color), CPU submit=%.3f ms, GPU elapsed=%s",
            mode,detail,volume.sections(),volume.uploads,((volume.texture!=0?FieldVolume.BYTES:0)+(long)width*height*8)/1048576.0,cpuMs,timer.status());
    }
    public static void tick(){
        var mc=Minecraft.getInstance();
        if(world!=mc.level){release();world=mc.level;failed=false;}
        if((mode==Mode.OFF||ClientField.size()==0)&&(program!=0||volume.texture!=0))release();
    }
    public static void render(RenderLevelStageEvent event){
        var mc=Minecraft.getInstance();
        if(mode==Mode.OFF||failed)return;
        if(!GpuDiagnostics.fieldReady()){detail="GPU field probe unavailable";return;}
        if(mc.level==null||ClientField.size()==0){detail="no light sections";return;}
        // An external shader pipeline owns its own depth/color targets. Do not write to it.
        if(Minecraft.useShaderTransparency()||ModList.get().isLoaded("iris")||ModList.get().isLoaded("oculus")){
            detail="external/fabulous pipeline: vanilla fallback";return;
        }
        var target=mc.getMainRenderTarget();
        int w=target.width,h=target.height;
        if(w<=0||h<=0||target.getDepthTextureId()<=0||target.getColorTextureId()<=0)return;
        if(glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)!=target.frameBufferId){detail="main target not bound";return;}
        if(glGetInteger(GL_DRAW_BUFFER0)!=GL_COLOR_ATTACHMENT0){detail="unexpected draw buffer";return;}
        if(glGetInteger(GL_MAX_3D_TEXTURE_SIZE)<FieldVolume.SIZE||w>glGetInteger(GL_MAX_TEXTURE_SIZE)||h>glGetInteger(GL_MAX_TEXTURE_SIZE)){
            detail="texture limit";return;
        }
        long started=System.nanoTime();
        try{
            timer.begin();
            try{draw(event,w,h,target.frameBufferId,target.getColorTextureId(),target.getDepthTextureId());}finally{timer.end();}
            detail="active";cpuMs=cpuMs==0?(System.nanoTime()-started)/1e6:cpuMs*0.95+(System.nanoTime()-started)/1e6*0.05;
        }catch(RuntimeException|LinkageError e){
            failed=true;detail="failed: "+e.getClass().getSimpleName();
            LOG.warn("IndustrialLight surface pass disabled; vanilla lighting retained",e);
            release();
        }
    }
    private static void draw(RenderLevelStageEvent e,int w,int h,int main,int scene,int depth){
        var cam=e.getCamera().getPosition();
        BlockPos at=BlockPos.containing(cam);
        Matrix4f inv=new Matrix4f(e.getProjectionMatrix()).mul(e.getModelViewMatrix()).invert();
        if(!inv.isFinite())throw new IllegalStateException("Invalid inverse view projection");
        // Preserve the GL state we actually modify, including per-unit texture and sampler bindings.
        try(MemoryStack stack=MemoryStack.stackPush()){
            int draw=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING),read=glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
            int oldProgram=glGetInteger(GL_CURRENT_PROGRAM),oldVao=glGetInteger(GL_VERTEX_ARRAY_BINDING);
            int active=glGetInteger(GL_ACTIVE_TEXTURE),unpack=glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
            boolean samplerObjects=GL.getCapabilities().OpenGL33||GL.getCapabilities().GL_ARB_sampler_objects;
            int[] tex2d=new int[3],tex3d=new int[3],samplers=new int[3];
            for(int i=0;i<3;i++){glActiveTexture(GL_TEXTURE0+i);tex2d[i]=glGetInteger(GL_TEXTURE_BINDING_2D);tex3d[i]=glGetInteger(GL_TEXTURE_BINDING_3D);if(samplerObjects)samplers[i]=glGetInteger(org.lwjgl.opengl.GL33C.GL_SAMPLER_BINDING);}
            var viewport=stack.mallocInt(4);var polygon=stack.mallocInt(2);var mask=stack.malloc(4);
            glGetIntegerv(GL_VIEWPORT,viewport);glGetIntegerv(GL_POLYGON_MODE,polygon);glGetBooleani_v(GL_COLOR_WRITEMASK,0,mask);
            boolean blend=glIsEnabledi(GL_BLEND,0);boolean[] enabled=new boolean[CAPS.length];
            for(int i=0;i<CAPS.length;i++)enabled[i]=glIsEnabled(CAPS[i]);
            try{
                glActiveTexture(GL_TEXTURE2);
                volume.update(at.getX()>>4,at.getY()>>4,at.getZ()>>4,ClientField.snapshot());
                if(volume.sections()==0)return;
                ensureProgram();
                glActiveTexture(GL_TEXTURE0);glBindBuffer(GL_PIXEL_UNPACK_BUFFER,0);
                ensureTarget(w,h);
                for(int cap:CAPS)glDisable(cap);
                glDisablei(GL_BLEND,0);glColorMaski(0,true,true,true,true);glPolygonMode(GL_FRONT_AND_BACK,GL_FILL);
                for(int i=0;i<3;i++)if(samplerObjects)org.lwjgl.opengl.GL33C.glBindSampler(i,0);
                glBindFramebuffer(GL_FRAMEBUFFER,fbo);glViewport(0,0,w,h);
                glUseProgram(program);glBindVertexArray(vao);
                glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,scene);
                glActiveTexture(GL_TEXTURE1);glBindTexture(GL_TEXTURE_2D,depth);
                glActiveTexture(GL_TEXTURE2);glBindTexture(GL_TEXTURE_3D,volume.texture);
                glUniform1i(loc("sceneColor"),0);glUniform1i(loc("sceneDepth"),1);glUniform1i(loc("field"),2);
                glUniformMatrix4fv(loc("inverseViewProjection"),false,inv.get(stack.mallocFloat(16)));
                glUniform3f(loc("cameraLocal"),(float)(cam.x-volume.x*16.0),(float)(cam.y-volume.y*16.0),(float)(cam.z-volume.z*16.0));
                glUniform2i(loc("extent"),w,h);glUniform1i(loc("debugMode"),mode==Mode.DEBUG?1:0);
                glDrawArrays(GL_TRIANGLES,0,3);
                // No sampling a color/depth attachment of the current draw framebuffer.
                glBindFramebuffer(GL_READ_FRAMEBUFFER,fbo);glBindFramebuffer(GL_DRAW_FRAMEBUFFER,main);
                glBlitFramebuffer(0,0,w,h,0,0,w,h,GL_COLOR_BUFFER_BIT,GL_NEAREST);
            }finally{
                glUseProgram(oldProgram);glBindVertexArray(oldVao);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER,draw);glBindFramebuffer(GL_READ_FRAMEBUFFER,read);
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER,unpack);
                for(int i=0;i<3;i++){glActiveTexture(GL_TEXTURE0+i);glBindTexture(GL_TEXTURE_2D,tex2d[i]);glBindTexture(GL_TEXTURE_3D,tex3d[i]);if(samplerObjects)org.lwjgl.opengl.GL33C.glBindSampler(i,samplers[i]);}
                glActiveTexture(active);glViewport(viewport.get(0),viewport.get(1),viewport.get(2),viewport.get(3));
                glPolygonMode(GL_FRONT_AND_BACK,polygon.get(0));glColorMaski(0,mask.get(0)!=0,mask.get(1)!=0,mask.get(2)!=0,mask.get(3)!=0);
                if(blend)glEnablei(GL_BLEND,0);else glDisablei(GL_BLEND,0);
                for(int i=0;i<CAPS.length;i++)if(enabled[i])glEnable(CAPS[i]);else glDisable(CAPS[i]);
            }
        }
    }
    private static int loc(String name){return glGetUniformLocation(program,name);}
    private static int compile(int type,String src){
        int shader=glCreateShader(type);
        try{
            glShaderSource(shader,src);glCompileShader(shader);
            if(glGetShaderi(shader,GL_COMPILE_STATUS)==GL_FALSE)throw new IllegalStateException(glGetShaderInfoLog(shader));
            return shader;
        }catch(RuntimeException|Error x){glDeleteShader(shader);throw x;}
    }
    private static void ensureProgram(){
        if(program!=0)return;
        int v=0,f=0;
        try{
            v=compile(GL_VERTEX_SHADER,VERTEX);f=compile(GL_FRAGMENT_SHADER,FRAGMENT);
            program=glCreateProgram();glAttachShader(program,v);glAttachShader(program,f);
            glBindFragDataLocation(program,0,"result");glLinkProgram(program);
            if(glGetProgrami(program,GL_LINK_STATUS)==GL_FALSE)throw new IllegalStateException(glGetProgramInfoLog(program));
            vao=glGenVertexArrays();
            LOG.info("IndustrialLight GLSL 150 surface pass linked");
        }finally{if(v!=0)glDeleteShader(v);if(f!=0)glDeleteShader(f);}
    }
    private static void ensureTarget(int w,int h){
        if(fbo!=0&&w==width&&h==height)return;
        deleteTarget();
        fbo=glGenFramebuffers();color=glGenTextures();
        glBindTexture(GL_TEXTURE_2D,color);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAX_LEVEL,0);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA16F,w,h,0,GL_RGBA,GL_FLOAT,(ByteBuffer)null);
        glBindFramebuffer(GL_FRAMEBUFFER,fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,color,0);
        glDrawBuffer(GL_COLOR_ATTACHMENT0);glReadBuffer(GL_COLOR_ATTACHMENT0);
        if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw new IllegalStateException("Surface framebuffer incomplete");
        width=w;height=h;
        LOG.info("IndustrialLight surface target: {}x{}, RGBA16F; light volume={} bytes",w,h,FieldVolume.BYTES);
    }
    private static void deleteTarget(){if(fbo!=0)glDeleteFramebuffers(fbo);if(color!=0)glDeleteTextures(color);fbo=color=width=height=0;}
    private static void release(){
        deleteTarget();volume.close();timer.close();
        if(vao!=0)glDeleteVertexArrays(vao);if(program!=0)glDeleteProgram(program);
        vao=program=0;cpuMs=0;
    }
}

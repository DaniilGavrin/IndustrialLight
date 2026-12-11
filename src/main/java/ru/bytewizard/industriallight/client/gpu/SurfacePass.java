package ru.bytewizard.industriallight.client.gpu;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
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
    public enum Mode { OFF, LIGHT, DEBUG, TRACE, GEOMETRY, NORMALS, PATH }
    public enum Quality {
        LOW(0,6,0,0),MEDIUM(1,8,8,2),HIGH(2,12,12,3),ULTRA(4,16,24,4);
        final int rays,fog,bounces;final float range;
        Quality(int rays,float range,int fog,int bounces){this.rays=rays;this.range=range;this.fog=fog;this.bounces=bounces;}
    }
    private static Quality quality=Quality.MEDIUM;
    private static final VoxelScene scene=new VoxelScene();
    private static final FieldVolume geometry=new FieldVolume(ru.bytewizard.industriallight.material.MaterialEncoding.UNKNOWN);
    private static final FieldVolume materialIds=new FieldVolume();
    private static boolean pbrEnabled=true;
    private static int idleTicks;
    public static void pbr(boolean enabled){pbrEnabled=enabled;resetHistory();}
    public static void reloadMaterials(){scene.atlas.reset();scene.reset();effects.invalidate();}
    private static boolean tracingMode(){return effectiveMode()==Mode.TRACE||effectiveMode()==Mode.PATH;}
    private static final EffectTargets effects=new EffectTargets();
    private static final FogTargets fogTargets=new FogTargets();
    private static final FrameStats frameStats=new FrameStats();
    private static long lastWorkerFeedback;
    public static void resetBenchmark(){frameStats.reset();}
    private static void resetHistory(){effects.invalidate();frameStats.reset();}
    private static boolean fogEnabled=true,bloomEnabled=true,temporalEnabled=true,adaptiveSampling=true;
    private static boolean diffuseCache=true;
    public static void sampling(boolean adaptive){adaptiveSampling=adaptive;resetHistory();}
    public static void diffuseCache(boolean enabled){diffuseCache=enabled;resetHistory();}
    private static float fogDensity=.008f,fogStrength=1.8f,fogAnisotropy=.45f,fogRange=64f;
    private static boolean fogFailed;
    private static String fogDetail="pending";
    public static void quality(Quality next){quality=next;resetHistory();}
    public static void fog(boolean enabled){fogEnabled=enabled;fogFailed=false;frameStats.reset();}
    public static void cinematicFog(){fogEnabled=true;fogFailed=false;fogDensity=.008f;fogStrength=1.8f;fogAnisotropy=.45f;fogRange=64f;frameStats.reset();}
    public static void bloom(boolean enabled){bloomEnabled=enabled;resetHistory();}
    public static void temporal(boolean enabled){temporalEnabled=enabled;resetHistory();}
    public static void density(float value){fogDensity=Math.max(0,Math.min(.08f,value));}
    public static void fogStrength(float value){fogStrength=Math.max(0,Math.min(4f,value));}
    public static void fogAnisotropy(float value){fogAnisotropy=Math.max(0,Math.min(.8f,value));}
    public static void fogRange(float value){fogRange=Math.max(4,Math.min(96f,value));}
    private static Mode effectiveMode(){
        if((mode==Mode.TRACE||mode==Mode.PATH)&&(!GpuDiagnostics.traceReady()||traceFailed))return Mode.LIGHT;
        return mode==Mode.PATH&&pathFailed?Mode.TRACE:mode;
    }
    private static boolean useTrace(){return tracingMode()&&(quality.rays>0||bloomEnabled);}
    private static boolean useFog(){Mode m=effectiveMode();return fogEnabled&&!fogFailed&&quality.fog>0&&fogDensity>0&&(m==Mode.LIGHT||m==Mode.TRACE||m==Mode.PATH);}
    private static boolean needsGeometry(){return tracingMode()||effectiveMode()==Mode.LIGHT||mode==Mode.GEOMETRY||mode==Mode.NORMALS;}
    private static Mode mode=Boolean.getBoolean("industriallight.disableSurface")?Mode.OFF:Mode.LIGHT;
    private static final FieldVolume volume=new FieldVolume();
    private static final PassTimer timer=new PassTimer(),effectsTimer=new PassTimer(),compositeTimer=new PassTimer(),fogTimer=new PassTimer();
    private static final java.util.Map<Integer,java.util.Map<String,Integer>> uniforms=new java.util.HashMap<>();
    private static int program,compatProgram,traceProgram,pathProgram,bloomProgram,fogProgram,vao,fbo,color,width,height;
    private static Object world;
    private static boolean failed,traceFailed,pathFailed;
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
    private SurfacePass(){}
    public static void mode(Mode next){mode=next;failed=false;traceFailed=false;pathFailed=false;fogFailed=false;resetHistory();detail="mode "+next;idleTicks=0;}
    public static String status(){
        return String.format(java.util.Locale.ROOT,"Surface=%s/%s (%s), GPU light=%d, voxel sections=%d/%d, scans=%d, uploads=%d/%d, allocated=%.2f MiB, effects=%dx%d, fog=%s, bloom=%s, temporal=%s, CPU submit=%.3f ms, GPU elapsed=%s (effects=%s, composite=%s)",
            mode,quality,detail,volume.sections(),geometry.sections(),scene.size(),scene.scans(),volume.uploads,geometry.uploads,((volume.texture!=0?FieldVolume.BYTES:0)+(geometry.texture!=0?FieldVolume.BYTES:0)+(materialIds.texture!=0?FieldVolume.BYTES:0)+(scene.atlas.texture!=0?PbrAtlas.BYTES:0)+(long)width*height*8+effects.bytes()+fogTargets.bytes())/1048576.0,effects.width,effects.height,fogEnabled?fogDensity:0,bloomEnabled,temporalEnabled,cpuMs,timer.status(),effectsTimer.status(),compositeTimer.status())+"; PBR="+pbrEnabled+", "+scene.atlas.status()+", path bounces="+(effectiveMode()==Mode.PATH?quality.bounces:0)+", sampling="+(adaptiveSampling&&temporalEnabled?"adaptive":"full")+", diffuse cache="+(diffuseCache&&adaptiveSampling&&temporalEnabled)+", history frame="+effects.frame+"; cinematic fog="+fogDetail+", steps="+(useFog()?quality.fog:0)+", strength="+fogStrength+", anisotropy="+fogAnisotropy+", range="+fogRange+", fog target="+fogTargets.width+"x"+fogTargets.height+", fog GPU="+fogTimer.status()+"; "+frameStats.status();
    }
    public static void tick(){
        var mc=Minecraft.getInstance();
        if(world!=mc.level){ru.bytewizard.industriallight.light.LightWorkers.clearClientFrame();release();frameStats.reset();scene.reset();scene.atlas.reset();world=mc.level;failed=false;traceFailed=false;pathFailed=false;fogFailed=false;fogDetail="pending";idleTicks=0;}
        if(mode==Mode.OFF||ClientField.size()==0){
            SceneChanges.apply(scene,null);
            if(++idleTicks==100||mode==Mode.OFF){releaseBuffers();scene.reset();}
            return;
        }
        idleTicks=0;
        if(needsGeometry()&&!failed&&mc.level!=null&&mc.player!=null&&GpuDiagnostics.fieldReady()){
            try{SceneChanges.apply(scene,mc.level);scene.tick(mc.level,BlockPos.containing(mc.gameRenderer.getMainCamera().getPosition()));if(tracingMode()&&pbrEnabled)scene.atlas.tick();}
            catch(RuntimeException failure){
                scene.reset();traceFailed=true;failed=true;detail="geometry capture failed";
                LOG.warn("IndustrialLight geometry capture failed; vanilla fallback",failure);release();
            }
        }else{SceneChanges.apply(scene,null);if(!needsGeometry()&&geometry.texture!=0){geometry.close();scene.reset();}}
    }
    public static void render(RenderLevelStageEvent event){
        var mc=Minecraft.getInstance();
        if(mc.level!=null&&!mc.isPaused()){
            long now=System.nanoTime();frameStats.record(now);
            if(mc.getSingleplayerServer()!=null&&now-lastWorkerFeedback>=250_000_000L){
                lastWorkerFeedback=now;
                ru.bytewizard.industriallight.light.LightWorkers.reportClientFrame(frameStats.smoothedMillis());
            }
        }else frameStats.pause();
        if(mode==Mode.OFF||failed)return;
        if(!GpuDiagnostics.fieldReady()){detail="GPU field probe unavailable";return;}
        if(mc.level==null||ClientField.size()==0){detail="no light sections";return;}
        // An external shader pipeline owns its own depth/color targets. Do not write to it.
        if(Minecraft.useShaderTransparency()||ExternalShaders.blocksSurface()){
            effects.invalidate();detail="active/unknown external or fabulous pipeline: vanilla fallback";return;
        }
        var target=mc.getMainRenderTarget();
        int w=target.width,h=target.height;
        if(w<=0||h<=0||target.getDepthTextureId()<=0||target.getColorTextureId()<=0)return;
        if(glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)!=target.frameBufferId){detail="main target not bound";return;}
        if(glGetInteger(GL_DRAW_BUFFER0)!=GL_COLOR_ATTACHMENT0){detail="unexpected draw buffer";return;}
        if(glGetInteger(GL_MAX_TEXTURE_IMAGE_UNITS)<10||glGetInteger(GL_MAX_DRAW_BUFFERS)<4||glGetInteger(GL_MAX_3D_TEXTURE_SIZE)<FieldVolume.SIZE||w>glGetInteger(GL_MAX_TEXTURE_SIZE)||h>glGetInteger(GL_MAX_TEXTURE_SIZE)){
            detail="texture limit";return;
        }
        long started=System.nanoTime();
        try{
            timer.begin();
            try{detail=draw(event,w,h,target.frameBufferId,target.getColorTextureId(),target.getDepthTextureId())?(effectiveMode()!=mode?"active (fallback to "+effectiveMode()+")":"active"):"no nearby light";}finally{timer.end();}
            cpuMs=cpuMs==0?(System.nanoTime()-started)/1e6:cpuMs*0.95+(System.nanoTime()-started)/1e6*0.05;
        }catch(RuntimeException|LinkageError e){
            failed=true;detail="failed: "+e.getClass().getSimpleName();
            LOG.warn("IndustrialLight surface pass disabled; vanilla lighting retained",e);
            release();
        }
    }
    private static boolean draw(RenderLevelStageEvent e,int w,int h,int main,int sceneColorTexture,int depth){
        var cam=e.getCamera().getPosition();
        BlockPos at=BlockPos.containing(cam);
        Matrix4f vp=new Matrix4f(e.getProjectionMatrix()).mul(e.getModelViewMatrix());
        Matrix4f inv=new Matrix4f(vp).invert();
        if(!inv.isFinite())throw new IllegalStateException("Invalid inverse view projection");
        // Preserve the GL state we actually modify, including per-unit texture and sampler bindings.
        try(MemoryStack stack=MemoryStack.stackPush()){
            int draw=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING),read=glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
            int oldProgram=glGetInteger(GL_CURRENT_PROGRAM),oldVao=glGetInteger(GL_VERTEX_ARRAY_BINDING);
            int active=glGetInteger(GL_ACTIVE_TEXTURE),unpack=glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
            boolean samplerObjects=GL.getCapabilities().OpenGL33||GL.getCapabilities().GL_ARB_sampler_objects;
            int[] tex2d=new int[10],tex3d=new int[10],samplers=new int[10];
            for(int i=0;i<10;i++){glActiveTexture(GL_TEXTURE0+i);tex2d[i]=glGetInteger(GL_TEXTURE_BINDING_2D);tex3d[i]=glGetInteger(GL_TEXTURE_BINDING_3D);if(samplerObjects)samplers[i]=glGetInteger(org.lwjgl.opengl.GL33C.GL_SAMPLER_BINDING);}
            var viewport=stack.mallocInt(4);var polygon=stack.mallocInt(2);var mask=stack.malloc(4);var mask1=stack.malloc(4);var mask2=stack.malloc(4);var mask3=stack.malloc(4);
            glGetIntegerv(GL_VIEWPORT,viewport);glGetIntegerv(GL_POLYGON_MODE,polygon);glGetBooleani_v(GL_COLOR_WRITEMASK,0,mask);glGetBooleani_v(GL_COLOR_WRITEMASK,1,mask1);glGetBooleani_v(GL_COLOR_WRITEMASK,2,mask2);glGetBooleani_v(GL_COLOR_WRITEMASK,3,mask3);
            boolean blend=glIsEnabledi(GL_BLEND,0),blend1=glIsEnabledi(GL_BLEND,1),blend2=glIsEnabledi(GL_BLEND,2),blend3=glIsEnabledi(GL_BLEND,3);boolean[] enabled=new boolean[CAPS.length];
            for(int i=0;i<CAPS.length;i++)enabled[i]=glIsEnabled(CAPS[i]);
            try{
                glActiveTexture(GL_TEXTURE2);
                volume.update(at.getX()>>4,at.getY()>>4,at.getZ()>>4,ClientField.snapshot());
                if(volume.sections()==0)return false;
                if(needsGeometry()){
                    glActiveTexture(GL_TEXTURE3);
                    geometry.update(at.getX()>>4,at.getY()>>4,at.getZ()>>4,scene.snapshot(),scene.revision());
                }
                if(tracingMode()&&pbrEnabled){
                    glActiveTexture(GL_TEXTURE6);materialIds.update(at.getX()>>4,at.getY()>>4,at.getZ()>>4,scene.materials(),scene.revision());
                    glActiveTexture(GL_TEXTURE7);scene.atlas.upload();
                }else{materialIds.close();scene.atlas.close();}
                ensureProgram();
                glActiveTexture(GL_TEXTURE0);glBindBuffer(GL_PIXEL_UNPACK_BUFFER,0);
                ensureTarget(w,h);
                for(int cap:CAPS)glDisable(cap);
                glDisablei(GL_BLEND,0);glDisablei(GL_BLEND,1);glDisablei(GL_BLEND,2);glDisablei(GL_BLEND,3);glColorMaski(3,true,true,true,true);glColorMaski(2,true,true,true,true);glColorMaski(0,true,true,true,true);glColorMaski(1,true,true,true,true);glPolygonMode(GL_FRONT_AND_BACK,GL_FILL);
                for(int i=0;i<10;i++)if(samplerObjects)org.lwjgl.opengl.GL33C.glBindSampler(i,0);
                glBindVertexArray(vao);
                glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,sceneColorTexture);
                glActiveTexture(GL_TEXTURE1);glBindTexture(GL_TEXTURE_2D,depth);
                glActiveTexture(GL_TEXTURE2);glBindTexture(GL_TEXTURE_3D,volume.texture);
                glActiveTexture(GL_TEXTURE3);glBindTexture(GL_TEXTURE_3D,needsGeometry()?geometry.texture:volume.texture);
                int selectedEffects=effectiveMode()==Mode.PATH?pathProgram:traceProgram;
                boolean traced=useTrace()&&selectedEffects!=0;
                if(traced){
                    try{
                    effectsTimer.begin();
                    // Allocate private textures on unit 4; keep scene color and depth untouched.
                    glActiveTexture(GL_TEXTURE4);effects.ensure(w,h,effectiveMode()==Mode.PATH);effects.bind();
                    program=selectedEffects;glUseProgram(program);
                    commonUniforms(stack,inv,cam,w,h);
                    glActiveTexture(GL_TEXTURE4);glBindTexture(GL_TEXTURE_2D,effects.previousTexture());
                    glUniform1i(loc("history"),4);
                    glActiveTexture(GL_TEXTURE8);glBindTexture(GL_TEXTURE_2D,effects.previousNormal());
                    glUniform1i(loc("normalHistory"),8);
                    if(effectiveMode()==Mode.PATH){
                        glActiveTexture(GL_TEXTURE9);glBindTexture(GL_TEXTURE_2D,effects.previousPath());
                        glUniform1i(loc("pathHistory"),9);glUniform1i(loc("adaptiveSampling"),adaptiveSampling&&temporalEnabled?1:0);
                    }
                    glActiveTexture(GL_TEXTURE6);glBindTexture(GL_TEXTURE_3D,materialIds.texture!=0?materialIds.texture:volume.texture);
                    glActiveTexture(GL_TEXTURE7);glBindTexture(GL_TEXTURE_2D,scene.atlas.texture!=0?scene.atlas.texture:sceneColorTexture);
                    glUniform1i(loc("materialIds"),6);glUniform1i(loc("pbrAtlas"),7);
                    glUniform1i(loc("pbrEnabled"),pbrEnabled&&materialIds.texture!=0&&scene.atlas.texture!=0?1:0);
                    glUniform1i(loc("pathMode"),effectiveMode()==Mode.PATH?1:0);glUniform1i(loc("pathBounces"),quality.bounces);
                    glUniform1i(loc("diffuseCache"),diffuseCache&&adaptiveSampling&&temporalEnabled?1:0);
                    boolean history=temporalEnabled&&effects.reusable(cam,volume.uploads,geometry.uploads+materialIds.uploads+scene.atlas.revision());
                    glUniform1i(loc("historyValid"),history?1:0);
                    glUniform1i(loc("bloomEnabled"),bloomEnabled?1:0);
                    glUniformMatrix4fv(loc("previousViewProjection"),false,effects.previous.get(stack.mallocFloat(16)));
                    Vec3 delta=cam.subtract(effects.previousCamera);
                    glUniform3f(loc("cameraDelta"),(float)delta.x,(float)delta.y,(float)delta.z);
                    glUniform2i(loc("effectExtent"),effects.width,effects.height);
                    glUniform1i(loc("frameIndex"),temporalEnabled?effects.frame:0);
                    glUniform1i(loc("rayCount"),quality.rays);glUniform1f(loc("rayRange"),quality.range);
                    glDrawArrays(GL_TRIANGLES,0,3);
                    effects.finish(vp,cam,volume.uploads,geometry.uploads+materialIds.uploads+scene.atlas.revision());
                    if(bloomEnabled&&bloomProgram!=0){
                        effects.bindBlur();program=bloomProgram;glUseProgram(program);
                        glActiveTexture(GL_TEXTURE5);glBindTexture(GL_TEXTURE_2D,effects.glow);glUniform1i(loc("glow"),5);
                        glDrawArrays(GL_TRIANGLES,0,3);
                    }
                    }catch(RuntimeException|LinkageError failure){
                        traced=false;if(effectiveMode()==Mode.PATH)pathFailed=true;else traceFailed=true;effects.close();
                        LOG.warn("IndustrialLight half-resolution effects failed; keeping surface composite",failure);
                    }finally{effectsTimer.end();}
                }
                if(!traced){if(effects.width!=0)effects.close();else effects.invalidate();effectsTimer.close();}
                boolean fogged=useFog()&&fogProgram!=0;
                if(fogged){
                    try{
                        fogTimer.begin();
                        // Units 6 and 9 are free after the reflection/path pass.
                        glActiveTexture(GL_TEXTURE9);fogTargets.ensure(w,h);fogTargets.bind();
                        program=fogProgram;glUseProgram(program);
                        commonUniforms(stack,inv,cam,w,h);
                        glUniform2i(loc("fogExtent"),fogTargets.width,fogTargets.height);
                        glUniform1i(loc("fogSteps"),quality.fog);
                        glUniform1f(loc("fogDensity"),fogDensity);glUniform1f(loc("fogStrength"),fogStrength);
                        glUniform1f(loc("fogAnisotropy"),fogAnisotropy);glUniform1f(loc("fogRange"),fogRange);
                        glDrawArrays(GL_TRIANGLES,0,3);
                        fogDetail="active";
                    }catch(RuntimeException|LinkageError failure){
                        fogged=false;fogFailed=true;fogTargets.close();fogDetail="failed";
                        LOG.warn("IndustrialLight cinematic fog disabled; surface and path retained",failure);
                    }finally{fogTimer.end();}
                }else{fogTargets.close();fogTimer.close();fogDetail=fogFailed?"failed":"off";}
                compositeTimer.begin();
                glBindFramebuffer(GL_FRAMEBUFFER,fbo);glViewport(0,0,w,h);
                program=compatProgram;glUseProgram(program);
                commonUniforms(stack,inv,cam,w,h);
                glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,sceneColorTexture);
                glUniform1i(loc("sceneColor"),0);
                glActiveTexture(GL_TEXTURE4);glBindTexture(GL_TEXTURE_2D,traced?effects.previousTexture():sceneColorTexture);
                glActiveTexture(GL_TEXTURE5);glBindTexture(GL_TEXTURE_2D,traced?effects.blurredGlow:sceneColorTexture);
                glUniform1i(loc("effects"),4);glUniform1i(loc("bloom"),5);
                glActiveTexture(GL_TEXTURE8);glBindTexture(GL_TEXTURE_2D,traced?effects.previousNormal():sceneColorTexture);glUniform1i(loc("effectNormals"),8);
                glUniform1i(loc("hasEffects"),traced?1:0);glUniform1i(loc("hasBloom"),traced&&bloomEnabled&&bloomProgram!=0?1:0);
                glActiveTexture(GL_TEXTURE9);glBindTexture(GL_TEXTURE_2D,fogged?fogTargets.color:sceneColorTexture);
                glActiveTexture(GL_TEXTURE6);glBindTexture(GL_TEXTURE_2D,fogged?fogTargets.depth:sceneColorTexture);
                glUniform1i(loc("fogColor"),9);glUniform1i(loc("fogDepthTexture"),6);
                glUniform1i(loc("hasFog"),fogged?1:0);glUniform1f(loc("fogRange"),fogRange);
                glUniform1i(loc("hasGeometry"),needsGeometry()&&geometry.texture!=0?1:0);
                glUniform1i(loc("surfaceMode"),effectiveMode().ordinal());
                glDrawArrays(GL_TRIANGLES,0,3);
                // No sampling a color/depth attachment of the current draw framebuffer.
                glBindFramebuffer(GL_READ_FRAMEBUFFER,fbo);glBindFramebuffer(GL_DRAW_FRAMEBUFFER,main);
                glBlitFramebuffer(0,0,w,h,0,0,w,h,GL_COLOR_BUFFER_BIT,GL_NEAREST);
                compositeTimer.end();
                return true;
            }finally{
                compositeTimer.end();
                glUseProgram(oldProgram);glBindVertexArray(oldVao);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER,draw);glBindFramebuffer(GL_READ_FRAMEBUFFER,read);
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER,unpack);
                for(int i=0;i<10;i++){glActiveTexture(GL_TEXTURE0+i);glBindTexture(GL_TEXTURE_2D,tex2d[i]);glBindTexture(GL_TEXTURE_3D,tex3d[i]);if(samplerObjects)org.lwjgl.opengl.GL33C.glBindSampler(i,samplers[i]);}
                glActiveTexture(active);glViewport(viewport.get(0),viewport.get(1),viewport.get(2),viewport.get(3));
                glPolygonMode(GL_FRONT_AND_BACK,polygon.get(0));glColorMaski(0,mask.get(0)!=0,mask.get(1)!=0,mask.get(2)!=0,mask.get(3)!=0);
                if(blend)glEnablei(GL_BLEND,0);else glDisablei(GL_BLEND,0);
                glColorMaski(1,mask1.get(0)!=0,mask1.get(1)!=0,mask1.get(2)!=0,mask1.get(3)!=0);
                if(blend1)glEnablei(GL_BLEND,1);else glDisablei(GL_BLEND,1);
                glColorMaski(2,mask2.get(0)!=0,mask2.get(1)!=0,mask2.get(2)!=0,mask2.get(3)!=0);
                if(blend2)glEnablei(GL_BLEND,2);else glDisablei(GL_BLEND,2);
                glColorMaski(3,mask3.get(0)!=0,mask3.get(1)!=0,mask3.get(2)!=0,mask3.get(3)!=0);
                if(blend3)glEnablei(GL_BLEND,3);else glDisablei(GL_BLEND,3);
                for(int i=0;i<CAPS.length;i++)if(enabled[i])glEnable(CAPS[i]);else glDisable(CAPS[i]);
            }
        }
    }
    private static void commonUniforms(MemoryStack stack,Matrix4f inv,Vec3 cam,int w,int h){
        glUniform1i(loc("sceneDepth"),1);glUniform1i(loc("field"),2);glUniform1i(loc("geometry"),3);
        glUniformMatrix4fv(loc("inverseViewProjection"),false,inv.get(stack.mallocFloat(16)));
        glUniform3f(loc("cameraLocal"),(float)(cam.x-volume.x*16.0),(float)(cam.y-volume.y*16.0),(float)(cam.z-volume.z*16.0));
        glUniform2i(loc("extent"),w,h);glUniform3i(loc("volumeOffset"),volume.offsetX(),volume.offsetY(),volume.offsetZ());
    }
    private static int loc(String name){return uniforms.computeIfAbsent(program,k->new java.util.HashMap<>()).computeIfAbsent(name,k->glGetUniformLocation(program,k));}
    private static int compile(int type,String src){
        int shader=glCreateShader(type);
        try{
            glShaderSource(shader,src);glCompileShader(shader);
            if(glGetShaderi(shader,GL_COMPILE_STATUS)==GL_FALSE)throw new IllegalStateException(glGetShaderInfoLog(shader));
            return shader;
        }catch(RuntimeException|Error x){glDeleteShader(shader);throw x;}
    }
    private static void ensureProgram(){
        if(compatProgram==0){
            compatProgram=link(SurfaceShader.FRAGMENT,false);
            if(vao==0)vao=glGenVertexArrays();
        }
        if(useTrace()&&effectiveMode()==Mode.PATH&&pathProgram==0){
            try{pathProgram=link(EffectsShader.PATH,true);}
            catch(RuntimeException|LinkageError failure){pathFailed=true;effects.close();LOG.warn("IndustrialLight path program failed; using trace",failure);}
        }
        if(useTrace()&&effectiveMode()==Mode.TRACE&&traceProgram==0){
            try{traceProgram=link(EffectsShader.FRAGMENT,true);}
            catch(RuntimeException|LinkageError failure){
                traceFailed=true;effects.close();
                LOG.warn("IndustrialLight effects shader failed; using surface composite only",failure);
            }
        }
        if(useTrace()&&bloomEnabled&&bloomProgram==0){
            try{bloomProgram=link(BloomShader.FRAGMENT,false);}catch(RuntimeException|LinkageError failure){bloomEnabled=false;LOG.warn("IndustrialLight bloom unavailable",failure);}
        }
        if(useFog()&&fogProgram==0){
            try{fogProgram=link(CinematicFogShader.FRAGMENT,false);}
            catch(RuntimeException|LinkageError failure){fogFailed=true;fogDetail="compile failed";LOG.warn("IndustrialLight cinematic fog shader unavailable",failure);}
        }
        program=compatProgram;
    }
    private static int link(String fragment,boolean tracing){
        int v=0,f=0,p=0;
        try{
            v=compile(GL_VERTEX_SHADER,VERTEX);f=compile(GL_FRAGMENT_SHADER,fragment);
            p=glCreateProgram();glAttachShader(p,v);glAttachShader(p,f);
            glBindFragDataLocation(p,0,"result");
            if(tracing){glBindFragDataLocation(p,1,"emission");glBindFragDataLocation(p,2,"normalData");glBindFragDataLocation(p,3,"pathData");}
            else glBindFragDataLocation(p,1,"fogDepth");
            glLinkProgram(p);
            if(glGetProgrami(p,GL_LINK_STATUS)==GL_FALSE)throw new IllegalStateException(glGetProgramInfoLog(p));
            int linked=p;p=0;
            LOG.info("IndustrialLight GLSL 150 {} linked",tracing?"HALF_RES_EFFECTS":"SURFACE_COMPOSITE");
            return linked;
        }finally{if(v!=0)glDeleteShader(v);if(f!=0)glDeleteShader(f);if(p!=0)glDeleteProgram(p);}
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
    private static void releaseBuffers(){
        deleteTarget();effects.close();fogTargets.close();fogTimer.close();volume.close();geometry.close();materialIds.close();scene.atlas.close();timer.close();effectsTimer.close();compositeTimer.close();cpuMs=0;
    }
    private static void release(){
        releaseBuffers();
        if(vao!=0)glDeleteVertexArrays(vao);if(compatProgram!=0)glDeleteProgram(compatProgram);if(traceProgram!=0)glDeleteProgram(traceProgram);if(bloomProgram!=0)glDeleteProgram(bloomProgram);if(pathProgram!=0)glDeleteProgram(pathProgram);if(fogProgram!=0)glDeleteProgram(fogProgram);
        vao=program=compatProgram=traceProgram=pathProgram=bloomProgram=fogProgram=0;uniforms.clear();cpuMs=0;
    }
}

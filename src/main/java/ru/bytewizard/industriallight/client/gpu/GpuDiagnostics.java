package ru.bytewizard.industriallight.client.gpu;

import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.GL;
import org.slf4j.Logger;
import java.util.Locale;
import static org.lwjgl.opengl.GL32C.*;

/** All calls execute on Minecraft's existing render thread and current GL context. */
public final class GpuDiagnostics {
    private static final Logger LOG=LogUtils.getLogger();
    private static boolean requested=!Boolean.getBoolean("industriallight.skipGpuTest");
    private static String status="GPU test pending";
    private static boolean fieldReady,traceReady;
    public static boolean traceReady(){return traceReady;}
    public static boolean fieldReady(){return fieldReady;}
    private GpuDiagnostics(){}
    public static void request(){requested=true;}
    public static String status(){return status;}
    public static void runIfRequested(){
        if(!requested)return;requested=false;fieldReady=false;traceReady=false;
        try{
            var caps=GL.getCapabilities();
            String vendor=glGetString(GL_VENDOR),renderer=glGetString(GL_RENDERER),version=glGetString(GL_VERSION),glsl=glGetString(GL_SHADING_LANGUAGE_VERSION);
            LOG.info("IndustrialLight GPU: vendor={}, renderer={}, GL={}, GLSL={}, texture3D={}, arrayLayers={}, textureUnits={}, colorAttachments={}, compute={}, SSBO={}",
                vendor,renderer,version,glsl,glGetInteger(GL_MAX_3D_TEXTURE_SIZE),glGetInteger(GL_MAX_ARRAY_TEXTURE_LAYERS),
                glGetInteger(GL_MAX_TEXTURE_IMAGE_UNITS),glGetInteger(GL_MAX_COLOR_ATTACHMENTS),
                caps.OpenGL43||caps.GL_ARB_compute_shader,caps.OpenGL43||caps.GL_ARB_shader_storage_buffer_object);
            if(!caps.OpenGL32){status="Safe mode: OpenGL 3.2 unavailable";LOG.warn(status);return;}
            boolean rgba8=GpuSelfTest.test(GL_RGBA8);
            boolean hdr=rgba8&&GpuSelfTest.test(GL_RGBA16F);
            boolean field=hdr&&GpuSelfTest.testField();
            status=String.format(Locale.ROOT,"%s; GLSL 150 RGBA8=%s, RGBA16F=%s, R32UI 3D field=%s; %s",renderer,rgba8?"PASS":"FAIL",hdr?"PASS":"FAIL",hdr?(field?"PASS":"FAIL"):"SKIPPED",
                field?"HDR field candidate":hdr?"HDR only; field alternative required":rgba8?"RGBA8 fallback":"vanilla lighting fallback");
            fieldReady=field;
            traceReady=field&&GpuSelfTest.testTrace();
            status+="; Voxel DDA="+(field?(traceReady?"PASS":"FAIL"):"SKIPPED")+"; Compute/SSBO="+ComputeProbe.run();
            LOG.info("IndustrialLight GPU: {}",status);
            var player=net.minecraft.client.Minecraft.getInstance().player;
            if(player!=null)player.displayClientMessage(net.minecraft.network.chat.Component.literal("[Industrial Light] "+status),false);
        }catch(RuntimeException|LinkageError e){
            status="Safe mode: "+e.getClass().getSimpleName();
            LOG.warn("IndustrialLight GPU probe failed; vanilla light rendering remains available",e);
        }
    }
}

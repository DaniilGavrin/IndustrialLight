package ru.bytewizard.industriallight.client.gpu;

import com.mojang.logging.LogUtils;
import org.lwjgl.system.MemoryStack;
import java.nio.*;
import static org.lwjgl.opengl.GL32C.*;

/** Tiny isolated GLSL 150 draw/readback. No changes to the Minecraft framebuffer or shader objects.
 * Not a guarantee against native driver crashes. Never loops or waits on an unbounded GPU workload.
 */
final class GpuSelfTest {
    private static final String VERTEX="""
        #version 150
        void main() {
            vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
            gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
        }
        """;
    private static final String FRAGMENT="""
        #version 150
        out vec4 result;
        void main() {
            vec3 c = vec3(0.25, 0.5, 0.75);
            result = vec4(c, 1.0);
        }
        """;
    private static final int[] DISABLED={GL_BLEND,GL_DEPTH_TEST,GL_STENCIL_TEST,GL_SCISSOR_TEST,GL_CULL_FACE,GL_DITHER,
        GL_FRAMEBUFFER_SRGB,GL_COLOR_LOGIC_OP,GL_RASTERIZER_DISCARD,GL_SAMPLE_ALPHA_TO_COVERAGE,GL_SAMPLE_COVERAGE};
    private GpuSelfTest(){}
    private static int compile(int type,String source){
        int shader=glCreateShader(type);
        try{
            glShaderSource(shader,source);glCompileShader(shader);
            if(glGetShaderi(shader,GL_COMPILE_STATUS)==GL_FALSE)throw new IllegalStateException(glGetShaderInfoLog(shader));
            return shader;
        }catch(RuntimeException|Error e){glDeleteShader(shader);throw e;}
    }
    static boolean test(int format){
        try(MemoryStack stack=MemoryStack.stackPush()){
            // Capture before touching anything, including pixel transfer buffer bindings.
            int draw=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING),read=glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
            int program=glGetInteger(GL_CURRENT_PROGRAM),vao=glGetInteger(GL_VERTEX_ARRAY_BINDING);
            int tex=glGetInteger(GL_TEXTURE_BINDING_2D),pack=glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING),unpack=glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
            int alignment=glGetInteger(GL_PACK_ALIGNMENT),rowLength=glGetInteger(GL_PACK_ROW_LENGTH);
            int skipRows=glGetInteger(GL_PACK_SKIP_ROWS),skipPixels=glGetInteger(GL_PACK_SKIP_PIXELS),swap=glGetInteger(GL_PACK_SWAP_BYTES);
            IntBuffer viewport=stack.mallocInt(4),polygon=stack.mallocInt(2);
            ByteBuffer mask=stack.malloc(4);
            glGetIntegerv(GL_VIEWPORT,viewport);glGetIntegerv(GL_POLYGON_MODE,polygon);glGetBooleanv(GL_COLOR_WRITEMASK,mask);
            boolean[] enabled=new boolean[DISABLED.length];
            for(int i=0;i<enabled.length;i++)enabled[i]=glIsEnabled(DISABLED[i]);
            int vs=0,fs=0,p=0,v=0,t=0,f=0;
            try{
                vs=compile(GL_VERTEX_SHADER,VERTEX);fs=compile(GL_FRAGMENT_SHADER,FRAGMENT);
                p=glCreateProgram();glAttachShader(p,vs);glAttachShader(p,fs);
                glBindFragDataLocation(p,0,"result");glLinkProgram(p);
                if(glGetProgrami(p,GL_LINK_STATUS)==GL_FALSE)throw new IllegalStateException(glGetProgramInfoLog(p));
                v=glGenVertexArrays();t=glGenTextures();f=glGenFramebuffers();
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER,0);glBindBuffer(GL_PIXEL_PACK_BUFFER,0);
                glBindTexture(GL_TEXTURE_2D,t);
                glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
                glTexImage2D(GL_TEXTURE_2D,0,format,2,2,0,GL_RGBA,GL_FLOAT,(ByteBuffer)null);
                glBindFramebuffer(GL_FRAMEBUFFER,f);
                glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,t,0);
                glDrawBuffer(GL_COLOR_ATTACHMENT0);glReadBuffer(GL_COLOR_ATTACHMENT0);
                if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)return false;
                for(int cap:DISABLED)glDisable(cap);
                glColorMask(true,true,true,true);glPolygonMode(GL_FRONT_AND_BACK,GL_FILL);glViewport(0,0,2,2);
                glUseProgram(p);glBindVertexArray(v);
                glClearBufferfv(GL_COLOR,0,stack.floats(0f,0f,0f,0f));
                glDrawArrays(GL_TRIANGLES,0,3);
                glPixelStorei(GL_PACK_ALIGNMENT,1);glPixelStorei(GL_PACK_ROW_LENGTH,0);
                glPixelStorei(GL_PACK_SKIP_ROWS,0);glPixelStorei(GL_PACK_SKIP_PIXELS,0);glPixelStorei(GL_PACK_SWAP_BYTES,0);
                FloatBuffer result=stack.mallocFloat(16);
                glReadPixels(0,0,2,2,GL_RGBA,GL_FLOAT,result);
                float[] expected={.25f,.5f,.75f,1f};
                for(int i=0;i<16;i++)if(!Float.isFinite(result.get(i))||Math.abs(result.get(i)-expected[i%4])>.01f)return false;
                return true;
            }catch(RuntimeException e){
                LogUtils.getLogger().warn("IndustrialLight GLSL smoke test failed for format {}",format,e);return false;
            }finally{
                // Restore the exact previous bindings/state; do not touch RenderSystem's cached state.
                glUseProgram(program);glBindVertexArray(vao);glBindTexture(GL_TEXTURE_2D,tex);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER,draw);glBindFramebuffer(GL_READ_FRAMEBUFFER,read);
                glBindBuffer(GL_PIXEL_PACK_BUFFER,pack);glBindBuffer(GL_PIXEL_UNPACK_BUFFER,unpack);
                glPixelStorei(GL_PACK_ALIGNMENT,alignment);glPixelStorei(GL_PACK_ROW_LENGTH,rowLength);
                glPixelStorei(GL_PACK_SKIP_ROWS,skipRows);glPixelStorei(GL_PACK_SKIP_PIXELS,skipPixels);glPixelStorei(GL_PACK_SWAP_BYTES,swap);
                glViewport(viewport.get(0),viewport.get(1),viewport.get(2),viewport.get(3));
                glPolygonMode(GL_FRONT_AND_BACK,polygon.get(0));
                glColorMask(mask.get(0)!=0,mask.get(1)!=0,mask.get(2)!=0,mask.get(3)!=0);
                for(int i=0;i<enabled.length;i++){if(enabled[i])glEnable(DISABLED[i]);else glDisable(DISABLED[i]);}
                if(f!=0)glDeleteFramebuffers(f);if(t!=0)glDeleteTextures(t);if(v!=0)glDeleteVertexArrays(v);
                if(p!=0)glDeleteProgram(p);if(fs!=0)glDeleteShader(fs);if(vs!=0)glDeleteShader(vs);
            }
        }
    }
}

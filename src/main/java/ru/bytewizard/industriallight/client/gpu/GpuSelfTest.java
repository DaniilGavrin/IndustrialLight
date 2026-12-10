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
    private static final String FIELD_FRAGMENT="""
        #version 150
        uniform usampler3D lightField;
        out vec4 result;
        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy);
            uint v = texelFetch(lightField, ivec3(p, (p.x+p.y)&1), 0).r;
            result = vec4(float((v>>16u)&255u)/255.0, float((v>>8u)&255u)/255.0,
                          float(v&255u)/255.0, float(v>>24u)/15.0);
        }
        """;
    private static final String TRACE_FRAGMENT="""
        #version 150
        #define IL_TRACE 1
        uniform usampler3D field;
        uniform usampler3D geometry;
        uniform ivec3 volumeOffset;
        uniform float rayRange;
        out vec4 result;
        """+VoxelTraceGlsl.FUNCTIONS+"""
        void main(){
            int pixel=int(gl_FragCoord.x)+2*int(gl_FragCoord.y);
            vec3 origin=vec3(0.5,float(pixel)+0.5,0.5);
            vec3 dir=vec3(1,0,0);
            if(pixel==1){origin.x=3.5;dir.x=-1.0;}
            if(pixel==3){origin=vec3(.5,2.5,1.5);dir=vec3(0,1,0);}
            result=vec4(traceRay(origin,dir),1.0);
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
    private static final int[] DISABLED={GL_DEPTH_TEST,GL_STENCIL_TEST,GL_SCISSOR_TEST,GL_CULL_FACE,GL_DITHER,
        GL_FRAMEBUFFER_SRGB,GL_COLOR_LOGIC_OP,GL_RASTERIZER_DISCARD,GL_SAMPLE_ALPHA_TO_COVERAGE,GL_SAMPLE_COVERAGE};
    private static final int[] UNPACK={GL_UNPACK_ALIGNMENT,GL_UNPACK_ROW_LENGTH,GL_UNPACK_IMAGE_HEIGHT,GL_UNPACK_SKIP_ROWS,GL_UNPACK_SKIP_PIXELS,GL_UNPACK_SKIP_IMAGES,GL_UNPACK_SWAP_BYTES};
    private static final int[] FIELD={0x0f4080bf,0x0b102030,0x08010203,0x04ff8040,0x01223344,0x0700ff80,0x0cfe3020,0x00000000};
    private static int[] traceData(){
        int[] data=new int[64];
        put(data,1,0,0,0x03ff0000);put(data,2,0,0,0x04ffffff);put(data,3,0,0,0xc9ffffff);
        put(data,3,1,0,0x04ffffff);put(data,2,1,0,0xc900ff00);
        put(data,1,2,0,0x02000000);put(data,2,2,0,0xc9ffffff);
        put(data,0,3,1,0x010000ff);
        return data;
    }
    private static void put(int[] data,int x,int y,int z,int value){data[(((y+2)%4)*4+(z+3)%4)*4+(x+1)%4]=value;}
    private static float[] traceExpected(int pixel){
        return switch(pixel){case 0->new float[]{.93f/1.75f,.08f/1.75f,.08f/1.75f,1};case 1->new float[]{0,1f/1.03f,0,1};case 3->new float[]{0,0,1,1};default->new float[]{0,0,0,1};};
    }
    private GpuSelfTest(){}
    private static int compile(int type,String source){
        int shader=glCreateShader(type);
        try{
            glShaderSource(shader,source);glCompileShader(shader);
            if(glGetShaderi(shader,GL_COMPILE_STATUS)==GL_FALSE)throw new IllegalStateException(glGetShaderInfoLog(shader));
            return shader;
        }catch(RuntimeException|Error e){glDeleteShader(shader);throw e;}
    }
    static boolean test(int format){return test(format,0);}
    static boolean testField(){return test(GL_RGBA16F,1);}
    static boolean testTrace(){return test(GL_RGBA16F,2);}
    private static boolean test(int format,int mode){
        boolean fieldTest=mode!=0,traceTest=mode==2;
        try(MemoryStack stack=MemoryStack.stackPush()){
            // Capture before touching anything, including pixel transfer buffer bindings.
            int draw=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING),read=glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
            int program=glGetInteger(GL_CURRENT_PROGRAM),vao=glGetInteger(GL_VERTEX_ARRAY_BINDING);
            int tex=glGetInteger(GL_TEXTURE_BINDING_2D),pack=glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING),unpack=glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
            int texture3d=glGetInteger(GL_TEXTURE_BINDING_3D),unit=glGetInteger(GL_ACTIVE_TEXTURE)-GL_TEXTURE0;
            boolean hasSampler=org.lwjgl.opengl.GL.getCapabilities().OpenGL33||org.lwjgl.opengl.GL.getCapabilities().GL_ARB_sampler_objects;
            int sampler=hasSampler?glGetInteger(org.lwjgl.opengl.GL33C.GL_SAMPLER_BINDING):0;
            int[] unpackState=new int[UNPACK.length];for(int i=0;i<UNPACK.length;i++)unpackState[i]=glGetInteger(UNPACK[i]);
            int alignment=glGetInteger(GL_PACK_ALIGNMENT),rowLength=glGetInteger(GL_PACK_ROW_LENGTH);
            int skipRows=glGetInteger(GL_PACK_SKIP_ROWS),skipPixels=glGetInteger(GL_PACK_SKIP_PIXELS),swap=glGetInteger(GL_PACK_SWAP_BYTES);
            IntBuffer viewport=stack.mallocInt(4),polygon=stack.mallocInt(2);
            ByteBuffer mask=stack.malloc(4);
            glGetIntegerv(GL_VIEWPORT,viewport);glGetIntegerv(GL_POLYGON_MODE,polygon);glGetBooleani_v(GL_COLOR_WRITEMASK,0,mask);
            boolean blend=glIsEnabledi(GL_BLEND,0);
            boolean[] enabled=new boolean[DISABLED.length];
            for(int i=0;i<enabled.length;i++)enabled[i]=glIsEnabled(DISABLED[i]);
            int vs=0,fs=0,p=0,v=0,t=0,f=0,volume=0;
            try{
                vs=compile(GL_VERTEX_SHADER,VERTEX);fs=compile(GL_FRAGMENT_SHADER,traceTest?TRACE_FRAGMENT:fieldTest?FIELD_FRAGMENT:FRAGMENT);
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
                if(fieldTest){
                    volume=glGenTextures();glBindTexture(GL_TEXTURE_3D,volume);
                    if(hasSampler)org.lwjgl.opengl.GL33C.glBindSampler(unit,0);
                    glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
                    glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MAX_LEVEL,0);
                    for(int i=0;i<UNPACK.length;i++)glPixelStorei(UNPACK[i],i==0?1:0);
                    int side=traceTest?4:2;
                    glTexImage3D(GL_TEXTURE_3D,0,GL_R32UI,side,side,side,0,GL_RED_INTEGER,GL_UNSIGNED_INT,stack.ints(traceTest?traceData():FIELD));
                }
                for(int cap:DISABLED)glDisable(cap);
                glDisablei(GL_BLEND,0);glColorMaski(0,true,true,true,true);glPolygonMode(GL_FRONT_AND_BACK,GL_FILL);glViewport(0,0,2,2);
                glUseProgram(p);glBindVertexArray(v);
                if(traceTest){
                    glUniform1i(glGetUniformLocation(p,"field"),unit);glUniform1i(glGetUniformLocation(p,"geometry"),unit);
                    glUniform3i(glGetUniformLocation(p,"volumeOffset"),1,2,3);glUniform1f(glGetUniformLocation(p,"rayRange"),3f);
                }else if(fieldTest)glUniform1i(glGetUniformLocation(p,"lightField"),unit);
                glClearBufferfv(GL_COLOR,0,stack.floats(0f,0f,0f,0f));
                glDrawArrays(GL_TRIANGLES,0,3);
                glPixelStorei(GL_PACK_ALIGNMENT,1);glPixelStorei(GL_PACK_ROW_LENGTH,0);
                glPixelStorei(GL_PACK_SKIP_ROWS,0);glPixelStorei(GL_PACK_SKIP_PIXELS,0);glPixelStorei(GL_PACK_SWAP_BYTES,0);
                FloatBuffer result=stack.mallocFloat(16);
                for(int i=0;i<16;i++)result.put(i,Float.NaN);
                glReadPixels(0,0,2,2,GL_RGBA,GL_FLOAT,result);
                for(int pixel=0;pixel<4;pixel++){
                    int x=pixel%2,y=pixel/2,value=FIELD[pixel+4*((x+y)&1)];
                    float[] expected=traceTest?traceExpected(pixel):fieldTest?new float[]{((value>>>16)&255)/255f,((value>>>8)&255)/255f,(value&255)/255f,(value>>>24)/15f}:new float[]{.25f,.5f,.75f,1f};
                    for(int i=0;i<4;i++){float actual=result.get(4*pixel+i);if(!Float.isFinite(actual)||Math.abs(actual-expected[i])>.01f)return false;}
                }
                return true;
            }catch(RuntimeException e){
                LogUtils.getLogger().warn("IndustrialLight GLSL smoke test failed for format {}",format,e);return false;
            }finally{
                // Restore the exact previous bindings/state; do not touch RenderSystem's cached state.
                glUseProgram(program);glBindVertexArray(vao);glBindTexture(GL_TEXTURE_2D,tex);
                if(fieldTest){glBindTexture(GL_TEXTURE_3D,texture3d);if(hasSampler)org.lwjgl.opengl.GL33C.glBindSampler(unit,sampler);for(int i=0;i<UNPACK.length;i++)glPixelStorei(UNPACK[i],unpackState[i]);}
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER,draw);glBindFramebuffer(GL_READ_FRAMEBUFFER,read);
                glBindBuffer(GL_PIXEL_PACK_BUFFER,pack);glBindBuffer(GL_PIXEL_UNPACK_BUFFER,unpack);
                glPixelStorei(GL_PACK_ALIGNMENT,alignment);glPixelStorei(GL_PACK_ROW_LENGTH,rowLength);
                glPixelStorei(GL_PACK_SKIP_ROWS,skipRows);glPixelStorei(GL_PACK_SKIP_PIXELS,skipPixels);glPixelStorei(GL_PACK_SWAP_BYTES,swap);
                glViewport(viewport.get(0),viewport.get(1),viewport.get(2),viewport.get(3));
                glPolygonMode(GL_FRONT_AND_BACK,polygon.get(0));
                glColorMaski(0,mask.get(0)!=0,mask.get(1)!=0,mask.get(2)!=0,mask.get(3)!=0);
                if(blend)glEnablei(GL_BLEND,0);else glDisablei(GL_BLEND,0);
                for(int i=0;i<enabled.length;i++){if(enabled[i])glEnable(DISABLED[i]);else glDisable(DISABLED[i]);}
                if(f!=0)glDeleteFramebuffers(f);if(t!=0)glDeleteTextures(t);if(volume!=0)glDeleteTextures(volume);if(v!=0)glDeleteVertexArrays(v);
                if(p!=0)glDeleteProgram(p);if(fs!=0)glDeleteShader(fs);if(vs!=0)glDeleteShader(vs);
            }
        }
    }
}

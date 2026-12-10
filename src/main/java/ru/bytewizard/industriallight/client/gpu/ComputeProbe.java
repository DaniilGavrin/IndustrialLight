package ru.bytewizard.industriallight.client.gpu;

import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.opengl.GL43C.*;

/** A bounded dispatch, integer SSBO write, barrier and CPU readback. Core 4.3 only. */
final class ComputeProbe {
    private static final String SOURCE="""
        #version 430
        layout(local_size_x=8) in;
        layout(std430,binding=0) buffer Result { uint values[]; };
        void main() {
            uint i=gl_GlobalInvocationID.x;
            values[i]=(i*17u+13u)^0x1234u;
        }
        """;
    static String run(){
        if(!GL.getCapabilities().OpenGL43)return "SKIPPED (core GL 4.3 required)";
        int program=glGetInteger(GL_CURRENT_PROGRAM),generic=glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        int indexed=glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,0);
        long start=glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START,0),size=glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE,0);
        int shader=0,p=0,buffer=0;
        try(MemoryStack stack=MemoryStack.stackPush()){
            shader=glCreateShader(GL_COMPUTE_SHADER);glShaderSource(shader,SOURCE);glCompileShader(shader);
            if(glGetShaderi(shader,GL_COMPILE_STATUS)==GL_FALSE)throw new IllegalStateException(glGetShaderInfoLog(shader));
            p=glCreateProgram();glAttachShader(p,shader);glLinkProgram(p);
            if(glGetProgrami(p,GL_LINK_STATUS)==GL_FALSE)throw new IllegalStateException(glGetProgramInfoLog(p));
            buffer=glGenBuffers();glBindBuffer(GL_SHADER_STORAGE_BUFFER,buffer);
            glBufferData(GL_SHADER_STORAGE_BUFFER,stack.ints(0,0,0,0,0,0,0,0),GL_DYNAMIC_COPY);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,buffer);glUseProgram(p);glDispatchCompute(1,1,1);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT|GL_BUFFER_UPDATE_BARRIER_BIT);
            var result=stack.mallocInt(8);
            for(int i=0;i<8;i++)result.put(i,0);
            glGetBufferSubData(GL_SHADER_STORAGE_BUFFER,0,result);
            for(int i=0;i<8;i++)if(result.get(i)!=((i*17+13)^0x1234))return "FAIL (readback)";
            return "PASS";
        }catch(RuntimeException|LinkageError e){
            LogUtils.getLogger().warn("IndustrialLight compute/SSBO probe failed",e);return "FAIL";
        }finally{
            glUseProgram(program);
            if(indexed!=0&&size>0)glBindBufferRange(GL_SHADER_STORAGE_BUFFER,0,indexed,start,size);
            else glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,indexed);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER,generic);
            if(buffer!=0)glDeleteBuffers(buffer);if(p!=0)glDeleteProgram(p);if(shader!=0)glDeleteShader(shader);
        }
    }
}

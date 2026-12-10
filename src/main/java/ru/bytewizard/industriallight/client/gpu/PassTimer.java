package ru.bytewizard.industriallight.client.gpu;

import org.lwjgl.opengl.GL;
import static org.lwjgl.opengl.GL33C.*;

/** Nonblocking timestamp pair. Does not occupy GL_TIME_ELAPSED query state. */
final class PassTimer implements AutoCloseable {
    private int start,end;
    private boolean pending,recording,unsupported;
    private double ms=-1;
    void begin(){
        if(unsupported)return;
        if(!GL.getCapabilities().OpenGL33){unsupported=true;return;}
        if(pending){
            if(glGetQueryObjecti(end,GL_QUERY_RESULT_AVAILABLE)==GL_FALSE
                ||glGetQueryObjecti(start,GL_QUERY_RESULT_AVAILABLE)==GL_FALSE)return;
            long a=glGetQueryObjectui64(start,GL_QUERY_RESULT),b=glGetQueryObjectui64(end,GL_QUERY_RESULT);
            if(b>=a){double sample=(b-a)/1e6;ms=ms<0?sample:ms*.9+sample*.1;}
            pending=false;
        }
        if(start==0){start=glGenQueries();end=glGenQueries();}
        glQueryCounter(start,GL_TIMESTAMP);recording=true;
    }
    void end(){
        if(!recording)return;
        glQueryCounter(end,GL_TIMESTAMP);pending=true;recording=false;
    }
    String status(){return ms<0?"n/a":String.format(java.util.Locale.ROOT,"%.3f ms",ms);}
    public void close(){
        if(start!=0)glDeleteQueries(start);if(end!=0)glDeleteQueries(end);
        start=end=0;pending=recording=false;ms=-1;
    }
}

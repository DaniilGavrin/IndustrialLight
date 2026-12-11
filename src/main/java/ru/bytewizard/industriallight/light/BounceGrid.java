package ru.bytewizard.industriallight.light;

/** Deterministic bounded axis and face-diagonal gather. All values are packed linear RGB plus 0..15 gameplay light.
 * This is a coarse diffuse GI approximation, not a Monte Carlo path tracer.
 * Unknown geometry is opaque and nonreflecting; only free receiver cells can receive light.
 */
public final class BounceGrid {
    private static final int[][] AXES={{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1},
        {1,1,0},{1,-1,0},{-1,1,0},{-1,-1,0},{1,0,1},{1,0,-1},{-1,0,1},{-1,0,-1},
        {0,1,1},{0,1,-1},{0,-1,1},{0,-1,-1}};
    private final int sx,sy,sz;
    public final int[] material,direct;
    public BounceGrid(int sx,int sy,int sz){
        if(sx<=0||sy<=0||sz<=0)throw new IllegalArgumentException("Invalid grid");
        this.sx=sx;this.sy=sy;this.sz=sz;
        int count=Math.multiplyExact(Math.multiplyExact(sx,sy),sz);
        material=new int[count];java.util.Arrays.fill(material,0x02000000);
        direct=new int[count];
    }
    public int index(int x,int y,int z){return (y*sz+z)*sx+x;}
    private boolean inside(int x,int y,int z){return x>=0&&y>=0&&z>=0&&x<sx&&y<sy&&z<sz;}
    public int gather(int index,int[] incoming,int range){
        if(material[index]!=0||range<=0)return 0;
        int x=index%sx,z=index/sx%sz,y=index/(sx*sz);
        double r=0,g=0,b=0;
        for(int[] axis:AXES){
            int previous=index;
            boolean diagonal=Math.abs(axis[0])+Math.abs(axis[1])+Math.abs(axis[2])==2;
            double tr=1,tg=1,tb=1;
            for(int d=1;d<=range;d++){
                int a=x+axis[0]*d,c=y+axis[1]*d,e=z+axis[2]*d;
                if(!inside(a,c,e))break;
                // A diagonal step touches two orthogonal neighbours. Reject if either is
                // occupied/unknown (including glass): conservative, never leak through a corner.
                if(diagonal){
                    int px=a-axis[0],py=c-axis[1],pz=e-axis[2];
                    if(axis[0]!=0&&material[index(px+axis[0],py,pz)]!=0)break;
                    if(axis[1]!=0&&material[index(px,py+axis[1],pz)]!=0)break;
                    if(axis[2]!=0&&material[index(px,py,pz+axis[2])]!=0)break;
                }
                int at=index(a,c,e),m=material[at],kind=(m>>>24)&3;
                if(kind==0){previous=at;continue;}
                if(kind==3){tr*=LightMath.transmission(m,16);tg*=LightMath.transmission(m,8);tb*=LightMath.transmission(m,0);previous=at;continue;}
                if(kind==1){
                    int v=incoming[previous];
                    // Discrete diffuse transfer from the illuminated air adjacent to the hit face.
                    if(v==0)break;
                    double distance=diagonal?d*1.4142135623730951:d;
                    if(distance>range)break;
                    double weight=(diagonal?.14:.32)/(1+.35*(distance-1)*(distance-1));
                    if((m&0x04000000)!=0)weight*=.15;
                    r+=channel(v,16)*albedo(m,16)*weight*tr;
                    g+=channel(v,8)*albedo(m,8)*weight*tg;
                    b+=channel(v,0)*albedo(m,0)*weight*tb;
                }
                break;
            }
        }
        return LightMath.packRadiance(Math.min(.65,r),Math.min(.65,g),Math.min(.65,b));
    }
    /** Geometry-only transport cache for one complete rebuild. The grid's
     * material array must stay immutable while this exists. Each receiver is
     * prepared by its own worker, then reused across subsequent bounces.
     * Glass receivers use the exact original gather (including attenuation).
     * Storage: 18 packed 32-bit links per cell, discarded on commit. */
    public final class Transport {
        private final int range;
        private final int[] links;
        private final byte[] state; // 0 unprepared, 1 cached, 2 original path
        private final double[][] weights;
        public Transport(int range){
            if(material.length>=65535||range<1||range>65535)throw new IllegalArgumentException("transport dimensions");
            this.range=range;links=new int[material.length*AXES.length];state=new byte[material.length];
            weights=new double[2][range+1];
            for(int d=1;d<=range;d++){
                double diagonalDistance=d*1.4142135623730951;
                weights[0][d]=.32/(1+.35*(d-1)*(d-1));
                weights[1][d]=.14/(1+.35*(diagonalDistance-1)*(diagonalDistance-1));
            }
        }
        private void prepare(int index){
            if(material[index]!=0){state[index]=1;return;}
            int x=index%sx,z=index/sx%sz,y=index/(sx*sz);
            int base=index*AXES.length;
            for(int a=0;a<AXES.length;a++){
                int[] axis=AXES[a];int previous=index;
                boolean diagonal=Math.abs(axis[0])+Math.abs(axis[1])+Math.abs(axis[2])==2;
                for(int d=1;d<=range;d++){
                    int px=x+axis[0]*d,py=y+axis[1]*d,pz=z+axis[2]*d;
                    if(!inside(px,py,pz))break;
                    if(diagonal){
                        int qx=px-axis[0],qy=py-axis[1],qz=pz-axis[2];
                        if(axis[0]!=0&&material[index(qx+axis[0],qy,qz)]!=0)break;
                        if(axis[1]!=0&&material[index(qx,qy+axis[1],qz)]!=0)break;
                        if(axis[2]!=0&&material[index(qx,qy,qz+axis[2])]!=0)break;
                    }
                    int at=index(px,py,pz),kind=(material[at]>>>24)&3;
                    if(kind==0){previous=at;continue;}
                    // Don't approximate transparent paths or change their rounding.
                    if(kind==3){state[index]=2;return;}
                    if(kind==1&&(!diagonal||d*1.4142135623730951<=range))
                        links[base+a]=(d<<16)|(previous+1);
                    break;
                }
            }
            state[index]=1;
        }
        public int gather(int index,int[] incoming){
            if(material[index]!=0)return 0;
            if(state[index]==0)prepare(index);
            if(state[index]==2)return BounceGrid.this.gather(index,incoming,range);
            int base=index*AXES.length;double r=0,g=0,b=0;
            for(int a=0;a<AXES.length;a++){
                int link=links[base+a];if(link==0)continue;
                int previous=(link&65535)-1,v=incoming[previous];if(v==0)continue;
                int[] axis=AXES[a];
                int m=material[previous+axis[0]+axis[1]*sx*sz+axis[2]*sx];
                boolean diagonal=Math.abs(axis[0])+Math.abs(axis[1])+Math.abs(axis[2])==2;
                double weight=weights[diagonal?1:0][link>>>16];
                if((m&0x04000000)!=0)weight*=.15;
                r+=channel(v,16)*albedo(m,16)*weight;
                g+=channel(v,8)*albedo(m,8)*weight;
                b+=channel(v,0)*albedo(m,0)*weight;
            }
            return LightMath.packRadiance(Math.min(.65,r),Math.min(.65,g),Math.min(.65,b));
        }
    }
    private static double channel(int v,int shift){return ((v>>>shift)&255)/255.0;}
    private static double albedo(int v,int shift){
        // sRGB map colors -> linear reflectance, bounded to 80 percent.
        return .8*LightMath.linearChannel(v,shift);
    }
}

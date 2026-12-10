package ru.bytewizard.industriallight.light;

import java.util.BitSet;

/** Conservative ray footprints and bounded diffuse dependency dilation.
 * All coordinates are relative to the source/grid. No world or GPU dependencies. */
public final class LocalLightEdits {
    private LocalLightEdits(){}
    /** A center ray expanded by the maximum emitter and receiver sample offsets.
     * Every sample lies within .5 of that ray on each axis (including partial blocks).
     * This intentionally admits extra rays, never excludes a possible changed path. */
    public static boolean touches(int tx,int ty,int tz,int sx,int sz,int bx,int by,int bz){
        double ax=sx+.5,ay=FixtureOptics.ORIGIN,az=sz+.5;
        double dx=tx+.5-ax,dy=ty+.5-ay,dz=tz+.5-az;
        double lo=0,hi=1;
        for(int i=0;i<3;i++){
            double a=i==0?ax:i==1?ay:az,d=i==0?dx:i==1?dy:dz;
            int b=i==0?bx:i==1?by:bz;
            double min=b-.501,max=b+1.501;
            if(Math.abs(d)<1e-12){if(a<min||a>max)return false;continue;}
            double t1=(min-a)/d,t2=(max-a)/d;
            lo=Math.max(lo,Math.min(t1,t2));hi=Math.min(hi,Math.max(t1,t2));
            if(lo>hi)return false;
        }
        return true;
    }
    /** Each gather reads incoming/material within a Chebyshev radius, including
     * the two orthogonal corner checks. Separable dilation bounds planning cost. */
    public static BitSet expand(BitSet dirty,int width,int height,int range){
        int count=width*width*height;
        BitSet x=new BitSet(count),y=new BitSet(count),z=new BitSet(count);
        for(int n=dirty.nextSetBit(0);n>=0;n=dirty.nextSetBit(n+1)){
            int a=n%width;
            x.set(n-a+Math.max(0,a-range),n-a+Math.min(width,a+range+1));
        }
        int stride=width*width;
        for(int n=x.nextSetBit(0);n>=0;n=x.nextSetBit(n+1)){
            int a=n/stride;
            for(int d=Math.max(-range,-a);d<=Math.min(range,height-1-a);d++)y.set(n+d*stride);
        }
        for(int n=y.nextSetBit(0);n>=0;n=y.nextSetBit(n+1)){
            int a=n/width%width;
            for(int d=Math.max(-range,-a);d<=Math.min(range,width-1-a);d++)z.set(n+d*width);
        }
        return z;
    }
}

package ru.bytewizard.industriallight.light;

/** Linear RGB plus an authoritative scalar gameplay level in the high byte.
 * No Minecraft or graphics dependencies; reusable by tests and transport. */
public final class LightMath {
    private LightMath(){}
    public static double intensity(double x,double down,double z,int power,int radius){
        if(power<=0||radius<=0||down<=0)return 0;
        double distance=Math.sqrt(x*x+down*down+z*z);
        if(distance>=radius)return 0;
        double t=distance/radius;
        double cone=smooth(0.10,0.42,down/distance);
        return (Math.min(15,power)/15.0)*(1-t*t)*cone;
    }
    private static double smooth(double a,double b,double x){
        double t=Math.max(0,Math.min(1,(x-a)/(b-a)));return t*t*(3-2*t);
    }
    public static int pack(double intensity,int rgb){
        double v=Math.max(0,Math.min(1,intensity));
        int level=(int)Math.round(15*v);
        if(level==0)return 0;
        int r=(int)Math.round(((rgb>>>16)&255)*v),g=(int)Math.round(((rgb>>>8)&255)*v),b=(int)Math.round((rgb&255)*v);
        return (level<<24)|(r<<16)|(g<<8)|b;
    }
    /** Linear RGB quantized consistently with the gameplay scalar. */
    public static int packRgb(double r,double g,double b){
        int a=byteValue(r),c=byteValue(g),d=byteValue(b);
        int level=(int)Math.round(15*Math.max(a,Math.max(c,d))/255.0);
        return level==0?0:(level<<24)|(a<<16)|(c<<8)|d;
    }
    private static int byteValue(double v){return (int)Math.round(255*Math.max(0,Math.min(1,v)));}
    public static int add(int a,int b){
        if(a==0)return b;if(b==0)return a;
        return packRgb((((a>>>16)&255)+((b>>>16)&255))/255.0,(((a>>>8)&255)+((b>>>8)&255))/255.0,((a&255)+(b&255))/255.0);
    }
    public static int level(int packed){return packed>>>24;}
    /** First-stage overlap policy: max per channel, max gameplay level. No unbounded additive light. */
    public static int merge(int a,int b){
        return (Math.max(a>>>24,b>>>24)<<24)
            |(Math.max((a>>>16)&255,(b>>>16)&255)<<16)
            |(Math.max((a>>>8)&255,(b>>>8)&255)<<8)
            |Math.max(a&255,b&255);
    }
}

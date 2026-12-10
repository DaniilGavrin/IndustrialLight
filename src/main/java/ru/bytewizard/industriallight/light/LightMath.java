package ru.bytewizard.industriallight.light;

/** Linear RGB plus an authoritative scalar gameplay level in the high byte.
 * No Minecraft or graphics dependencies; reusable by tests and transport. */
public final class LightMath {
    private LightMath(){}
    public static double intensity(double x,double down,double z,int power,int radius){
        return intensity(x,down,z,power,radius,168);
    }
    public static double intensity(double x,double down,double z,int power,int radius,int beam){
        if(power<=0||radius<=0||down<=0)return 0;
        double distance=Math.sqrt(x*x+down*down+z*z);
        if(distance>=radius)return 0;
        double t=distance/radius;
        double half=Math.toRadians(Math.max(30,Math.min(170,beam))*.5);
        double cone=smooth(Math.cos(half),Math.cos(half*.78),down/distance);
        return (Math.min(15,power)/15.0)*(1-t*t)*cone;
    }
    private static double smooth(double a,double b,double x){
        double t=Math.max(0,Math.min(1,(x-a)/(b-a)));return t*t*(3-2*t);
    }
    public static int pack(double intensity,int rgb){
        double v=Math.max(0,Math.min(1,intensity));
        return packRgb(((rgb>>>16)&255)*v/255.0,((rgb>>>8)&255)*v/255.0,(rgb&255)*v/255.0);
    }
    private static final double[] LINEAR=new double[256];
    static{for(int i=0;i<256;i++){double c=i/255.0;LINEAR[i]=c<=.04045?c/12.92:Math.pow((c+.055)/1.055,2.4);}}
    public static double linearChannel(int rgb,int shift){return LINEAR[(rgb>>>shift)&255];}
    public static double transmission(int material,int shift){return .08+.85*linearChannel(material,shift);}
    public static int filter(int packed,int material){
        return packRgb(((packed>>>16)&255)*transmission(material,16)/255.0,((packed>>>8)&255)*transmission(material,8)/255.0,(packed&255)*transmission(material,0)/255.0);
    }
    /** Parameter along origin + delta*t at the first exit face of a hit voxel. */
    public static double exitCell(double ox,double oy,double oz,double dx,double dy,double dz,int x,int y,int z){
        return Math.min(exitAxis(ox,dx,x),Math.min(exitAxis(oy,dy,y),exitAxis(oz,dz,z)));
    }
    private static double exitAxis(double origin,double direction,int cell){
        if(Math.abs(direction)<1e-12)return Double.POSITIVE_INFINITY;
        return (cell+(direction>0?1:0)-origin)/direction;
    }
    /** Normalize hue, retaining the requested peak intensity independent of sRGB color brightness. */
    public static int sourceColor(int srgb){
        double r=linearChannel(srgb,16),g=linearChannel(srgb,8),b=linearChannel(srgb,0),peak=Math.max(r,Math.max(g,b));
        if(peak==0)return 0;
        return (byteValue(r/peak)<<16)|(byteValue(g/peak)<<8)|byteValue(b/peak);
    }
    /** Linear RGB quantized consistently with the gameplay scalar. */
    public static int packRgb(double r,double g,double b){
        return quantizeRadiance(packRadiance(r,g,b));
    }
    /** Internal GI values retain sub-level-one RGB until the final field is published. */
    public static int packRadiance(double r,double g,double b){
        int a=byteValue(r),c=byteValue(g),d=byteValue(b);
        int level=(int)Math.round(15*Math.max(a,Math.max(c,d))/255.0);
        return (level<<24)|(a<<16)|(c<<8)|d;
    }
    public static int quantizeRadiance(int v){return level(v)==0?0:v;}
    public static int addRadiance(int a,int b){
        int r=((a>>>16)&255)+((b>>>16)&255),g=((a>>>8)&255)+((b>>>8)&255),bl=(a&255)+(b&255);
        double scale=1.0/Math.max(255,Math.max(r,Math.max(g,bl)));
        return packRadiance(r*scale,g*scale,bl*scale);
    }
    private static int byteValue(double v){return (int)Math.round(255*Math.max(0,Math.min(1,v)));}
    /** Preserve chromaticity while fitting summed radiance into the bounded wire format. */
    public static int packAccumulated(long r,long g,long b){
        long peak=Math.max(r,Math.max(g,b));
        if(peak==0)return 0;
        double scale=1.0/Math.max(255,peak);
        return packRgb(r*scale,g*scale,b*scale);
    }
    public static int add(int a,int b){
        if(a==0)return b;if(b==0)return a;
        return packAccumulated(((a>>>16)&255)+((b>>>16)&255),((a>>>8)&255)+((b>>>8)&255),(a&255)+(b&255));
    }
    /** Source order independent. A single immutable input can be shared unchanged. */
    public static int[] combineSections(java.util.List<int[]> inputs){
        if(inputs.isEmpty())return null;
        if(inputs.size()==1)return inputs.getFirst();
        int[] out=new int[4096];
        for(int i=0;i<out.length;i++){
            long r=0,g=0,b=0;
            for(int j=0;j<inputs.size();j++){
                int v=inputs.get(j)[i];r+=(v>>>16)&255;g+=(v>>>8)&255;b+=v&255;
            }
            out[i]=packAccumulated(r,g,b);
        }
        return out;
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

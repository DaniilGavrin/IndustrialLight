package ru.bytewizard.industriallight.light;

/** Finite rectangular diffuser, with a broad side-scattering lobe and opaque backing.
 * Game-calibrated relative irradiance, not absolute photometric units.
 */
public final class DiffuseAreaLight {
    public static final double HALF_LENGTH=.375,HALF_WIDTH=.10;
    private DiffuseAreaLight(){}
    public static int samples(int shadowSamples){return shadowSamples>=5?5:3;}
    public static double along(int sample,int count){
        if(count==3)return sample==0?0:sample==1?-HALF_LENGTH:HALF_LENGTH;
        return sample==0?0:sample<=2?-HALF_LENGTH:HALF_LENGTH;
    }
    public static double across(int sample,int count){
        return count==3||sample==0?0:sample==1||sample==3?-HALF_WIDTH:HALF_WIDTH;
    }
    public static double weight(int sample,int count){
        return count==3?(sample==0?.5:.25):(sample==0?1.0/3:1.0/6);
    }
    public static double intensity(double x,double down,double z,int power,int range,int beam){
        if(power<=0||range<=0||down<0)return 0;
        double d2=x*x+down*down+z*z;
        if(d2>=range*(double)range)return 0;
        double cosine=d2<1e-12?1:down/Math.sqrt(d2);
        double width=(Math.max(30,Math.min(170,beam))-30)/140.0;
        // A broad diffuser emits off-axis even when nearly parallel to the ceiling.
        // Narrower beam settings gradually suppress the side lobe, not cut a hard cone.
        double side=.015+.47*width*width;
        double exponent=1.0+5.0*(1-width)*(1-width);
        double angular=side+(1-side)*Math.pow(cosine,exponent);
        double t2=d2/(range*(double)range);
        // Soft finite-range envelope with zero slope at the cutoff.
        double falloff=(1-t2)*(1-t2);
        return (Math.min(15,power)/15.0)*angular*falloff;
    }
    /** A representative free-air sample for the ceiling voxel, below the diffuser. */
    public static double sampleHeight(int downCells){return downCells==0?.75:.5;}
}

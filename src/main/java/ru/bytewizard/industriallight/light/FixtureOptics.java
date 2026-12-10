package ru.bytewizard.industriallight.light;

/** Matches the two-pixel ceiling model. Coordinates are relative to each segment center. */
public final class FixtureOptics {
    public static final double BOTTOM=14.0/16.0, ORIGIN=BOTTOM-.012;
    private FixtureOptics(){}
    public static double along(int sample){
        return sample==0?0:sample<=2?-.32:.32;
    }
    public static double across(int sample){
        return sample==0?0:sample==1||sample==3?-.10:.10;
    }
    public static double intensity(double x,double y,double z,LampSpec spec){
        return DiffuseAreaLight.intensity(x,ORIGIN-y,z,spec.power(),spec.range(),spec.beam());
    }
}

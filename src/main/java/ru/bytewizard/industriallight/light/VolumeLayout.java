package ru.bytewizard.industriallight.light;

/** Shared mathematical layout for a camera-local toroidal texture. */
public final class VolumeLayout {
    public static final int SECTION=16;
    private VolumeLayout(){}
    public static int slot(int section,int side){return Math.floorMod(section,side);}
    public static int offset(int originSection,int side){return slot(originSection,side)*SECTION;}
    public static int physical(int localBlock,int originSection,int side){
        if(localBlock<0||localBlock>=side*SECTION)throw new IllegalArgumentException("Outside local volume");
        return (localBlock+offset(originSection,side))%(side*SECTION);
    }
}

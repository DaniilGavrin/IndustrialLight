package ru.bytewizard.industriallight.light;

/** Vanilla section layout: x in bits 0..3, z in 4..7, y in 8..11.
 * The caller owns the destination; authoritative RGB cells are never modified.
 */
public final class BlockLightNibbles {
    private BlockLightNibbles(){}
    public static void overlay(byte[] destination,int[] cells){
        if(destination.length!=2048||cells.length!=4096)throw new IllegalArgumentException("Invalid section size");
        for(int i=0;i<2048;i++){
            int old=destination[i]&255;
            int lo=Math.max(old&15,LightMath.level(cells[i*2]));
            int hi=Math.max(old>>>4,LightMath.level(cells[i*2+1]));
            destination[i]=(byte)(lo|(hi<<4));
        }
    }
}

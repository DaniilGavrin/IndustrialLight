package ru.bytewizard.industriallight.network;

/** Run-length encoding of immutable 4096-cell sections. No network dependencies. */
public final class SectionRuns {
    public static final int SIZE=4096;
    private SectionRuns(){}
    public static int runs(int[] a){
        if(a.length!=SIZE)throw new IllegalArgumentException("Invalid section size");
        int count=1;for(int i=1;i<a.length;i++)if(a[i]!=a[i-1])count++;return count;
    }
    public static boolean useRle(int count){return count>0&&count*6+5<SIZE*4;}
    public static int[] encode(int[] a){
        int[] out=new int[runs(a)*2];int j=0,start=0;
        for(int i=1;i<=a.length;i++)if(i==a.length||a[i]!=a[start]){
            out[j++]=i-start;out[j++]=a[start];start=i;
        }
        return out;
    }
    public static int[] decode(int[] pairs){
        if(pairs.length==0||(pairs.length&1)!=0||pairs.length>SIZE*2)throw new IllegalArgumentException("Invalid RLE count");
        int[] out=new int[SIZE];int cursor=0;
        for(int i=0;i<pairs.length;i+=2){
            int count=pairs[i],v=pairs[i+1];
            if(count<=0||count>SIZE-cursor||(v>>>24)>15)throw new IllegalArgumentException("Invalid RLE run");
            java.util.Arrays.fill(out,cursor,cursor+count,v);cursor+=count;
        }
        if(cursor!=SIZE)throw new IllegalArgumentException("Incomplete light section");
        return out;
    }
}

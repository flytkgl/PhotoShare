package app.photoshare;

import android.os.Bundle;
import java.util.Arrays;

final class Curves {
    static final int RGB=0, RED=1, GREEN=2, BLUE=3, LUMA=4;
    static final String[] NAMES={"RGB","红","绿","蓝","亮度"};
    static final int[] COLORS={0xfff6f7fa,0xffff827d,0xff75e4a4,0xff7bb5ff,0xffffd68b};
    static final int[] LINE={0,0,255,255};
    private final int[][] channels=new int[NAMES.length][];

    Curves(){
        for(int i=0;i<channels.length;i++) reset(i);
    }
    Curves(Curves source){
        for(int i=0;i<channels.length;i++) channels[i]=source.channels[i].clone();
    }
    Curves(Bundle state){
        this();
        for(int i=0;i<channels.length;i++){
            int[] xy=state.getIntArray("curve"+i);
            if(xy!=null)channels[i]=xy;
        }
    }
    void save(Bundle state){
        for(int i=0;i<channels.length;i++) state.putIntArray("curve"+i,channels[i].clone());
    }
    int[] points(int ch){return channels[ch];}
    void set(int ch,int[] xy){channels[ch]=xy.clone();}
    void reset(int ch){set(ch,LINE);}
    boolean edited(int ch){return !Arrays.equals(channels[ch],LINE);}
    boolean same(Curves other){return Arrays.deepEquals(channels,other.channels);}
    boolean edited(){
        for(int i=0;i<channels.length;i++)if(edited(i))return true;
        return false;
    }
    // Interpolate neighbouring points with shape-preserving cubic Hermite segments.
    // Flat tails allow independent movement of input and output black/white levels.
    static float[] samples(int[] xy) {
        int n=xy.length/2;
        double[] slopes=new double[n-1],tangents=new double[n];
        for(int i=0;i<n-1;i++){
            int j=i*2;
            slopes[i]=(xy[j+3]-xy[j+1])/(double)(xy[j+2]-xy[j]);
        }
        tangents[0]=slopes[0];
        tangents[n-1]=slopes[n-2];
        for(int i=1;i<n-1;i++){
            double a=slopes[i-1],b=slopes[i];
            if(a*b<=0)continue;
            int left=xy[2*i]-xy[2*i-2],right=xy[2*i+2]-xy[2*i];
            int w1=2*right+left,w2=2*left+right;
            tangents[i]=(w1+w2)/(w1/a+w2/b);
        }
        float[] out=new float[256];
        Arrays.fill(out,0,xy[0],xy[1]);
        for(int i=0;i<n-1;i++) {
            int j=i*2, x=xy[j], y=xy[j+1], width=xy[j+2]-x;
            for(int k=0;k<width;k++){
                double t=k/(double)width,u=1-t;
                double mapped=y+(xy[j+3]-y)*t*t*(3-2*t)
                        +width*t*u*(u*tangents[i]-t*tangents[i+1]);
                out[x+k]=(float)Math.max(0,Math.min(255,mapped));
            }
        }
        Arrays.fill(out,xy[xy.length-2],256,xy[xy.length-1]);
        return out;
    }
    static int[] table(int[] xy) {
        float[] values=samples(xy);
        int[] lut=new int[values.length];
        for(int i=0;i<lut.length;i++)lut[i]=Math.round(values[i]);
        return lut;
    }
    static int luma(int r,int g,int b){return (54*r+183*g+19*b+128)>>8;}

    static final class Map {
        final int[] red,green,blue,light;
        Map(Curves curves) {
            int[] master=table(curves.points(RGB));
            int[] redCurve=table(curves.points(RED));
            int[] greenCurve=table(curves.points(GREEN));
            int[] blueCurve=table(curves.points(BLUE));
            // The RGB curve feeds the per-channel curves, so compose into fresh tables:
            // reading back from a table already being overwritten re-applies the master
            // curve to its own output and collapses darkening curves to black.
            red=new int[256];green=new int[256];blue=new int[256];
            for(int i=0;i<256;i++){
                int masterValue=master[i];
                red[i]=redCurve[masterValue];
                green[i]=greenCurve[masterValue];
                blue[i]=blueCurve[masterValue];
            }
            light=curves.edited(LUMA)?table(curves.points(LUMA)):null;
        }
    }
}

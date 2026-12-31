package app.photoshare;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.StringTokenizer;

/** A single .cube table in RGB order. In a 3D table red changes fastest. */
final class CubeLut {
    private final int size;
    private final boolean threeD;
    private final float[] values;
    private final int[][] offsets=new int[3][256];
    private final float[][] fractions=new float[3][256];

    private CubeLut(int size,boolean threeD,float[] values,float[] low,float[] high) throws IOException {
        this.size=size;
        this.threeD=threeD;
        this.values=values;
        int step=3;
        for(int c=0;c<3;c++){
            double width=(double)high[c]-low[c];
            if(width<=0)throw new IOException("LUT 输入范围无效");
            for(int i=0;i<256;i++){
                double pos=Math.max(0,Math.min(1,(i/255.0-low[c])/width))*(size-1);
                int cell=Math.min(size-2,(int)pos);
                offsets[c][i]=cell*step;
                fractions[c][i]=(float)(pos-cell);
            }
            if(threeD)step*=size;
        }
    }

    static CubeLut read(InputStream input)throws IOException {
        BufferedReader reader=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8));
        int size=0,count=0;
        float[] min={0,0,0},max={1,1,1},values=null;
        boolean threeD=false;
        String line;
        while((line=reader.readLine())!=null){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            if(line.length()>16384)throw new IOException("LUT 单行过长");
            int hash=line.indexOf('#');
            if(hash>=0)line=line.substring(0,hash);
            StringTokenizer tokens=new StringTokenizer(line.replace('\uFEFF',' '));
            if(!tokens.hasMoreTokens())continue;
            String first=tokens.nextToken();
            String key=first.toUpperCase(Locale.ROOT);
            if(key.equals("TITLE") && count==0)continue;
            if(key.equals("LUT_3D_SIZE") || key.equals("LUT_1D_SIZE")){
                if(values!=null)throw new IOException("暂不支持多张查找表组合的 CUBE");
                threeD=key.equals("LUT_3D_SIZE");
                try {size=Integer.parseInt(tokens.nextToken());}
                catch(java.util.NoSuchElementException|NumberFormatException e){throw invalid();}
                int limit=threeD?65:65536;
                if(size<2 || size>limit)throw new IOException("仅支持 2–"+limit+" 的 "+(threeD?"3D":"1D")+" LUT");
                values=new float[3*(threeD?size*size*size:size)];
            }else if(key.equals("DOMAIN_MIN") || key.equals("DOMAIN_MAX")){
                if(count!=0)throw invalid();
                float[] domain=key.equals("DOMAIN_MIN")?min:max;
                for(int i=0;i<3;i++)domain[i]=number(tokens);
            }else if(key.equals("LUT_3D_INPUT_RANGE") || key.equals("LUT_1D_INPUT_RANGE")){
                if(count!=0)throw invalid();
                Arrays.fill(min,number(tokens));
                Arrays.fill(max,number(tokens));
            }else{
                if(values==null || count>=values.length)throw invalid();
                values[count++]=number(first);
                values[count++]=number(tokens);
                values[count++]=number(tokens);
            }
            if(tokens.hasMoreTokens())throw invalid();
        }
        if(values==null || count!=values.length)throw new IOException("LUT 数据不完整，请检查尺寸和行数");
        return new CubeLut(size,threeD,values,min,max);
    }
    private static IOException invalid(){return new IOException("无法识别 CUBE 的格式或数值");}
    private static float number(StringTokenizer tokens)throws IOException{
        if(!tokens.hasMoreTokens())throw invalid();
        return number(tokens.nextToken());
    }
    private static float number(String token)throws IOException{
        try{
            float value=Float.parseFloat(token);
            if(Float.isFinite(value))return value;
        }catch(NumberFormatException ignored){}
        throw invalid();
    }

    private static float mix(float a,float b,float t){
        return a*(1-t)+b*t;
    }
    private float plane(int i,float r,float g){
        int j=i+3*size;
        return mix(mix(values[i],values[i+3],r),mix(values[j],values[j+3],r),g);
    }
    private static int channel(int input,float output,float amount){
        return Math.max(0,Math.min(255,Math.round(mix(input,output*255,amount))));
    }
    int map(int r,int g,int b,float amount){
        int i=offsets[0][r],j=offsets[1][g],k=offsets[2][b];
        float x=fractions[0][r],y=fractions[1][g],z=fractions[2][b];
        if(threeD){
            int a=i+j+k,other=a+3*size*size;
            r=channel(r,mix(plane(a,x,y),plane(other,x,y),z),amount);
            g=channel(g,mix(plane(a+1,x,y),plane(other+1,x,y),z),amount);
            b=channel(b,mix(plane(a+2,x,y),plane(other+2,x,y),z),amount);
        }else{
            r=channel(r,mix(values[i],values[i+3],x),amount);
            g=channel(g,mix(values[j+1],values[j+4],y),amount);
            b=channel(b,mix(values[k+2],values[k+5],z),amount);
        }
        return r<<16|g<<8|b;
    }
}

package app.photoshare;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Retouch the upright original before colour grading and cropping. Mesh coordinates are shared
 * between the quick preview, detail view and full-size output.
 */
final class Portrait {
    // MediaPipe canonical face mesh indices.
    private static final int[] SLIM_IDX={
            234,93,132,58,172,136,150,149,176,148,
            454,323,361,288,397,365,379,378,400,377};
    private static final float[] SLIM_WEIGHT={
            0.15f,0.55f,0.75f,0.9f,0.95f,1f,1f,1f,1f,0.9f,
            0.15f,0.55f,0.75f,0.9f,0.95f,1f,1f,1f,1f,0.9f};
    private static final int[] EYE_A={33,7,163,144,145,153,154,155,133,173,157,158,159,160,161,246};
    private static final int[] EYE_B={263,249,390,373,374,380,381,382,362,398,384,385,386,387,388,466};
    private static final int[] OUTLINE={10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,
            152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109};
    private static final int[] BROW_A={70,63,105,66,107,55,65,52,53,46};
    private static final int[] BROW_B={300,293,334,296,336,285,295,282,283,276};
    private static final int[] OUTER_LIPS={61,146,91,181,84,17,314,405,321,375,291,409,270,269,267,0,37,39,40,185};
    private static final int[] INNER_LIPS={78,95,88,178,87,14,317,402,318,324,308,415,310,311,312,13,82,81,80,191};
    private static final int[] IRIS_A={468,469,470,471,472};
    private static final int[] IRIS_B={473,474,475,476,477};
    private static final int AXIS_L=234,AXIS_R=454,NOSE_L=98,NOSE_R=327;
    private static final float LENS_FACTOR=0.26f,SLIM_FACTOR=0.22f,NOSE_FACTOR=0.45f;

    private Portrait(){}

    static void apply(Bitmap b,Recipe p,List<Faces.Face> faces,BooleanSupplier stop){
        if(b==null || p==null || b.isRecycled() || !p.faceEdited() || faces==null || faces.isEmpty())return;
        check(stop);
        int amount[]=new int[Recipe.FACE_COUNT];
        for(int i=0;i<amount.length;i++)amount[i]=Math.max(0,Math.min(100,p.face[i]));
        Faces.Face target=p.targetFace(faces);
        int w=b.getWidth(),h=b.getHeight();
        if(w<16 || h<16)return;
        if(amount[Recipe.SMOOTH]>0 || amount[Recipe.WHITEN]>0 || amount[Recipe.ROSY]>0 || amount[Recipe.CLARITY]>0)
            for(Faces.Face f:faces)skin(b,amount,f,stop);
        if(target==null)return;
        if(amount[Recipe.BRIGHT]>0)eyes(b,target,amount[Recipe.BRIGHT]/100f,stop);
        if(amount[Recipe.TEETH]>0)teeth(b,target,amount[Recipe.TEETH]/100f,stop);
        if(amount[Recipe.SLIM]>0 || amount[Recipe.EYES]>0 || amount[Recipe.NOSE]>0)
            warp(b,target,amount,stop);
    }

    private static void check(BooleanSupplier stop){
        if(stop.getAsBoolean())throw new CancellationException();
    }

    private static float clamp01(float v){return v<0?0:Math.min(1,v);}
    private static int clamp(int v){return v<0?0:v>255?255:v;}
    private static float luma(float r,float g,float b){return r*.299f+g*.587f+b*.114f;}
    private static int luma(int r,int g,int b){return (54*r+183*g+19*b)>>8;}

    // ---- skin mask -------------------------------------------------------------------------

    // Draw the mesh on a small grid inside this face, including when the head is tilted or cropped.
    // Leave room for the feather and for bilinear upsampling, so the mask never needs a full-size copy.
    private static Path contour(Faces.Face face,int[] points,int w,int h,int left,int top,int factor){
        Path p=new Path();
        for(int i=0;i<points.length;i++){
            int j=points[i];
            float x=(face.x[j]*w-left)/factor,y=(face.y[j]*h-top)/factor;
            if(i==0)p.moveTo(x,y);
            else p.lineTo(x,y);
        }
        p.close();
        return p;
    }

    private static float[] skinMask(Faces.Face f,int w,int h,int left,int top,int factor,int lw,int lh){
        Bitmap grid=Bitmap.createBitmap(lw,lh,Bitmap.Config.ARGB_8888);
        int[] coverage=new int[lw*lh];
        try{
            Canvas canvas=new Canvas(grid);
            Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
            pen.setColor(Color.WHITE);
            Path outline=contour(f,OUTLINE,w,h,left,top,factor);
            canvas.drawPath(outline,pen);
            pen.setColor(Color.BLACK);
            pen.setStyle(Paint.Style.STROKE);
            pen.setStrokeJoin(Paint.Join.ROUND);
            pen.setStrokeWidth(Math.max(3f,Math.min(lw,lh)*.045f));
            canvas.drawPath(outline,pen);
            pen.setStyle(Paint.Style.FILL_AND_STROKE);
            for(int[] feature:new int[][]{EYE_A,EYE_B,BROW_A,BROW_B,OUTER_LIPS})
                canvas.drawPath(contour(f,feature,w,h,left,top,factor),pen);
            grid.getPixels(coverage,0,lw,0,0,lw,lh);
        }finally{grid.recycle();}
        float[] mask=new float[coverage.length];
        for(int i=0;i<mask.length;i++)mask[i]=(coverage[i]&255)/255f;
        return mask;
    }

    // Average colour differences rather than brightness. Each visible cheek is a separate
    // reference, so a shadow on one side does not disqualify skin on the other side.
    private static float[] cheek(float x,float y,int lw,int lh,float[] mask,float[] r,float[] g,float[] b){
        int radius=Math.max(1,Math.round(.035f*Math.min(lw,lh)));
        float rg=0,gb=0,n=0;
        for(int j=Math.max(0,(int)y-radius);j<=Math.min(lh-1,(int)y+radius);j++){
            for(int i=Math.max(0,(int)x-radius);i<=Math.min(lw-1,(int)x+radius);i++){
                int k=j*lw+i;
                if(mask[k]<.6f)continue;
                float l=luma(r[k],g[k],b[k]);
                if(l<15 || l>248)continue;
                rg+=r[k]-g[k];
                gb+=g[k]-b[k];
                n++;
            }
        }
        return n==0?null:new float[]{rg/n,gb/n};
    }

    private static float similarity(float rg,float gb,float[] ref){
        if(ref==null)return 0;
        float a=rg-ref[0],b=gb-ref[1];
        return clamp01((2600-a*a-b*b)/2200f);
    }

    private static void skin(Bitmap b,int[] amount,Faces.Face f,BooleanSupplier stop){
        check(stop);
        int w=b.getWidth(), h=b.getHeight();
        int left=Math.max(0,(int)(f.left*w)),top=Math.max(0,(int)(f.top*h));
        int width=Math.min(w,(int)Math.ceil(f.right*w))-left;
        int height=Math.min(h,(int)Math.ceil(f.bottom*h))-top;
        if(width<8 || height<8)return;
        // Retain the original smoothing scale, but keep enough cells for small faces in groups.
        int factor=Math.max(1,Math.min(Math.round(Math.max(w,h)/320f),Math.round(Math.max(width,height)/128f)));
        int lw=(width+factor-1)/factor,lh=(height+factor-1)/factor,cells=lw*lh;
        float[] mask=skinMask(f,w,h,left,top,factor,lw,lh);
        float[] red=new float[cells],green=new float[cells],blue=new float[cells];
        int[] count=new int[cells];
        int stride=Math.max(1,factor/3);
        int[] row=new int[width];
        for(int y=0;y<height;y+=stride){
            if((y&31)==0)check(stop);
            b.getPixels(row,0,width,left,top+y,width,1);
            int base=y/factor*lw;
            for(int x=0;x<width;x+=stride){
                int i=base+x/factor,c=row[x];
                if(mask[i]==0 || (c>>>24)==0)continue;
                red[i]+=c>>16&255;green[i]+=c>>8&255;blue[i]+=c&255;
                count[i]++;
            }
        }
        for(int i=0;i<cells;i++){
            if(count[i]==0){mask[i]=0;continue;}
            float k=1f/count[i];
            red[i]*=k;green[i]*=k;blue[i]*=k;
        }
        float[] cheekA=cheek((f.x[50]*w-left)/factor,(f.y[50]*h-top)/factor,lw,lh,mask,red,green,blue);
        float[] cheekB=cheek((f.x[280]*w-left)/factor,(f.y[280]*h-top)/factor,lw,lh,mask,red,green,blue);
        if(cheekA==null && cheekB==null){
            // A tight crop may contain only the forehead.
            cheekA=cheek((f.x[151]*w-left)/factor,(f.y[151]*h-top)/factor,lw,lh,mask,red,green,blue);
            if(cheekA==null)return;
        }
        float smooth=amount[Recipe.SMOOTH]/100f,white=amount[Recipe.WHITEN]/100f;
        float rosy=amount[Recipe.ROSY]/100f,clarity=amount[Recipe.CLARITY]/100f;
        boolean detail=smooth>0 || clarity>0;
        float[] scratch=new float[cells];
        for(int i=0;i<cells;i++){
            float rg=red[i]-green[i],gb=green[i]-blue[i];
            float skin=Math.max(similarity(rg,gb,cheekA),similarity(rg,gb,cheekB));
            mask[i]*=skin*clamp01((luma(red[i],green[i],blue[i])-10f)/28f);
        }
        if(detail){
            // Normalise the blur by skin coverage so hair and lip colours cannot bleed into skin.
            float[] weights=mask.clone();
            boxBlur(weights,lw,lh,2,scratch);
            for(float[] channel:new float[][]{red,green,blue}){
                for(int i=0;i<cells;i++)channel[i]*=mask[i];
                boxBlur(channel,lw,lh,2,scratch);
                for(int i=0;i<cells;i++)if(weights[i]>.0001f)channel[i]/=weights[i];
            }
        }
        float[] feather=mask.clone();
        boxBlur(feather,lw,lh,Math.max(1,Math.min(lw,lh)/80),scratch);
        for(int i=0;i<cells;i++)mask[i]=Math.min(mask[i],feather[i]);

        int[] x0=new int[width],x1=new int[width];
        float[] xw=new float[width];
        for(int x=0;x<width;x++){
            float fx=Math.min(lw-1,Math.max(0,(x+.5f)/factor-.5f));
            x0[x]=(int)fx;
            x1[x]=Math.min(lw-1,x0[x]+1);
            xw[x]=fx-x0[x];
        }
        int bandH=Math.min(64,height);
        int[] pixels=new int[width*bandH];
        for(int y0=0;y0<height;y0+=bandH){
            check(stop);
            int rows=Math.min(bandH,height-y0);
            b.getPixels(pixels,0,width,left,top+y0,width,rows);
            for(int yy=0;yy<rows;yy++){
                float fy=Math.min(lh-1,Math.max(0,(y0+yy+.5f)/factor-.5f));
                int iy=(int)fy,r0=iy*lw,r1=Math.min(lh-1,iy+1)*lw;
                float wy=fy-iy;
                int offset=yy*width;
                for(int x=0;x<width;x++){
                    int a0=x0[x],a1=x1[x];
                    float ax=xw[x],ax1=1f-ax,wy1=1f-wy;
                    float wa=ax1*wy1,wb=ax*wy1,wc=ax1*wy,wd=ax*wy;
                    float m=mask[r0+a0]*wa+mask[r0+a1]*wb+mask[r1+a0]*wc+mask[r1+a1]*wd;
                    if(m<=.003f)continue;
                    int c=pixels[offset+x];
                    if((c>>>24)==0)continue;
                    float r=c>>16&255,g=c>>8&255,bl=c&255;
                    if(factor>1){
                        // Reject fine coloured details that disappeared into a grid average.
                        m=Math.min(m,Math.max(similarity(r-g,g-bl,cheekA),similarity(r-g,g-bl,cheekB)));
                        if(m<=.003f)continue;
                    }
                    float hf=0;
                    if(detail){
                        float br=red[r0+a0]*wa+red[r0+a1]*wb+red[r1+a0]*wc+red[r1+a1]*wd;
                        float bg=green[r0+a0]*wa+green[r0+a1]*wb+green[r1+a0]*wc+green[r1+a1]*wd;
                        float bb=blue[r0+a0]*wa+blue[r0+a1]*wb+blue[r1+a0]*wc+blue[r1+a1]*wd;
                        float diff=luma(r,g,bl)-luma(br,bg,bb);
                        float alpha=smooth*m*.9f/(1f+diff*diff/400f);
                        r+=(br-r)*alpha;g+=(bg-g)*alpha;bl+=(bb-bl)*alpha;
                        hf=diff*clarity*m*.9f;
                    }
                    if(white>0){
                        float k=white*m*.22f;
                        r+=k*(255f-r);g+=k*(255f-g);bl+=k*(255f-bl);
                    }
                    if(rosy>0){
                        float k=rosy*m;
                        r+=k*11f;g-=k*2f;bl+=k*3f;
                    }
                    r+=hf;g+=hf;bl+=hf;
                    pixels[offset+x]=(c&0xff000000)|(clamp(Math.round(r))<<16)|(clamp(Math.round(g))<<8)|clamp(Math.round(bl));
                }
            }
            b.setPixels(pixels,0,width,left,top+y0,width,rows);
        }
    }

    /** In-place separable box blur with clamped borders. */
    private static void boxBlur(float[] data,int w,int h,int radius,float[] temp){
        if(radius<=0 || w<2 || h<2)return;
        float scale=1f/(2*radius+1);
        for(int y=0;y<h;y++){
            int row=y*w;
            float sum=0;
            for(int i=-radius;i<=radius;i++)sum+=data[row+Math.max(0,Math.min(w-1,i))];
            for(int x=0;x<w;x++){
                temp[row+x]=sum*scale;
                sum+=data[row+Math.min(w-1,x+radius+1)]-data[row+Math.max(0,x-radius)];
            }
        }
        for(int x=0;x<w;x++){
            float sum=0;
            for(int i=-radius;i<=radius;i++)sum+=temp[Math.max(0,Math.min(h-1,i))*w+x];
            for(int y=0;y<h;y++){
                data[y*w+x]=sum*scale;
                sum+=temp[Math.min(h-1,y+radius+1)*w+x]-temp[Math.max(0,y-radius)*w+x];
            }
        }
    }

    // ---- eyes and teeth --------------------------------------------------------------------

    private static float[] eyeCenter(Faces.Face f,int[] iris,int c1,int c2,float w,float h){
        float cx=0, cy=0;
        if(f.hasIris()){
            for(int i:iris){cx+=f.x[i]*w;cy+=f.y[i]*h;}
            cx/=iris.length;cy/=iris.length;
        }else{
            cx=(f.x[c1]+f.x[c2])*.5f*w;
            cy=(f.y[c1]+f.y[c2])*.5f*h;
        }
        return new float[]{cx,cy};
    }

    private static void eyes(Bitmap b,Faces.Face f,float s,BooleanSupplier stop){
        int w=b.getWidth(), h=b.getHeight();
        float[][] corners={
                {f.x[33]*w,f.y[33]*h,f.x[133]*w,f.y[133]*h},
                {f.x[263]*w,f.y[263]*h,f.x[362]*w,f.y[362]*h}};
        float[][] centers={
                eyeCenter(f,IRIS_A,33,133,w,h),
                eyeCenter(f,IRIS_B,263,362,w,h)};
        for(int e=0;e<2;e++){
            float ex1=corners[e][0], ey1=corners[e][1], ex2=corners[e][2], ey2=corners[e][3];
            float eyeW=(float)Math.hypot(ex2-ex1,ey2-ey1);
            if(eyeW<4)continue;
            // Follow the lid line so the under-eye pass stays below a tilted eye.
            float direction=(e==0?1f:-1f)/eyeW;
            float cos=(ex2-ex1)*direction,sin=(ey2-ey1)*direction;
            float cx=centers[e][0], cy=centers[e][1];
            float rx=Math.max(4f,eyeW*.62f), ry=Math.max(3f,eyeW*.34f);
            float extent=Math.max(1.1f*rx,2.2f*ry);
            int x0=Math.max(0,(int)Math.floor(cx-extent)), x1=Math.min(w-1,(int)Math.ceil(cx+extent));
            int y0=Math.max(0,(int)Math.floor(cy-extent)), y1=Math.min(h-1,(int)Math.ceil(cy+extent));
            if(x1<x0 || y1<y0)continue;
            int bw=x1-x0+1, bh=y1-y0+1;
            int[] px=new int[bw*bh];
            b.getPixels(px,0,bw,x0,y0,bw,bh);
            for(int y=y0;y<=y1;y++){
                if((y&31)==0)check(stop);
                int row=(y-y0)*bw;
                for(int x=x0;x<=x1;x++){
                    float u=((x-cx)*cos+(y-cy)*sin)/rx;
                    float dyy=((y-cy)*cos-(x-cx)*sin)/ry;
                    float dxx=u/1.06f;
                    float t=dxx*dxx+dyy*dyy;
                    float eye=clamp01((1.05f-t)/.32f);
                    float ux=u/.92f,uyy=(dyy-1.3f)/.78f;
                    float ut=ux*ux+uyy*uyy;
                    float under=clamp01((1.02f-ut)/.38f);
                    if(eye<=0 && under<=0)continue;
                    int c=px[row+x-x0];
                    float r=c>>16&255, g=c>>8&255, bl=c&255;
                    float l=luma(r,g,bl);
                    if(eye>0){
                        float k=s*eye;
                        float lift=k*.20f*(255f-l);
                        r+=lift;g+=lift;bl+=lift;
                        r+=(r-l)*k*.18f;g+=(g-l)*k*.18f;bl+=(bl-l)*k*.18f;
                    }
                    if(under>0){
                        float k=s*under;
                        float lift=k*.17f*(255f-l);
                        r+=lift+4f*k;g+=lift+2f*k;bl+=lift-3f*k;
                    }
                    px[row+x-x0]=(c&0xff000000)|(clamp(Math.round(r))<<16)|(clamp(Math.round(g))<<8)|clamp(Math.round(bl));
                }
            }
            b.setPixels(px,0,bw,x0,y0,bw,bh);
        }
    }

    private static void teeth(Bitmap b,Faces.Face f,float s,BooleanSupplier stop){
        int w=b.getWidth(), h=b.getHeight();
        float minX=Float.MAX_VALUE,minY=Float.MAX_VALUE,maxX=-Float.MAX_VALUE,maxY=-Float.MAX_VALUE;
        float sumX=0,sumY=0;
        for(int i:INNER_LIPS){
            float x=f.x[i]*w, y=f.y[i]*h;
            if(x<minX)minX=x;
            if(x>maxX)maxX=x;
            if(y<minY)minY=y;
            if(y>maxY)maxY=y;
            sumX+=x;sumY+=y;
        }
        float cx=sumX/INNER_LIPS.length, cy=sumY/INNER_LIPS.length;
        float rx=(maxX-minX)*.5f, ry=(maxY-minY)*.5f;
        if(rx<3 || ry<2)return;
        int x0=Math.max(0,(int)Math.floor(minX-.1f*rx)), x1=Math.min(w-1,(int)Math.ceil(maxX+.1f*rx));
        int y0=Math.max(0,(int)Math.floor(minY-.25f*ry)), y1=Math.min(h-1,(int)Math.ceil(maxY+.25f*ry));
        if(x1<x0 || y1<y0)return;
        int bw=x1-x0+1, bh=y1-y0+1;
        int[] px=new int[bw*bh];
        b.getPixels(px,0,bw,x0,y0,bw,bh);
        for(int y=y0;y<=y1;y++){
            if((y&31)==0)check(stop);
            float dy=(y-cy)/ry;
            int row=(y-y0)*bw;
            for(int x=x0;x<=x1;x++){
                float dx=(x-cx)/rx;
                float t=dx*dx+dy*dy;
                float mask=clamp01((1.06f-t)/.34f);
                if(mask<=0)continue;
                int c=px[row+x-x0];
                int r=c>>16&255, g=c>>8&255, bl=c&255;
                int mx=Math.max(r,Math.max(g,bl)), mn=Math.min(r,Math.min(g,bl));
                float chroma=mx-mn;
                float l=luma(r,g,bl);
                float tooth=clamp01((62f-chroma)/26f)*clamp01((l-70f)/45f);
                if(tooth<=0)continue;
                float k=s*mask*tooth;
                r+=(l-r)*k*.55f;g+=(l-g)*k*.55f;bl+=(l-bl)*k*.55f;
                r+=k*.20f*(255f-r);g+=k*.20f*(255f-g);bl+=k*.20f*(255f-bl);
                r-=k*1.5f;bl+=k*8f;
                px[row+x-x0]=(c&0xff000000)|(clamp(Math.round(r))<<16)|(clamp(Math.round(g))<<8)|clamp(Math.round(bl));
            }
        }
        b.setPixels(px,0,bw,x0,y0,bw,bh);
    }

    // ---- liquify ---------------------------------------------------------------------------

    private static void warp(Bitmap b,Faces.Face f,int[] amount,BooleanSupplier stop){
        int w=b.getWidth(), h=b.getHeight();
        float faceW=f.width()*w, faceH=f.height()*h;
        if(faceW<8 || faceH<8)return;
        float axis=(f.x[AXIS_L]+f.x[AXIS_R])*.5f*w;
        float slim=amount[Recipe.SLIM]/100f, big=amount[Recipe.EYES]/100f, nose=amount[Recipe.NOSE]/100f;
        int cpCount=0;
        int maxCp=SLIM_IDX.length+8;
        float[] cpx=new float[maxCp], cpy=new float[maxCp], cdx=new float[maxCp], cdy=new float[maxCp], cpr=new float[maxCp];
        if(slim>0){
            float radius=faceW*.20f;
            for(int i=0;i<SLIM_IDX.length;i++){
                int idx=SLIM_IDX[i];
                float px=f.x[idx]*w, py=f.y[idx]*h;
                float dx=(axis-px)*slim*SLIM_FACTOR*SLIM_WEIGHT[i];
                if(Math.abs(dx)<.05f)continue;
                cpx[cpCount]=px;cpy[cpCount]=py;cdx[cpCount]=dx;cdy[cpCount]=0;cpr[cpCount]=radius;cpCount++;
            }
        }
        if(nose>0){
            float radius=faceW*.13f;
            for(int idx:new int[]{NOSE_L,NOSE_R}){
                float px=f.x[idx]*w, py=f.y[idx]*h;
                float dx=(axis-px)*nose*NOSE_FACTOR;
                if(Math.abs(dx)<.05f)continue;
                cpx[cpCount]=px;cpy[cpCount]=py;cdx[cpCount]=dx;cdy[cpCount]=0;cpr[cpCount]=radius;cpCount++;
            }
        }
        float[] lensCx=new float[2], lensCy=new float[2], lensR=new float[2];
        int lenses=0;
        if(big>0){
            float[][] corners={
                    {f.x[33]*w,f.y[33]*h,f.x[133]*w,f.y[133]*h},
                    {f.x[263]*w,f.y[263]*h,f.x[362]*w,f.y[362]*h}};
            float[][] centers={
                    eyeCenter(f,IRIS_A,33,133,w,h),
                    eyeCenter(f,IRIS_B,263,362,w,h)};
            for(int e=0;e<2;e++){
                float eyeW=(float)Math.hypot(corners[e][2]-corners[e][0],corners[e][3]-corners[e][1]);
                if(eyeW<6)continue;
                lensCx[lenses]=centers[e][0];lensCy[lenses]=centers[e][1];
                lensR[lenses]=eyeW*.95f;lenses++;
            }
        }
        if(cpCount==0 && lenses==0)return;
        float margin=Math.max(faceW*.30f,faceH*.10f);
        int x0=Math.max(0,(int)Math.floor(f.left*w-margin));
        int y0=Math.max(0,(int)Math.floor(f.top*h-margin));
        int x1=Math.min(w-1,(int)Math.ceil(f.right*w+margin));
        int y1=Math.min(h-1,(int)Math.ceil(f.bottom*h+margin));
        int bw=x1-x0+1, bh=y1-y0+1;
        if(bw<2 || bh<2)return;
        int[] src=new int[bw*bh];
        b.getPixels(src,0,bw,x0,y0,bw,bh);
        int bandH=Math.min(64,bh);
        int[] out=new int[bw*bandH];
        for(int by=0;by<bh;by+=bandH){
            check(stop);
            int rows=Math.min(bandH,bh-by);
            for(int yy=by;yy<by+rows;yy++){
                float fy=y0+yy;
                int row=(yy-by)*bw;
                for(int xx=0;xx<bw;xx++){
                    float fx=x0+xx;
                    float offX=0, offY=0;
                    for(int e=0;e<lenses;e++){
                        float lx=fx-lensCx[e], ly=fy-lensCy[e];
                        float r2=lensR[e]*lensR[e];
                        float d2=lx*lx+ly*ly;
                        if(d2>=r2)continue;
                        // Smooth lens falloff: samples closer to the centre blow the eye up.
                        float t=1f-d2/r2;
                        float k=big*LENS_FACTOR*t*t;
                        offX-=lx*k;offY-=ly*k;
                    }
                    if(cpCount>0){
                        float dxs=0, dys=0, cover=0;
                        for(int i=0;i<cpCount;i++){
                            float ux=fx-cpx[i], uy=fy-cpy[i];
                            float r2=cpr[i]*cpr[i];
                            float d2=ux*ux+uy*uy;
                            if(d2>=r2)continue;
                            float t=1f-d2/r2;
                            float wt=t*t;
                            dxs+=wt*cdx[i];dys+=wt*cdy[i];
                            cover+=wt;
                        }
                        if(cover>0){
                            // Fall off to zero at each control circle's rim; only overlapping controls share by coverage.
                            float norm=cover>1f?cover:1f;
                            offX-=dxs/norm;offY-=dys/norm;
                        }
                    }
                    if(offX==0 && offY==0){out[row+xx]=src[yy*bw+xx];continue;}
                    out[row+xx]=sample(src,bw,bh,fx+offX-x0,fy+offY-y0);
                }
            }
            b.setPixels(out,0,bw,x0,y0+by,bw,rows);
        }
    }

    private static int sample(int[] src,int w,int h,float x,float y){
        if(x<0)x=0; if(y<0)y=0;
        if(x>w-1)x=w-1; if(y>h-1)y=h-1;
        int x0=(int)x, y0=(int)y;
        float fx=x-x0, fy=y-y0;
        int x1=x0+1<w?x0+1:x0, y1=y0+1<h?y0+1:y0;
        int c00=src[y0*w+x0], c10=src[y0*w+x1], c01=src[y1*w+x0], c11=src[y1*w+x1];
        float w00=(1-fx)*(1-fy), w10=fx*(1-fy), w01=(1-fx)*fy, w11=fx*fy;
        int a=Math.round(((c00>>>24)*w00+(c10>>>24)*w10+(c01>>>24)*w01+(c11>>>24)*w11));
        int r=Math.round(((c00>>16&255)*w00+(c10>>16&255)*w10+(c01>>16&255)*w01+(c11>>16&255)*w11));
        int g=Math.round(((c00>>8&255)*w00+(c10>>8&255)*w10+(c01>>8&255)*w01+(c11>>8&255)*w11));
        int bl=Math.round(((c00&255)*w00+(c10&255)*w10+(c01&255)*w01+(c11&255)*w11));
        return (clamp(a)<<24)|(clamp(r)<<16)|(clamp(g)<<8)|clamp(bl);
    }
}

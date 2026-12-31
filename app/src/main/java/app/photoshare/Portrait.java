package app.photoshare;

import android.graphics.Bitmap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * CPU portrait retouch working on ARGB_8888 bitmaps: skin texture (masked by skin colour and face
 * ovals), eye/teeth brightening, and landmark-driven liquify. All geometry is expressed relative to
 * the face box, so preview and export stay consistent across resolutions.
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
    private static final int[] INNER_LIPS={78,95,88,178,87,14,317,402,318,324,308,415,310,311,312,13,82,81,80,191};
    private static final int[] IRIS_A={468,469,470,471,472};
    private static final int[] IRIS_B={473,474,475,476,477};
    private static final int AXIS_L=234,AXIS_R=454,NOSE_L=98,NOSE_R=327;
    private static final float LENS_FACTOR=0.26f,SLIM_FACTOR=0.22f,NOSE_FACTOR=0.45f;

    private Portrait(){}

    static void apply(Bitmap b,Recipe p,List<Faces.Face> faces,BooleanSupplier stop){
        if(b==null || p==null || b.isRecycled() || !p.faceEdited())return;
        int amount[]=new int[Recipe.FACE_COUNT];
        for(int i=0;i<amount.length;i++)amount[i]=Math.max(0,Math.min(100,p.face[i]));
        Faces.Face target=pick(faces,p.faceIndex);
        int w=b.getWidth(),h=b.getHeight();
        if(w<16 || h<16)return;
        if(amount[Recipe.SMOOTH]>0 || amount[Recipe.WHITEN]>0 || amount[Recipe.ROSY]>0 || amount[Recipe.CLARITY]>0)
            skin(b,amount,faces,stop);
        if(target==null)return;
        if(amount[Recipe.BRIGHT]>0)eyes(b,target,amount[Recipe.BRIGHT]/100f,stop);
        if(amount[Recipe.TEETH]>0)teeth(b,target,amount[Recipe.TEETH]/100f,stop);
        if(amount[Recipe.SLIM]>0 || amount[Recipe.EYES]>0 || amount[Recipe.NOSE]>0)
            warp(b,target,amount,stop);
    }

    private static Faces.Face pick(List<Faces.Face> faces,int index){
        if(faces==null || faces.isEmpty())return null;
        return faces.get(Math.max(0,Math.min(faces.size()-1,index)));
    }

    private static void check(BooleanSupplier stop){
        if(stop.getAsBoolean())throw new CancellationException();
    }

    private static float clamp01(float v){return v<0?0:Math.min(1,v);}
    private static int clamp(int v){return v<0?0:v>255?255:v;}
    private static float luma(float r,float g,float b){return r*.299f+g*.587f+b*.114f;}
    private static int luma(int r,int g,int b){return (54*r+183*g+19*b)>>8;}

    // ---- skin mask -------------------------------------------------------------------------

    private static float band(float x,float lo,float hi,float feather){
        return clamp01(Math.min((x-(lo-feather))/feather,((hi+feather)-x)/feather));
    }

    private static float skinScore(int r,int g,int b){
        int max=r>g?(r>b?r:b):(g>b?g:b), min=r<g?(r<b?r:b):(g<b?g:b);
        if(max<46 || max-min<10)return 0;
        if(r<=g || r<b)return 0;
        float cb=128f-.168736f*r-.331264f*g+.5f*b;
        float cr=128f+.5f*r-.418688f*g-.081312f*b;
        float m=band(cb,80f,126f,9f)*band(cr,134f,172f,8f);
        float y=(54*r+183*g+19*b)*.00390625f;
        if(y<40f || y>248f)m*=.5f;
        return m;
    }

    private static float faceGate(float nx,float ny,List<Faces.Face> faces){
        if(faces==null || faces.isEmpty())return 1f;
        float best=0;
        for(Faces.Face face:faces){
            float cx=face.centerX(), cy=face.centerY();
            float rx=face.width()*.66f, ry=face.height()*.78f;
            float dx=(nx-cx)/rx, dy=(ny-cy)/ry;
            float d2=dx*dx+dy*dy;
            float g=clamp01((1.12f-d2)/.32f);
            if(g>best)best=g;
        }
        return best;
    }

    private static void skin(Bitmap b,int[] amount,List<Faces.Face> faces,BooleanSupplier stop){
        int w=b.getWidth(), h=b.getHeight();
        int factor=Math.max(1,Math.round(Math.max(w,h)/320f));
        int lw=(w+factor-1)/factor, lh=(h+factor-1)/factor, cells=lw*lh;
        float[] sumR=new float[cells], sumG=new float[cells], sumB=new float[cells], sumSkin=new float[cells];
        int[] count=new int[cells];
        int stride=factor>=4?2:1;
        int[] row=new int[w];
        for(int y=0;y<h;y+=stride){
            if((y&31)==0)check(stop);
            b.getPixels(row,0,w,0,y,w,1);
            int ly=y/factor, baseRow=ly*lw;
            for(int x=0;x<w;x+=stride){
                int c=row[x];
                int idx=baseRow+x/factor;
                int r=c>>16&255, g=c>>8&255, bl=c&255;
                sumR[idx]+=r;sumG[idx]+=g;sumB[idx]+=bl;
                sumSkin[idx]+=skinScore(r,g,bl);
                count[idx]++;
            }
        }
        float[] lowR=new float[cells], lowG=new float[cells], lowB=new float[cells], lowMask=new float[cells];
        for(int y=0, i=0;y<lh;y++){
            float ny=(y+.5f)/lh;
            for(int x=0;x<lw;x++, i++){
                int n=count[i];
                if(n==0){continue;}
                float inv=1f/n;
                lowR[i]=sumR[i]*inv;lowG[i]=sumG[i]*inv;lowB[i]=sumB[i]*inv;
                float gate=faceGate((x+.5f)/lw,ny,faces);
                lowMask[i]=gate<=0?0:sumSkin[i]*inv*gate;
            }
        }
        boxBlur(lowMask,lw,lh,1);
        // A slightly wider blur drives the smoothing base; the mask stays tight to skin edges.
        float[] blurR=lowR.clone(), blurG=lowG.clone(), blurB=lowB.clone();
        boxBlur(blurR,lw,lh,2);
        boxBlur(blurG,lw,lh,2);
        boxBlur(blurB,lw,lh,2);
        int[] x0=new int[w], x1=new int[w];
        float[] xw=new float[w];
        for(int x=0;x<w;x++){
            float fx=(x+.5f)/factor-.5f;
            if(fx<0)fx=0;
            if(fx>lw-1)fx=lw-1;
            int i0=(int)fx;
            x0[x]=i0;
            x1[x]=Math.min(lw-1,i0+1);
            xw[x]=fx-i0;
        }
        float smooth=amount[Recipe.SMOOTH]/100f, white=amount[Recipe.WHITEN]/100f;
        float rosy=amount[Recipe.ROSY]/100f, clarity=amount[Recipe.CLARITY]/100f;
        int bandH=Math.min(64,h);
        int[] pixels=new int[w*bandH];
        for(int y0=0;y0<h;y0+=bandH){
            check(stop);
            int rows=Math.min(bandH,h-y0);
            b.getPixels(pixels,0,w,0,y0,w,rows);
            for(int yy=0;yy<rows;yy++){
                float fy=(y0+yy+.5f)/factor-.5f;
                if(fy<0)fy=0;
                if(fy>lh-1)fy=lh-1;
                int iy=(int)fy, iy1=Math.min(lh-1,iy+1);
                float wy=fy-iy;
                int r0=iy*lw, r1=iy1*lw;
                int offset=yy*w;
                for(int x=0;x<w;x++){
                    int a0=x0[x], a1=x1[x];
                    float ax=xw[x], ax1=1f-ax, wy1=1f-wy;
                    float wa=ax1*wy1, wb=ax*wy1, wc=ax1*wy, wd=ax*wy;
                    float m=lowMask[r0+a0]*wa+lowMask[r0+a1]*wb+lowMask[r1+a0]*wc+lowMask[r1+a1]*wd;
                    if(m<=.003f)continue;
                    float br=blurR[r0+a0]*wa+blurR[r0+a1]*wb+blurR[r1+a0]*wc+blurR[r1+a1]*wd;
                    float bg=blurG[r0+a0]*wa+blurG[r0+a1]*wb+blurG[r1+a0]*wc+blurG[r1+a1]*wd;
                    float bb=blurB[r0+a0]*wa+blurB[r0+a1]*wb+blurB[r1+a0]*wc+blurB[r1+a1]*wd;
                    int c=pixels[offset+x];
                    float r=c>>16&255, g=c>>8&255, bl=c&255;
                    float lo=luma(r,g,bl), lb=luma(br,bg,bb);
                    if(smooth>0){
                        float diff=lo-lb;
                        float edge=1f/(1f+diff*diff/400f);
                        float alpha=Math.min(.92f,smooth*m*edge*.9f);
                        r+=(br-r)*alpha; g+=(bg-g)*alpha; bl+=(bb-bl)*alpha;
                    }
                    if(white>0){
                        float k=white*m*.22f;
                        r+=k*(255f-r); g+=k*(255f-g); bl+=k*(255f-bl);
                    }
                    if(rosy>0){
                        float k=rosy*m;
                        r+=k*11f; g-=k*2f; bl+=k*3f;
                    }
                    if(clarity>0){
                        float hf=lo-lb;
                        float k=clarity*(.3f+.7f*m)*.9f;
                        r+=hf*k; g+=hf*k; bl+=hf*k;
                    }
                    pixels[offset+x]=(c&0xff000000)|(clamp(Math.round(r))<<16)|(clamp(Math.round(g))<<8)|clamp(Math.round(bl));
                }
            }
            b.setPixels(pixels,0,w,0,y0,w,rows);
        }
    }

    /** In-place separable box blur with clamped borders. */
    private static void boxBlur(float[] data,int w,int h,int radius){
        if(radius<=0 || w<2 || h<2)return;
        float[] temp=new float[w*h];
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
            float cx=centers[e][0], cy=centers[e][1];
            float rx=Math.max(4f,eyeW*.62f), ry=Math.max(3f,eyeW*.34f);
            int x0=Math.max(0,(int)Math.floor(cx-rx*1.25f)), x1=Math.min(w-1,(int)Math.ceil(cx+rx*1.25f));
            int y0=Math.max(0,(int)Math.floor(cy-ry*1.3f)), y1=Math.min(h-1,(int)Math.ceil(cy+ry*3.1f));
            if(x1<x0 || y1<y0)continue;
            int bw=x1-x0+1, bh=y1-y0+1;
            int[] px=new int[bw*bh];
            b.getPixels(px,0,bw,x0,y0,bw,bh);
            float ucY=cy+ry*1.3f;
            for(int y=y0;y<=y1;y++){
                if((y&31)==0)check(stop);
                float dyy=(y-cy)/ry, uyy=(y-ucY)/(ry*.78f);
                int row=(y-y0)*bw;
                for(int x=x0;x<=x1;x++){
                    float dxx=(x-cx)/(rx*1.06f);
                    float t=dxx*dxx+dyy*dyy;
                    float eye=clamp01((1.05f-t)/.32f);
                    float ux=(x-cx)/(rx*.92f);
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
        int[] out=new int[bw*bh];
        int bandH=64;
        for(int by=0;by<bh;by+=bandH){
            check(stop);
            int rows=Math.min(bandH,bh-by);
            for(int yy=by;yy<by+rows;yy++){
                float fy=y0+yy;
                int row=yy*bw;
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
                    if(offX==0 && offY==0){out[row+xx]=src[row+xx];continue;}
                    out[row+xx]=sample(src,bw,bh,fx+offX-x0,fy+offY-y0);
                }
            }
            b.setPixels(out,by*bw,bw,x0,y0+by,bw,rows);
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

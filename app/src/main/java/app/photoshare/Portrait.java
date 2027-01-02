package app.photoshare;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import java.io.IOException;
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
    private static final int[] CHIN_IDX={148,377,176,400,149,378};
    private static final float[] CHIN_WEIGHT={.9f,.9f,1f,1f,.7f,.7f};
    private static final int AXIS_L=234,AXIS_R=454,NOSE_L=98,NOSE_R=327;
    // Max displacement at 100%: slim roughly halves the cheek contour's inset, nose only nudges
    // the alar wings. Larger factors pinch the cheeks or squeeze the nose flat.
    private static final float LENS_FACTOR=0.26f,SLIM_FACTOR=0.095f,NOSE_FACTOR=0.16f,CHIN_FACTOR=0.20f;
    // Put part of the fine pore-scale luminance back after smoothing so 100% evens tone without
    // wiping texture (frequency-separation style, like dedicated retouching apps).
    private static final float TEXTURE_KEEP=0.9f;

    private Portrait(){}

    static void apply(Bitmap b,Recipe p,List<Faces.Face> faces,BooleanSupplier stop){
        apply(b,p,faces,(BodySkin.Mask)null,stop);
    }

    static void apply(Bitmap b,Recipe p,List<Faces.Face> faces,Context ctx,BooleanSupplier stop){
        BodySkin.Mask body=null;
        if(ctx!=null && b!=null && p!=null && !b.isRecycled() && p.faceEdited()
                && p.skinEdited()){
            try{body=BodySkin.get().mask(ctx,b,stop);}
            catch(IOException|RuntimeException|LinkageError unavailable){
                // Face whitening and smoothing still stand if body segmentation is unavailable.
            }
        }
        apply(b,p,faces,body,stop);
    }

    static void apply(Bitmap b,Recipe p,List<Faces.Face> faces,BodySkin.Mask body,BooleanSupplier stop){
        if(b==null || p==null || b.isRecycled() || !p.faceEdited())return;
        check(stop);
        int amount[]=new int[Recipe.FACE_COUNT];
        for(int i=0;i<amount.length;i++)amount[i]=Math.max(0,Math.min(100,p.face[i]));
        int w=b.getWidth(),h=b.getHeight();
        if(w<16 || h<16)return;
        float[] whiteFoot=null;
        int bf=bodyGridFactor(w,h);
        int bgw=(w+bf-1)/bf,bgh=(h+bf-1)/bf;
        if(amount[Recipe.WHITEN]>0 && body!=null)whiteFoot=new float[bgw*bgh];
        // Faces turned too far for a reliable mesh (and any face the detector missed) are
        // covered by the segmentation skin classes. meshCover marks the cells the mesh pass
        // already owns so the side passes never double-process them.
        float[] meshCover=body!=null && (amount[Recipe.WHITEN]>0 || amount[Recipe.SMOOTH]>0
                || amount[Recipe.ROSY]>0 || amount[Recipe.CLARITY]>0 || amount[Recipe.BLEMISH]>0)
                ?meshCoverage(faces,w,h,bf,bgw,bgh):null;
        if(faces!=null && (amount[Recipe.WHITEN]>0 || amount[Recipe.SMOOTH]>0 || amount[Recipe.ROSY]>0
                || amount[Recipe.CLARITY]>0 || amount[Recipe.BLEMISH]>0))
            for(Faces.Face f:faces)skin(b,amount,f,body,whiteFoot,stop);
        // Side faces (profile or turned past the mesh limit): the skin-texture sliders reach them
        // through the segmentation mask. Whitening is handled below by bodyWhiten.
        if(body!=null && meshCover!=null)
            sideSkin(b,amount,body,meshCover,bf,bgw,bgh,stop);
        // Body skin (neck, arms, hands) takes the same whitening so skin tone stays consistent
        // with the face; it runs after the face pass and steps aside where the face pass
        // actually whitened (see bodyWhiten). Face-skin outside the mesh-covered faces joins it.
        if(amount[Recipe.WHITEN]>0 && body!=null)
            bodyWhiten(b,amount[Recipe.WHITEN]/100f,whiteFoot,body,meshCover,bf,bgw,bgh,stop);
        if(faces==null || faces.isEmpty())return;
        Faces.Face target=p.targetFace(faces);
        if(target==null)return;
        if(amount[Recipe.BRIGHT]>0 || amount[Recipe.UNDEREYE]>0)
            eyes(b,target,amount[Recipe.BRIGHT]/100f,amount[Recipe.UNDEREYE]/100f,stop);
        if(amount[Recipe.TEETH]>0)teeth(b,target,amount[Recipe.TEETH]/100f,stop);
        if(amount[Recipe.LIP]>0)lips(b,target,amount[Recipe.LIP]/100f,stop);
        if(amount[Recipe.NOSE_HL]>0)noseShade(b,target,amount[Recipe.NOSE_HL]/100f,stop);
        if(amount[Recipe.SLIM]>0 || amount[Recipe.EYES]>0 || amount[Recipe.NOSE]>0 || amount[Recipe.CHIN]>0)
            warp(b,target,amount,body,stop);
    }

    private static void check(BooleanSupplier stop){
        if(stop.getAsBoolean())throw new CancellationException();
    }

    private static float clamp01(float v){return v<0?0:Math.min(1,v);}
    private static float ss(float v){v=clamp01(v);return v*v*(3f-2f*v);}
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

    private static float[][] skinMask(Faces.Face f,int w,int h,int left,int top,int factor,int lw,int lh){
        int cells=lw*lh;
        float[] grown=new float[cells],core=new float[cells];
        for(int pass=0;pass<2;pass++){
            Bitmap grid=Bitmap.createBitmap(lw,lh,Bitmap.Config.ARGB_8888);
            int[] coverage=new int[cells];
            try{
                Canvas canvas=new Canvas(grid);
                Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
                pen.setColor(Color.WHITE);
                Path outline=contour(f,OUTLINE,w,h,left,top,factor);
                canvas.drawPath(outline,pen);
                if(pass==0){
                    // Grow the smoothing mask slightly outward: the face-oval landmarks sit inside
                    // the hairline, so eroding left the outer cheeks and temples untouched. Tints
                    // that change colour strongly (whitening) use the strict mesh instead, otherwise
                    // the grown rim bleaches the hair along the temples.
                    pen.setStyle(Paint.Style.STROKE);
                    pen.setStrokeJoin(Paint.Join.ROUND);
                    pen.setStrokeWidth(Math.max(3f,Math.min(lw,lh)*.06f));
                    canvas.drawPath(outline,pen);
                }
                pen.setStyle(Paint.Style.FILL_AND_STROKE);
                pen.setColor(Color.BLACK);
                pen.setStrokeWidth(Math.max(3f,Math.min(lw,lh)*.045f));
                // Smoothing and colour tints skip the brows entirely, but whitening must keep
                // lightening the skin between and around brow hairs; those are protected per
                // pixel instead (dark pixels are left alone), so no blocked-out brow patches.
                // Lips stay in the whitening core for the same reason: excavating the lip
                // polygon (plus its stroke) left an unwhitened ring of skin around the mouth.
                // Lips themselves keep their colour through the skin-similarity keep gate and
                // the per-pixel brightness gate below; only their specular highlights lighten.
                for(int[] feature:pass==0?new int[][]{EYE_A,EYE_B,BROW_A,BROW_B,OUTER_LIPS}
                        :new int[][]{EYE_A,EYE_B})
                    canvas.drawPath(contour(f,feature,w,h,left,top,factor),pen);
                grid.getPixels(coverage,0,lw,0,0,lw,lh);
            }finally{grid.recycle();}
            float[] dst=pass==0?grown:core;
            for(int i=0;i<cells;i++)dst[i]=(coverage[i]&255)/255f;
        }
        return new float[][]{grown,core};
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

    private static float similarity(float rg,float gb,float l,float[] ref){
        if(ref==null)return 0;
        float a=rg-ref[0],b=gb-ref[1];
        float sim=clamp01((2600-a*a-b*b)/2200f);
        if(sim<1f && l>150f){
            // Specular highlights keep the hue of skin but wash out its chroma, so the plain
            // distance rejects them and leaves an unretouched patch on shiny foreheads. Accept
            // bright pixels whose hue still matches the reference; only ever raises confidence,
            // so hair and background (outside the mesh) are unaffected.
            float mag2=rg*rg+gb*gb,ref2=ref[0]*ref[0]+ref[1]*ref[1];
            if(mag2>1f && ref2>1f){
                float hd=Math.abs(rg*ref[1]-gb*ref[0])/(float)Math.sqrt(mag2*ref2);
                float hue=clamp01((.55f-hd)/.30f);
                float bright=clamp01((l-150f)/40f);
                float washed=clamp01(mag2/ref2*2f);
                sim=Math.max(sim,hue*bright*washed);
            }
        }
        return sim;
    }

    // The face-oval landmarks stop inside the hairline, so skin above the top arc is outside
    // the mesh (and the processing rect). Use the colour of the skin just inside that arc as a
    // reference: hair and hats differ clearly in chroma or brightness and stay untouched.
    private static float[] foreheadRef(int lw,int lh,int topRow,int bandRows,int cx0,int cx1,float[] mask,float[] r,float[] g,float[] b){
        float sr=0,sg=0,sb=0,sum=0;
        for(int gy=Math.max(0,topRow);gy<Math.min(lh,topRow+bandRows);gy++){
            for(int gx=Math.max(0,cx0);gx<Math.min(lw,cx1);gx++){
                int i=gy*lw+gx;
                if(mask[i]<.7f)continue;
                float l=luma(r[i],g[i],b[i]);
                if(l<25f)continue;
                float wt=mask[i];
                sr+=r[i]*wt;sg+=g[i]*wt;sb+=b[i]*wt;sum+=wt;
            }
        }
        if(sum<4f)return null;
        sr/=sum;sg/=sum;sb/=sum;
        float l=luma(sr,sg,sb);
        return new float[]{(sr-sg)/(l+8f),(sg-sb)/(l+8f),l};
    }

    private static float foreheadSkin(float r,float g,float b,float[] ref){
        float l=luma(r,g,b);
        float lo=ref[2]*.38f,hi=ref[2]*1.85f;
        if(l<lo || l>hi)return 0;
        float k=1f/(l+8f);
        float d=Math.abs((r-g)*k-ref[0])+Math.abs((g-b)*k-ref[1]);
        float chroma=clamp01((.18f-d)/.07f);
        if(chroma<=0 && l>ref[2]*1.2f){
            // Washed-out specular highlight: chroma is much weaker than the reference but the
            // hue direction still matches skin. Judge the hue angle on unnormalised chroma.
            float rg=r-g,gb=g-b;
            float srg=ref[0]*(ref[2]+8f),sgb=ref[1]*(ref[2]+8f);
            float mag2=rg*rg+gb*gb,ref2=srg*srg+sgb*sgb;
            if(mag2>4f && ref2>4f){
                float hd=Math.abs(rg*sgb-gb*srg)/(float)Math.sqrt(mag2*ref2);
                if(hd<.40f)chroma=.8f;
            }
        }
        float light=clamp01((l-lo)/Math.max(1f,ref[2]*.12f));
        return chroma*light;
    }

    private static void skin(Bitmap b,int[] amount,Faces.Face f,BodySkin.Mask seg,float[] foot,BooleanSupplier stop){
        check(stop);
        int w=b.getWidth(), h=b.getHeight();
        int left=Math.max(0,(int)(f.left*w)),faceTop=Math.max(0,(int)(f.top*h));
        int right=Math.min(w,(int)Math.ceil(f.right*w));
        int width=right-left,faceH=Math.min(h,(int)Math.ceil(f.bottom*h))-faceTop;
        if(width<8 || faceH<8)return;
        // Retain the original smoothing scale, but keep enough cells for small faces in groups.
        int factor=Math.max(1,Math.min(Math.round(Math.max(w,h)/320f),Math.round(Math.max(width,faceH)/128f)));
        // Skin above the mesh (upper forehead up to the hairline) is reached by padding the
        // region upward; the colour gate decides exactly where it ends. 31% covers hairlines
        // that sit clearly above the mesh top arc.
        int top=Math.max(0,faceTop-Math.round(faceH*.31f));
        int height=Math.min(h,(int)Math.ceil(f.bottom*h))-top;
        int lw=(width+factor-1)/factor,lh=(height+factor-1)/factor,cells=lw*lh;
        // Per-cell average of the whitening strength actually applied, splatted into the
        // shared body-whitening footprint so bodyWhiten can avoid stacking on top of it.
        float[] ksum=null;int[] kn=null;
        if(foot!=null && amount[Recipe.WHITEN]>0){ksum=new float[cells];kn=new int[cells];}
        float[][] masks=skinMask(f,w,h,left,top,factor,lw,lh);
        float[] mask=masks[0], core=masks[1];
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
                if((c>>>24)==0)continue;
                red[i]+=c>>16&255;green[i]+=c>>8&255;blue[i]+=c&255;
                count[i]++;
            }
        }
        for(int i=0;i<cells;i++){
            if(count[i]==0){mask[i]=0;core[i]=0;continue;}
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
        // Reference skin tone for extending above the mesh top, from a band clearly inside the
        // forehead. The strip right below the top arc can be fringe hair on some photos, so two
        // deeper candidate bands are sampled and the brighter (actual skin) one wins.
        float axisX=(f.x[234]+f.x[454])*w*.5f;
        int cx0=(int)((axisX-.35f*f.width()*w-left)/factor),cx1=(int)((axisX+.35f*f.width()*w-left)/factor)+1;
        float[] forehead=foreheadRef(lw,lh,(faceTop-top)/factor+Math.round(faceH*.08f/factor),
                Math.max(1,Math.round(faceH*.16f/factor)),cx0,cx1,core,red,green,blue);
        float[] forehead2=foreheadRef(lw,lh,(faceTop-top)/factor+Math.round(faceH*.16f/factor),
                Math.max(1,Math.round(faceH*.20f/factor)),cx0,cx1,core,red,green,blue);
        if(forehead2!=null && (forehead==null || forehead2[2]>forehead[2]))forehead=forehead2;
        if(forehead!=null && forehead[2]<70f)forehead=null;
        float smooth=amount[Recipe.SMOOTH]/100f,white=amount[Recipe.WHITEN]/100f;
        float rosy=amount[Recipe.ROSY]/100f,clarity=amount[Recipe.CLARITY]/100f;
        float blemish=amount[Recipe.BLEMISH]/100f;
        boolean detail=smooth>0 || clarity>0 || blemish>0;
        float[] scratch=new float[cells];
        for(int i=0;i<cells;i++){
            float rg=red[i]-green[i],gb=green[i]-blue[i];
            float skin=Math.max(similarity(rg,gb,luma(red[i],green[i],blue[i]),cheekA),
                    similarity(rg,gb,luma(red[i],green[i],blue[i]),cheekB));
            float keep=skin*clamp01((luma(red[i],green[i],blue[i])-10f)/28f);
            scratch[i]=keep;
            mask[i]*=keep;
            core[i]*=keep;
        }
        if(seg!=null){
            // A turned or tilted head leaves part of the visible cheek outside the mesh
            // outline (MediaPipe fits only the visible geometry), and the segmentation marks
            // that strip face-skin, which bodyWhiten excludes - so neither pass covers it and
            // an unwhitened band runs down the far side of the face. Extend the masks into
            // segmentation-confirmed face skin, bounded by a margin around the mesh so the
            // extension cannot reach ears, hair masses or the far jaw edge.
            float minGX=Float.MAX_VALUE,maxGX=-Float.MAX_VALUE,minGY=Float.MAX_VALUE,maxGY=-Float.MAX_VALUE;
            for(int j:OUTLINE){
                float gx=(f.x[j]*w-left)/factor, gy=(f.y[j]*h-top)/factor;
                if(gx<minGX)minGX=gx; if(gx>maxGX)maxGX=gx;
                if(gy<minGY)minGY=gy; if(gy>maxGY)maxGY=gy;
            }
            float mrg=f.width()*w*.30f/factor;
            int gx0=Math.max(0,(int)Math.floor(minGX-mrg)),gx1=Math.min(lw-1,(int)Math.ceil(maxGX+mrg));
            int gy0=Math.max(0,(int)Math.floor(minGY-mrg)),gy1=Math.min(lh-1,(int)Math.ceil(maxGY+mrg));
            for(int gy=gy0;gy<=gy1;gy++){
                float sy=((gy+.5f)*factor+top)*seg.h/(float)h-.5f;
                for(int gx=gx0;gx<=gx1;gx++){
                    int i=gy*lw+gx;
                    float sx=((gx+.5f)*factor+left)*seg.w/(float)w-.5f;
                    float sf=sampleBilinear(seg.face,seg.w,seg.h,sx,sy);
                    if(sf<.3f)continue;
                    float ext=clamp01((sf-.3f)/.5f)*scratch[i];
                    if(ext>core[i])core[i]=ext;
                    if(ext>mask[i])mask[i]=ext;
                }
            }
        }
        if(forehead!=null){
            // Grow the mask upward from the top arc, column by column, while the cells stay
            // skin: reaches the true hairline on any head pose. When the segmentation is
            // available it decides skin vs hair directly (colour alone cannot on warm brown
            // fringes); the colour gate only modulates confidence. Without segmentation the
            // colour gate alone decides, with a smaller height cap and a rule against
            // climbing temple hairline edges to stay conservative.
            int maxUp=Math.max(1,Math.round(faceH*(seg!=null?.45f:.18f)/factor));
            int capTop=Math.round(faceH*.22f/factor);
            for(int gx=0;gx<lw;gx++){
                int start=-1;
                for(int gy=0;gy<lh;gy++){
                    if(mask[gy*lw+gx]>0){start=gy;break;}
                }
                if(start<=0)continue;
                if(seg==null && start>capTop)continue;
                // The strict core has no outward stroke, so the stroke band right above the
                // mesh edge carries mask but no core; whitening reads core, and without this
                // fill it leaves an unwhitened stripe across the upper forehead.
                for(int gy=start;gy<lh;gy++){
                    int i=gy*lw+gx;
                    if(mask[i]<=0)break;
                    if(core[i]>=.5f)break;
                    if(seg!=null){
                        float px=left+(gx+.5f)*factor,py=top+(gy+.5f)*factor;
                        int mx=Math.min(seg.w-1,Math.max(0,Math.round(px*seg.w/w)));
                        int my=Math.min(seg.h-1,Math.max(0,Math.round(py*seg.h/h)));
                        if(seg.face[my*seg.w+mx]<.3f)break;
                    }
                    if(core[i]<mask[i])core[i]=mask[i];
                }
                float ext=1f;
                for(int k=1;k<=maxUp && start-k>=0;k++){
                    int gy=start-k,i=gy*lw+gx;
                    if(count[i]==0)break;
                    float fs=foreheadSkin(red[i],green[i],blue[i],forehead);
                    if(seg!=null){
                        float px=left+(gx+.5f)*factor,py=top+(gy+.5f)*factor;
                        int mx=Math.min(seg.w-1,Math.max(0,Math.round(px*seg.w/w)));
                        int my=Math.min(seg.h-1,Math.max(0,Math.round(py*seg.h/h)));
                        if(seg.face[my*seg.w+mx]<.3f)break;
                        // Segmentation is authoritative for skin vs hair; the colour gate only
                        // modulates, floored so one odd cell cannot dim the whole column.
                        fs=Math.max(.7f,fs);
                    }else if(fs<=0f)break;
                    ext=fs;
                    float e=ext*(1f-k/(maxUp+1f));
                    if(e>mask[i])mask[i]=e;
                    if(e>core[i])core[i]=e;
                }
            }
        }
        // Local skin colour: cell tone masked and blurred (normalised by skin coverage) so hair
        // and lip colours cannot bleed in. Whitening reads it even when no detail effect runs:
        // the smoothing mask zeroes brow cells, so the reference under a brow is the clean skin
        // around it, which lets the per-pixel gate keep brow hairs dark at any grid scale.
        float[] sRed=null,sGreen=null,sBlue=null;
        if(detail){
            // Normalise the blur by skin coverage so hair and lip colours cannot bleed into skin.
            float[] weights=mask.clone();
            boxBlur(weights,lw,lh,2,scratch);
            sRed=red.clone();sGreen=green.clone();sBlue=blue.clone();
            for(float[] channel:new float[][]{sRed,sGreen,sBlue}){
                for(int i=0;i<cells;i++)channel[i]*=mask[i];
                boxBlur(channel,lw,lh,2,scratch);
                for(int i=0;i<cells;i++)if(weights[i]>.0001f)channel[i]/=weights[i];
            }
        }
        // Clean skin tone around each cell for whitening, spread wider than the brow cut-out so
        // a cell inside the brow band receives the surrounding skin tone as reference.
        float[] wRed=null,wGreen=null,wBlue=null;
        if(white>0){
            int wr=Math.max(4,Math.round(Math.min(lw,lh)*.10f));
            float[][] ref=localSkinReference(core,red,green,blue,lw,lh,wr,scratch);
            wRed=ref[0];wGreen=ref[1];wBlue=ref[2];
        }
        float[] feather=mask.clone();
        int fr=Math.max(1,Math.min(lw,lh)/80);
        boxBlur(feather,lw,lh,fr,scratch);
        for(int i=0;i<cells;i++)mask[i]=Math.min(mask[i],feather[i]);
        // Whitening has its own mask (without the brow cut-outs), so feather it separately.
        float[] coreFeather=white>0?core.clone():null;
        if(coreFeather!=null){
            boxBlur(coreFeather,lw,lh,fr,scratch);
            for(int i=0;i<cells;i++)core[i]=Math.min(core[i],coreFeather[i]);
        }

        int[] x0=new int[width],x1=new int[width];
        float[] xw=new float[width];
        for(int x=0;x<width;x++){
            float fx=Math.min(lw-1,Math.max(0,(x+.5f)/factor-.5f));
            x0[x]=(int)fx;
            x1[x]=Math.min(lw-1,x0[x]+1);
            xw[x]=fx-x0[x];
        }
        // Rosy blush stays strongest over each cheek instead of tinting the whole face flat.
        float cheekR=Math.max(4f,f.width()*w*.32f), invCheek=1f/(cheekR*cheekR);
        float cAx=f.x[50]*w-left, cAy=f.y[50]*h-top, cBx=f.x[280]*w-left, cBy=f.y[280]*h-top;
        int bandH=Math.min(64,height);
        int[] pixels=new int[width*bandH];
        // Cached original luma of the whole rect: the fine-blur halo of a band must read
        // untouched pixels, otherwise every band boundary picks up the previous band's
        // write-back and leaves a thin horizontal seam across the face.
        float[] allLuma=null;
        if(smooth>0 && (long)width*height<=10_000_000L){
            allLuma=new float[width*height];
            int[] cacheLine=new int[width];
            for(int y=0;y<height;y++){
                b.getPixels(cacheLine,0,width,left,top+y,width,1);
                int off=y*width;
                for(int x=0;x<width;x++){
                    int c=cacheLine[x];
                    allLuma[off+x]=luma(c>>16&255,c>>8&255,c&255);
                }
            }
        }
        for(int y0=0;y0<height;y0+=bandH){
            check(stop);
            int rows=Math.min(bandH,height-y0);
            b.getPixels(pixels,0,width,left,top+y0,width,rows);
            float[] fineLuma=null;
            if(smooth>0){
                // Pore-scale base (7x7 box) so part of the fine luminance can be kept after smoothing.
                int halo=3,lr=rows+halo*2;
                float[] lum=new float[lr*width],hb=new float[lr*width];
                int[] line=new int[width];
                for(int ry=0;ry<lr;ry++){
                    int sy=Math.min(height-1,Math.max(0,y0+ry-halo));
                    int off=ry*width;
                    if(allLuma!=null){
                        int src=sy*width;
                        for(int x=0;x<width;x++)lum[off+x]=allLuma[src+x];
                    }else{
                        b.getPixels(line,0,width,left,top+sy,width,1);
                        for(int x=0;x<width;x++){
                            int c=line[x];
                            lum[off+x]=luma(c>>16&255,c>>8&255,c&255);
                        }
                    }
                }
                float scale=1f/(halo*2+1);
                for(int ry=0;ry<lr;ry++){
                    int off=ry*width;
                    float sum=0;
                    for(int k=-halo;k<=halo;k++)sum+=lum[off+Math.max(0,Math.min(width-1,k))];
                    hb[off]=sum*scale;
                    for(int x=1;x<width;x++){
                        sum+=lum[off+Math.min(width-1,x+halo)]-lum[off+Math.max(0,x-halo-1)];
                        hb[off+x]=sum*scale;
                    }
                }
                fineLuma=new float[rows*width];
                for(int yy=0;yy<rows;yy++){
                    int cy=yy+halo;
                    for(int x=0;x<width;x++){
                        float sum=0;
                        for(int k=-halo;k<=halo;k++)sum+=hb[(cy+k)*width+x];
                        fineLuma[yy*width+x]=sum*scale;
                    }
                }
            }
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
                    float mt=white>0?core[r0+a0]*wa+core[r0+a1]*wb+core[r1+a0]*wc+core[r1+a1]*wd:m;
                    if(m<=.003f && mt<=.003f)continue;
                    int c=pixels[offset+x];
                    if((c>>>24)==0)continue;
                    float r=c>>16&255,g=c>>8&255,bl=c&255;
                    float srcLuma=luma(r,g,bl);
                    if(factor>1){
                        // Reject fine coloured details that disappeared into a grid average.
                        float sim=Math.max(similarity(r-g,g-bl,srcLuma,cheekA),similarity(r-g,g-bl,srcLuma,cheekB));
                        m=Math.min(m,sim);
                        if(white>0)mt=Math.min(mt,sim);
                        if(m<=.003f && mt<=.003f)continue;
                    }
                    float hf=0,spot=0;
                    float sr=0,sg=0,sb=0;
                    if(detail){
                        sr=sRed[r0+a0]*wa+sRed[r0+a1]*wb+sRed[r1+a0]*wc+sRed[r1+a1]*wd;
                        sg=sGreen[r0+a0]*wa+sGreen[r0+a1]*wb+sGreen[r1+a0]*wc+sGreen[r1+a1]*wd;
                        sb=sBlue[r0+a0]*wa+sBlue[r0+a1]*wb+sBlue[r1+a0]*wc+sBlue[r1+a1]*wd;
                        float br=sr,bg=sg,bb=sb;
                        float diff=srcLuma-luma(br,bg,bb);
                        if(blemish>0 && diff<-6f){
                            // Dark specks (acne marks, freckles): blend toward the local skin tone and lift.
                            spot=clamp01((-diff-6f)/14f);
                            float bk=blemish*m*spot*.85f;
                            r+=(br-r)*bk;g+=(bg-g)*bk;bl+=(bb-bl)*bk;
                            r+=bk*7f;g+=bk*7f;bl+=bk*7f;
                        }
                        // Keep part of the fine high-frequency detail so full strength still reads as
                        // skin with pores instead of a plastic smear.
                        // Pixels brighter than their neighbourhood (oily highlights) are pulled
                        // much more weakly, or smoothing drags them toward the hair above the
                        // forehead and leaves a dark band on the shine.
                        float alpha=smooth*m*.62f/(1f+diff*diff/500f);
                        if(diff>0f)alpha*=.35f;
                        r+=(br-r)*alpha;g+=(bg-g)*alpha;bl+=(bb-bl)*alpha;
                        if(fineLuma!=null){
                            float keep=TEXTURE_KEEP*alpha*(1f-.85f*spot);
                            float d=(srcLuma-fineLuma[offset+x])*keep;
                            r+=d;g+=d;bl+=d;
                        }
                        // Soft-limited unsharp mask: adds visible micro-contrast without
                        // turning pores and sensor noise into harsh grit at 100%.
                        hf=diff*clarity*m*.32f;
                        hf=Math.max(-8f,Math.min(8f,hf));
                    }
                    if(white>0){
                        // Lift luma with a slight desaturation so 100% reads as brighter, cleaner
                        // skin while keeping the warm undertone instead of a chalky grey mask.
                        // Brow hairs, lashes and stray strands are much darker than the clean skin
                        // around them; fade whitening out on them so brows stay crisp instead of
                        // leaving a blocked-out patch around the brow polygon.
                        float refL=luma(
                                wRed[r0+a0]*wa+wRed[r0+a1]*wb+wRed[r1+a0]*wc+wRed[r1+a1]*wd,
                                wGreen[r0+a0]*wa+wGreen[r0+a1]*wb+wGreen[r1+a0]*wc+wGreen[r1+a1]*wd,
                                wBlue[r0+a0]*wa+wBlue[r0+a1]*wb+wBlue[r1+a0]*wc+wBlue[r1+a1]*wd);
                        float wg=refL<8f?0f:clamp01((srcLuma-.55f*refL)/Math.max(6f,.35f*refL));
                        float k=white*mt*wg;
                        if(ksum!=null && k>.003f){
                            ksum[(wy<.5f?r0:r1)+(ax<.5f?a0:a1)]+=k;
                            kn[(wy<.5f?r0:r1)+(ax<.5f?a0:a1)]++;
                        }
                        // Base term makes bright highlights lighten too; pure (255-L) scaling
                        // leaves shiny foreheads behind and they end up looking untouched.
                        float lift=k*(.10f*(255f-srcLuma)+.03f*srcLuma);
                        float ds=1f-k*.12f;
                        r=srcLuma+lift+(r-srcLuma)*ds;
                        g=srcLuma+lift+(g-srcLuma)*ds;
                        bl=srcLuma+lift+(bl-srcLuma)*ds;
                    }
                    if(rosy>0){
                        float gx=x-cAx,gy=y0+yy-cAy,hx=x-cBx,hy=y0+yy-cBy;
                        float best=Math.max(0f,1f-(gx*gx+gy*gy)*invCheek);
                        best=Math.max(best,Math.max(0f,1f-(hx*hx+hy*hy)*invCheek));
                        float k=rosy*m*(.15f+.85f*best);
                        r+=k*24f;g-=k*3f;bl+=k*2f;
                    }
                    r+=hf;g+=hf;bl+=hf;
                    pixels[offset+x]=(c&0xff000000)|(clamp(Math.round(r))<<16)|(clamp(Math.round(g))<<8)|clamp(Math.round(bl));
                }
            }
            b.setPixels(pixels,0,width,left,top+y0,width,rows);
        }
        if(ksum!=null){
            int bf=bodyGridFactor(w,h);
            int fgw=(w+bf-1)/bf,fgh=(h+bf-1)/bf;
            for(int gy=0;gy<lh;gy++){
                int py=top+Math.min(height-1,Math.round((gy+.5f)*factor));
                int by=Math.min(fgh-1,Math.max(0,(int)((py+.5f)/bf-.5f)));
                for(int gx=0;gx<lw;gx++){
                    int ci=gy*lw+gx;
                    if(kn[ci]<=0)continue;
                    float kavg=ksum[ci]/kn[ci];
                    int px=left+Math.min(width-1,Math.round((gx+.5f)*factor));
                    int bx=Math.min(fgw-1,Math.max(0,(int)((px+.5f)/bf-.5f)));
                    int bi=by*fgw+bx;
                    if(kavg>foot[bi])foot[bi]=kavg;
                }
            }
        }
    }

    // Skin-weighted local tone. Starting from the face outline (without the brow cut-outs),
    // iterative passes discard cells much darker than the current estimate, i.e. brow hairs
    // and stray strands, so the reference converges on clean local skin with no polygon seam.
    private static float[][] localSkinReference(float[] base,float[] red,float[] green,float[] blue,int lw,int lh,int radius,float[] scratch){
        int cells=lw*lh;
        float[] w=base.clone();
        float[][] out=new float[3][cells];
        float[][] src={red,green,blue};
        for(int pass=0;pass<3;pass++){
            float[] wb=w.clone();
            boxBlur(wb,lw,lh,radius,scratch);
            for(int c=0;c<3;c++){
                float[] ch=out[c];
                for(int i=0;i<cells;i++)ch[i]=src[c][i]*w[i];
                boxBlur(ch,lw,lh,radius,scratch);
                for(int i=0;i<cells;i++){
                    // With barely any skin coverage nearby the normalised average explodes into
                    // garbage (huge reference luma) and the luma gate then kills whitening in
                    // the topmost flooded rows; fall back to the cell's own tone instead.
                    if(wb[i]>.05f)ch[i]/=wb[i];
                    else ch[i]=src[c][i];
                }
            }
            if(pass==2)break;
            for(int i=0;i<cells;i++){
                if(base[i]<=0)continue;
                float refL=luma(out[0][i],out[1][i],out[2][i]);
                if(refL<8f){w[i]=0;continue;}
                float cellL=luma(red[i],green[i],blue[i]);
                w[i]=base[i]*clamp01((cellL-.80f*refL)/Math.max(3f,.10f*refL));
            }
        }
        return out;
    }

    // ---- body skin whitening ---------------------------------------------------------------

    // Body skin (neck, arms, hands, legs) gets the same luma lift as the face so touching skin
    // keeps one colour. The selfie-multiclass mask decides where skin is; the face outline is
    // crossfaded out because the face pass already whitens that area.
    private static void bodyWhiten(Bitmap b,float white,float[] foot,BodySkin.Mask seg,float[] meshCover,
                                   int factor,int gw,int gh,BooleanSupplier stop){
        check(stop);
        int w=b.getWidth(),h=b.getHeight();
        int cells=gw*gh;
        // The mesh pass reports the strength it actually applied per cell in foot. Those cells
        // are left to the face pass; body skin keeps its old handling while face-skin outside
        // the mesh footprint (side profiles, or faces the landmarker could not fit) joins this
        // pass instead of being excluded forever. A hand over the chin still stays untouched:
        // the mesh pass owns the covered cells, not a geometric oval.
        float[] segW=new float[cells],skinW=new float[cells];
        for(int gy=0;gy<gh;gy++){
            float sy=((gy+.5f)*factor)*seg.h/(float)h-.5f;
            int base=gy*gw;
            for(int gx=0;gx<gw;gx++){
                float sx=((gx+.5f)*factor)*seg.w/(float)w-.5f;
                float body=sampleBilinear(seg.body,seg.w,seg.h,sx,sy);
                float face=sampleBilinear(seg.face,seg.w,seg.h,sx,sy);
                float cover=meshCover!=null?meshCover[base+gx]:0f;
                float skin=Math.max(body,face*Math.max(0f,1f-cover));
                segW[base+gx]=skin;
                skinW[base+gx]=skin*Math.max(0f,1f-foot[base+gx]);
            }
        }
        // Cell tone, then a skin-weighted blur as the local body-skin brightness reference.
        float[] red=new float[cells],green=new float[cells],blue=new float[cells];
        int[] count=new int[cells];
        int stride=Math.max(1,factor/2);
        int[] row=new int[w];
        for(int y=0;y<h;y+=stride){
            if((y&127)==0)check(stop);
            b.getPixels(row,0,w,0,y,w,1);
            int base=y/factor*gw;
            for(int x=0;x<w;x+=stride){
                int i=base+x/factor,c=row[x];
                if((c>>>24)==0)continue;
                red[i]+=c>>16&255;green[i]+=c>>8&255;blue[i]+=c&255;
                count[i]++;
            }
        }
        for(int i=0;i<cells;i++){
            if(count[i]==0)continue;
            float k=1f/count[i];
            red[i]*=k;green[i]*=k;blue[i]*=k;
        }
        float[] weights=segW.clone(),scratch=new float[cells];
        boxBlur(weights,gw,gh,2,scratch);
        float[] refL=new float[cells];
        for(float[] channel:new float[][]{red,green,blue}){
            for(int i=0;i<cells;i++)channel[i]*=segW[i];
            boxBlur(channel,gw,gh,2,scratch);
            for(int i=0;i<cells;i++)if(weights[i]>.0001f)channel[i]/=weights[i];
        }
        for(int i=0;i<cells;i++)if(weights[i]>.0001f)refL[i]=luma(red[i],green[i],blue[i]);

        int[] x0=new int[w],x1=new int[w];
        float[] xw=new float[w];
        for(int x=0;x<w;x++){
            float fx=Math.min(gw-1,Math.max(0,(x+.5f)/factor-.5f));
            x0[x]=(int)fx;
            x1[x]=Math.min(gw-1,x0[x]+1);
            xw[x]=fx-x0[x];
        }
        int bandH=Math.min(64,h);
        int[] pixels=new int[w*bandH];
        for(int y0=0;y0<h;y0+=bandH){
            check(stop);
            int rows=Math.min(bandH,h-y0);
            b.getPixels(pixels,0,w,0,y0,w,rows);
            for(int yy=0;yy<rows;yy++){
                float fy=Math.min(gh-1,Math.max(0,(y0+yy+.5f)/factor-.5f));
                int iy=(int)fy,r0=iy*gw,r1=Math.min(gh-1,iy+1)*gw;
                float wy=fy-iy,wy1=1f-wy;
                int offset=yy*w;
                for(int x=0;x<w;x++){
                    int a0=x0[x],a1=x1[x];
                    float ax=xw[x],ax1=1f-ax;
                    float wa=ax1*wy1,wb=ax*wy1,wc=ax1*wy,wd=ax*wy;
                    float sw=skinW[r0+a0]*wa+skinW[r0+a1]*wb+skinW[r1+a0]*wc+skinW[r1+a1]*wd;
                    if(sw<=.003f)continue;
                    int c=pixels[offset+x];
                    if((c>>>24)==0)continue;
                    float r=c>>16&255,g=c>>8&255,bl=c&255;
                    float srcLuma=luma(r,g,bl);
                    float lr=refL[r0+a0]*wa+refL[r0+a1]*wb+refL[r1+a0]*wc+refL[r1+a1]*wd;
                    if(lr<8f)continue;
                    // Stay off dark hair/straps and off bright clothes the mask may have caught.
                    // The low floor is generous: shadowed skin (between the fingers, under the
                    // chin) must still lighten a little or it stands out as an unwhitened patch
                    // next to the lit skin; hair and straps are already excluded by the
                    // segmentation weight, so this gate only has to skip the darkest creases.
                    float low=clamp01((srcLuma-.55f*lr)/Math.max(6f,.30f*lr));
                    float high=clamp01((1.55f*lr-srcLuma)/Math.max(6f,.18f*lr));
                    float k=white*sw*Math.min(low,high);
                    if(k<=.002f)continue;
                    float lift=k*(.10f*(255f-srcLuma)+.03f*srcLuma);
                    float ds=1f-k*.12f;
                    r=srcLuma+lift+(r-srcLuma)*ds;
                    g=srcLuma+lift+(g-srcLuma)*ds;
                    bl=srcLuma+lift+(bl-srcLuma)*ds;
                    pixels[offset+x]=(c&0xff000000)|(clamp(Math.round(r))<<16)|(clamp(Math.round(g))<<8)|clamp(Math.round(bl));
                }
            }
            b.setPixels(pixels,0,w,0,y0,w,rows);
        }
    }

    // Body-whitening grid scale, shared with the face pass so the whitening footprint the
    // face pass reports can be sampled cell-for-cell by bodyWhiten.
    private static int bodyGridFactor(int w,int h){return Math.max(1,Math.round(Math.max(w,h)/360f));}

    // Rectangles the mesh face pass can reach: its masks extend ~30% of the face width past
    // the outline, ~45% of the face height above it for the forehead and a little below the chin.
    private static float[] meshCoverage(List<Faces.Face> faces,int w,int h,int factor,int gw,int gh){
        float[] cover=new float[gw*gh];
        if(faces!=null)for(Faces.Face f:faces){
            float fw=f.width()*w,fh=f.height()*h;
            float left=f.left*w-.36f*fw,right=f.right*w+.36f*fw;
            float top=f.top*h-.84f*fh,bottom=f.bottom*h+.08f*fh;
            int gx0=Math.max(0,(int)Math.floor(left/factor)),gx1=Math.min(gw-1,(int)Math.floor(right/factor));
            int gy0=Math.max(0,(int)Math.floor(top/factor)),gy1=Math.min(gh-1,(int)Math.floor(bottom/factor));
            for(int gy=gy0;gy<=gy1;gy++)for(int gx=gx0;gx<=gx1;gx++)cover[gy*gw+gx]=1f;
        }
        return cover;
    }

    // ---- side-face skin retouching ---------------------------------------------------------

    // Skin-texture sliders (smooth, rosy, clarity, blemish) for faces without a usable mesh.
    // The segmentation's face-skin class outside meshCover decides where to work, tiny stray
    // blobs are ignored, and the same local-tone luma gate the mesh pass uses keeps visible
    // eyes, brows and lips from being tinted, speckled away or sharpened as skin. Whitening is
    // handled separately by bodyWhiten.
    private static void sideSkin(Bitmap b,int[] amount,BodySkin.Mask seg,float[] meshCover,
                                 int factor,int gw,int gh,BooleanSupplier stop){
        if(seg==null)return;
        float smooth=amount[Recipe.SMOOTH]/100f,rosy=amount[Recipe.ROSY]/100f;
        float clarity=amount[Recipe.CLARITY]/100f,blemish=amount[Recipe.BLEMISH]/100f;
        if(smooth<=0f && rosy<=0f && clarity<=0f && blemish<=0f)return;
        check(stop);
        int w=b.getWidth(),h=b.getHeight(),cells=gw*gh;
        float[] weight=new float[cells];
        for(int gy=0;gy<gh;gy++){
            float sy=((gy+.5f)*factor)*seg.h/(float)h-.5f;
            int base=gy*gw;
            for(int gx=0;gx<gw;gx++){
                if(meshCover[base+gx]>=.5f)continue;
                float sx=((gx+.5f)*factor)*seg.w/(float)w-.5f;
                float face=sampleBilinear(seg.face,seg.w,seg.h,sx,sy);
                if(face>.45f)weight[base+gx]=face;
            }
        }
        dropSmallBlobs(weight,gw,gh);
        float blobArea=0f,blobX=0f,blobY=0f;
        for(int gy=0;gy<gh;gy++){
            int base=gy*gw;
            for(int gx=0;gx<gw;gx++){
                float v=weight[base+gx];
                if(v<=0f)continue;
                blobArea+=v;blobX+=(gx+.5f)*v;blobY+=(gy+.5f)*v;
            }
        }
        if(blobArea<=0f)return;
        blobX/=blobArea;blobY/=blobArea;
        // A profile has no mesh landmarks to place the cheek circles on, so the blush is centred
        // on the visible face blob, slightly below its middle where the cheek sits. The radius
        // stays well inside the blob so nose and forehead only get the faint base tint.
        float blobR=Math.max(3f,(float)Math.sqrt(blobArea/Math.PI));
        float cheekX=blobX,cheekY=blobY+blobR*.10f,cheekR=Math.max(2f,blobR*.42f),invCheek=1f/(cheekR*cheekR);
        float[] red=new float[cells],green=new float[cells],blue=new float[cells];
        int[] count=new int[cells];
        int stride=Math.max(1,factor/2);
        int[] row=new int[w];
        for(int y=0;y<h;y+=stride){
            if((y&255)==0)check(stop);
            b.getPixels(row,0,w,0,y,w,1);
            int base=y/factor*gw;
            for(int x=0;x<w;x+=stride){
                int i=base+x/factor;
                if(weight[i]<=0)continue;
                int c=row[x];
                if((c>>>24)==0)continue;
                red[i]+=c>>16&255;green[i]+=c>>8&255;blue[i]+=c&255;
                count[i]++;
            }
        }
        for(int i=0;i<cells;i++){
            if(count[i]==0)continue;
            float k=1f/count[i];
            red[i]*=k;green[i]*=k;blue[i]*=k;
        }
        float[] blurW=weight.clone(),scratch=new float[cells];
        boxBlur(blurW,gw,gh,2,scratch);
        float[] refR=red.clone(),refG=green.clone(),refB=blue.clone();
        for(float[] channel:new float[][]{refR,refG,refB}){
            for(int i=0;i<cells;i++)channel[i]*=weight[i];
            boxBlur(channel,gw,gh,2,scratch);
            for(int i=0;i<cells;i++){
                if(blurW[i]>.03f)channel[i]/=blurW[i];
                else channel[i]=0f;
            }
        }
        float[] refL=new float[cells];
        for(int i=0;i<cells;i++)if(blurW[i]>.03f)refL[i]=luma(refR[i],refG[i],refB[i]);
        float[] mask=weight.clone();
        boxBlur(mask,gw,gh,1,scratch);

        int[] x0=new int[w],x1=new int[w];
        float[] xw=new float[w];
        for(int x=0;x<w;x++){
            float fx=Math.min(gw-1,Math.max(0,(x+.5f)/factor-.5f));
            x0[x]=(int)fx;
            x1[x]=Math.min(gw-1,x0[x]+1);
            xw[x]=fx-x0[x];
        }
        int bandH=Math.min(64,h);
        int[] pixels=new int[w*bandH];
        for(int y0=0;y0<h;y0+=bandH){
            check(stop);
            int rows=Math.min(bandH,h-y0);
            b.getPixels(pixels,0,w,0,y0,w,rows);
            for(int yy=0;yy<rows;yy++){
                float fy=Math.min(gh-1,Math.max(0,(y0+yy+.5f)/factor-.5f));
                int iy=(int)fy,r0=iy*gw,r1=Math.min(gh-1,iy+1)*gw;
                float wy=fy-iy,wy1=1f-wy;
                int offset=yy*w;
                for(int x=0;x<w;x++){
                    int a0=x0[x],a1=x1[x];
                    float ax=xw[x],ax1=1f-ax;
                    float wa=ax1*wy1,wb=ax*wy1,wc=ax1*wy,wd=ax*wy;
                    int i00=r0+a0,i01=r0+a1,i10=r1+a0,i11=r1+a1;
                    float sw=mask[i00]*wa+mask[i01]*wb+mask[i10]*wc+mask[i11]*wd;
                    if(sw<=.003f)continue;
                    int c=pixels[offset+x];
                    if((c>>>24)==0)continue;
                    float r=c>>16&255,g=c>>8&255,bl=c&255;
                    float srcLuma=luma(r,g,bl);
                    float rl=refL[i00]*wa+refL[i01]*wb+refL[i10]*wc+refL[i11]*wd;
                    if(rl<8f)continue;
                    float low=clamp01((srcLuma-.55f*rl)/Math.max(6f,.30f*rl));
                    float high=clamp01((1.55f*rl-srcLuma)/Math.max(6f,.18f*rl));
                    float rr=refR[i00]*wa+refR[i01]*wb+refR[i10]*wc+refR[i11]*wd;
                    float rg=refG[i00]*wa+refG[i01]*wb+refG[i10]*wc+refG[i11]*wd;
                    float rb=refB[i00]*wa+refB[i01]*wb+refB[i10]*wc+refB[i11]*wd;
                    // Chroma similarity to the local skin tone, like the mesh pass uses: lips,
                    // lashes and eyes have a different hue and stay out of every slider.
                    float pr=r-g,pb=g-bl,dr=pr-(rr-rg),db=pb-(rg-rb);
                    float sim=clamp01((2600f-dr*dr-db*db)/2200f);
                    float gate=Math.min(low,high)*sim;
                    float diff=srcLuma-luma(rr,rg,rb);
                    boolean wrote=false;
                    if(blemish>0f && diff<-6f){
                        // Dark specks (acne marks, freckles) move toward the local skin tone.
                        // `low` keeps eyes and lashes out: they are features, not blemishes.
                        float spot=clamp01((-diff-6f)/14f);
                        float bk=blemish*sw*low*sim*spot*.85f;
                        if(bk>.002f){
                            r+=(rr-r)*bk;g+=(rg-g)*bk;bl+=(rb-bl)*bk;
                            r+=bk*7f;g+=bk*7f;bl+=bk*7f;
                            wrote=true;
                        }
                    }
                    if(smooth>0f){
                        float k=smooth*sw*gate;
                        if(k>.002f){
                            float alpha=k*.55f/(1f+diff*diff/500f);
                            if(diff>0f)alpha*=.4f;
                            r+=(rr-r)*alpha;g+=(rg-g)*alpha;bl+=(rb-bl)*alpha;
                            wrote=true;
                        }
                    }
                    if(clarity>0f){
                        float k=clarity*sw*gate;
                        if(k>.002f){
                            // Soft-limited micro-contrast against the local skin tone, matching
                            // the mesh pass so the strength slider reads the same on both paths.
                            float hf=Math.max(-8f,Math.min(8f,diff*k*.32f));
                            r+=hf;g+=hf;bl+=hf;
                            wrote=true;
                        }
                    }
                    if(rosy>0f){
                        float dx=x/(float)factor-cheekX,dy=(y0+yy+.5f)/(float)factor-cheekY;
                        float best=Math.max(0f,1f-(dx*dx+dy*dy)*invCheek);
                        float k=rosy*sw*gate*(.15f+.85f*best);
                        if(k>.002f){
                            r+=k*24f;g-=k*3f;bl+=k*2f;
                            wrote=true;
                        }
                    }
                    if(!wrote)continue;
                    pixels[offset+x]=(c&0xff000000)|(clamp(Math.round(r))<<16)|(clamp(Math.round(g))<<8)|clamp(Math.round(bl));
                }
            }
            b.setPixels(pixels,0,w,0,y0,w,rows);
        }
    }

    // Drops skin-class specks too small to be a face, keeping real side faces in group shots.
    private static void dropSmallBlobs(float[] weight,int gw,int gh){
        int cells=gw*gh;
        int min=Math.max(16,Math.round(cells*.0015f));
        boolean[] seen=new boolean[cells];
        int[] stack=new int[cells],comp=new int[cells];
        for(int start=0;start<cells;start++){
            if(seen[start] || weight[start]<=0)continue;
            int sp=0,cn=0;
            stack[sp++]=start;seen[start]=true;
            while(sp>0){
                int c=stack[--sp];
                comp[cn++]=c;
                int x=c%gw,y=c/gw;
                if(x>0){int n=c-1;if(!seen[n]&&weight[n]>0){seen[n]=true;stack[sp++]=n;}}
                if(x+1<gw){int n=c+1;if(!seen[n]&&weight[n]>0){seen[n]=true;stack[sp++]=n;}}
                if(y>0){int n=c-gw;if(!seen[n]&&weight[n]>0){seen[n]=true;stack[sp++]=n;}}
                if(y+1<gh){int n=c+gw;if(!seen[n]&&weight[n]>0){seen[n]=true;stack[sp++]=n;}}
            }
            if(cn<min)for(int i=0;i<cn;i++)weight[comp[i]]=0f;
        }
    }

    private static float sampleBilinear(float[] data,int w,int h,float x,float y){
        float fx=Math.min(w-1,Math.max(0,x)),fy=Math.min(h-1,Math.max(0,y));
        int ix=(int)fx,iy=(int)fy,ix1=Math.min(w-1,ix+1),iy1=Math.min(h-1,iy+1);
        float ax=fx-ix,ay=fy-iy,ax1=1f-ax,ay1=1f-ay;
        return data[iy*w+ix]*ax1*ay1+data[iy*w+ix1]*ax*ay1+data[iy1*w+ix]*ax1*ay+data[iy1*w+ix1]*ax*ay;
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

    private static void eyes(Bitmap b,Faces.Face f,float bright,float under,BooleanSupplier stop){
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
            float rx=Math.max(4f,eyeW*.50f), ry=Math.max(3f,eyeW*.23f);
            float extent=Math.max(rx*1.13f,ry*2.22f);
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
                    float t=u*u+dyy*dyy;
                    float eye=clamp01((1.0f-t)/.30f);
                    // Under-lid ellipse for tear troughs: soft over its whole falloff so its rim
                    // is not visible as an oval patch on the upper cheek.
                    float ux=u/1.05f,uyy=(dyy-1.30f)/.85f;
                    float ut=ux*ux+uyy*uyy;
                    float bag=clamp01((1.15f-ut)/1.15f);
                    if(eye<=0 && bag<=0)continue;
                    int c=px[row+x-x0];
                    float r=c>>16&255, g=c>>8&255, bl=c&255;
                    float l=luma(r,g,bl);
                    if(eye>0 && bright>0){
                        // Lift the iris and eye white a little, leaving the pupil dark (a lift on
                        // near-black would turn it grey) and highlights untouched, so 100% reads as
                        // bright eyes rather than a milky cast.
                        float a=clamp01((l-28f)/40f);
                        float hi=l>175f?clamp01((232f-l)/57f):1f;
                        float k=bright*eye*a*hi;
                        float lift=k*.07f*(255f-l);
                        r+=lift;g+=lift;bl+=lift;
                        float sat=k*.08f;
                        r+=(r-l)*sat;g+=(g-l)*sat;bl+=(bl-l)*sat;
                    }
                    if(bag>0 && under>0){
                        // Brighten the tear trough only where it is noticeably darker than skin,
                        // and only gently, so it reads as less tired instead of painted on.
                        float dark=clamp01((150f-l)/50f);
                        float k=bag*under*dark;
                        if(k>0){
                            float lift=k*.06f*(255f-l);
                            r+=lift+1.2f*k;g+=lift+1.5f*k;bl+=lift+1.0f*k;
                            float tone=k*.06f;
                            r+=(l-r)*tone;g+=(l-g)*tone;bl+=(l-bl)*tone;
                        }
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
                // Teeth are achromatic; lips keep a warm cast even in desaturated highlights
                // (measured r-b: teeth 0-33, lips 40-85). Without this gate the whitening
                // spilled onto the pink upper-lip highlight band right above the teeth.
                float rb=r-bl;
                tooth*=clamp01((42f-rb)/10f);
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

    private static void lips(Bitmap b,Faces.Face f,float s,BooleanSupplier stop){
        int w=b.getWidth(), h=b.getHeight();
        float minX=Float.MAX_VALUE,minY=Float.MAX_VALUE,maxX=-Float.MAX_VALUE,maxY=-Float.MAX_VALUE;
        for(int i:OUTER_LIPS){
            float x=f.x[i]*w, y=f.y[i]*h;
            if(x<minX)minX=x;
            if(x>maxX)maxX=x;
            if(y<minY)minY=y;
            if(y>maxY)maxY=y;
        }
        float lipW=maxX-minX;
        if(lipW<4 || maxY-minY<2)return;
        int pad=Math.max(1,Math.round(lipW*.03f));
        int x0=Math.max(0,(int)Math.floor(minX)-pad), x1=Math.min(w-1,(int)Math.ceil(maxX)+pad);
        int y0=Math.max(0,(int)Math.floor(minY)-pad), y1=Math.min(h-1,(int)Math.ceil(maxY)+pad);
        if(x1<=x0 || y1<=y0)return;
        int bw=x1-x0+1, bh=y1-y0+1;
        int[] px=new int[bw*bh];
        b.getPixels(px,0,bw,x0,y0,bw,bh);
        float[] mask=new float[bw*bh];
        for(int y=0;y<bh;y++){
            if((y&31)==0)check(stop);
            float py=y0+y+.5f;
            for(int x=0;x<bw;x++){
                float pxx=x0+x+.5f;
                if(!inside(OUTER_LIPS,f,pxx,py,w,h))continue;
                if(inside(INNER_LIPS,f,pxx,py,w,h))continue;
                mask[y*bw+x]=1f;
            }
        }
        boxBlur(mask,bw,bh,Math.max(1,Math.round(lipW*.03f)),new float[bw*bh]);
        for(int i=0;i<px.length;i++){
            float k=s*mask[i];
            if(k<=.002f)continue;
            int c=px[i];
            float r=c>>16&255,g=c>>8&255,bl=c&255;
            float l=luma(r,g,bl);
            // Rose tint scaled to the pixel's own brightness: deeper lips stay deep, highlights
            // stay highlights, and lip texture is preserved instead of painted flat pink.
            float tf=Math.max(.35f,l/125f);
            float tr=Math.min(255f,215f*tf), tg=Math.min(255f,92f*tf), tb=Math.min(255f,58f*tf);
            r+=(tr-r)*k*.72f;
            g+=(tg-g)*k*.72f;
            bl+=(tb-bl)*k*.72f;
            px[i]=(c&0xff000000)|(clamp(Math.round(r))<<16)|(clamp(Math.round(g))<<8)|clamp(Math.round(bl));
        }
        b.setPixels(px,0,bw,x0,y0,bw,bh);
    }

    // Bright ridge down the bridge with soft shadows either side: a light contour for the nose.
    private static void noseShade(Bitmap b,Faces.Face f,float s,BooleanSupplier stop){
        int w=b.getWidth(), h=b.getHeight();
        float nx0=f.x[168]*w, ny0=f.y[168]*h, nx1=f.x[4]*w, ny1=f.y[4]*h;
        float dx=nx1-nx0, dy=ny1-ny0;
        float len=(float)Math.hypot(dx,dy);
        if(len<6)return;
        float ux=dx/len, uy=dy/len, qx=-uy, qy=ux;
        float noseW=(float)Math.hypot((f.x[NOSE_R]-f.x[NOSE_L])*w,(f.y[NOSE_R]-f.y[NOSE_L])*h);
        if(noseW<4)return;
        float hlR=noseW*.17f, reach=noseW*.86f;
        // Anchor each shadow to its own alar wing. A turned head puts the wings at very
        // different lateral distances from the bridge line, and a symmetric band then lands
        // on the cheek on one side and inside the nose on the other.
        float[] sideSign=new float[2], sideD=new float[2];
        for(int i2=0;i2<2;i2++){
            int j=i2==0?NOSE_L:NOSE_R;
            float rx=f.x[j]*w+.5f-nx0, ry=f.y[j]*h+.5f-ny0;
            float lat=rx*qx+ry*qy;
            sideSign[i2]=lat>0?1f:-1f;
            sideD[i2]=Math.min(noseW*.90f,Math.max(noseW*.30f,Math.abs(lat)));
        }
        int x0=Math.max(0,(int)Math.floor(Math.min(nx0,nx1)-reach));
        int x1=Math.min(w-1,(int)Math.ceil(Math.max(nx0,nx1)+reach));
        int y0=Math.max(0,(int)Math.floor(Math.min(ny0,ny1)-reach));
        int y1=Math.min(h-1,(int)Math.ceil(Math.max(ny0,ny1)+reach));
        if(x1<x0 || y1<y0)return;
        int bw=x1-x0+1, bh=y1-y0+1;
        int[] px=new int[bw*bh];
        b.getPixels(px,0,bw,x0,y0,bw,bh);
        for(int y=y0;y<=y1;y++){
            if((y&31)==0)check(stop);
            int row=(y-y0)*bw;
            for(int x=x0;x<=x1;x++){
                float rx=x+.5f-nx0, ry=y+.5f-ny0;
                float t=(rx*ux+ry*uy)/len;
                if(t<=-.05f || t>=1.10f)continue;
                float lat=rx*qx+ry*qy;
                float alat=Math.abs(lat);
                float along=ss((t+.05f)/.12f)*ss((1.10f-t)/.18f);
                int c=px[row+x-x0];
                float r=c>>16&255,g=c>>8&255,bl=c&255;
                float l=luma(r,g,bl);
                float add=0;
                if(alat<hlR){
                    float q=1f-alat/hlR;
                    add=s*along*q*q*.20f*(255f-l);
                } else {
                    float sgn=lat>0?1f:-1f;
                    for(int i2=0;i2<2;i2++){
                        if(sideSign[i2]!=sgn)continue;
                        float d=sideD[i2];
                        float lo=d*.42f, hi=d*1.12f;
                        if(alat<lo || alat>hi)continue;
                        float u=(alat-lo)/(hi-lo);
                        float shAlong=ss((t-.10f)/.20f)*ss((1.10f-t)/.18f);
                        float bell=(float)Math.sin(u*Math.PI);
                        add-=s*shAlong*bell*(float)Math.sqrt(bell)*.16f*l;
                    }
                }
                if(add==0)continue;
                r+=add;g+=add;bl+=add;
                px[row+x-x0]=(c&0xff000000)|(clamp(Math.round(r))<<16)|(clamp(Math.round(g))<<8)|clamp(Math.round(bl));
            }
        }
        b.setPixels(px,0,bw,x0,y0,bw,bh);
    }

    private static boolean inside(int[] poly,Faces.Face f,float px,float py,int w,int h){
        boolean in=false;
        for(int i=0,j=poly.length-1;i<poly.length;j=i++){
            float xi=f.x[poly[i]]*w, yi=f.y[poly[i]]*h;
            float xj=f.x[poly[j]]*w, yj=f.y[poly[j]]*h;
            if((yi>py)!=(yj>py) && px<(xj-xi)*(py-yi)/(yj-yi)+xi)in=!in;
        }
        return in;
    }

    // ---- liquify ---------------------------------------------------------------------------

    private static void warp(Bitmap b,Faces.Face f,int[] amount,BodySkin.Mask seg,BooleanSupplier stop){
        int w=b.getWidth(), h=b.getHeight();
        float faceW=f.width()*w, faceH=f.height()*h;
        if(faceW<8 || faceH<8)return;
        float axis=(f.x[AXIS_L]+f.x[AXIS_R])*.5f*w;
        float slim=amount[Recipe.SLIM]/100f, big=amount[Recipe.EYES]/100f, nose=amount[Recipe.NOSE]/100f;
        float chin=amount[Recipe.CHIN]/100f;
        // Jaw arc through the two jaw angles and the chin tip. Resting a hand (or anything)
        // against the chin puts it right under this arc: without protection the slim/chin
        // displacement field squeezes the hand. Skin classified body-skin below the arc is
        // therefore eased out of the field; the neck edges beside the jaw angles stay in it,
        // so the jaw-to-neck silhouette keeps blending.
        float arcA=0,arcB=0,arcC=0;
        {
            float x1=f.x[172]*w, y1=f.y[172]*h, x2=f.x[152]*w, y2=f.y[152]*h, x3=f.x[397]*w, y3=f.y[397]*h;
            float d1=(x1-x2)*(x1-x3), d2=(x2-x1)*(x2-x3), d3=(x3-x1)*(x3-x2);
            arcA=y1/d1+y2/d2+y3/d3;
            arcB=-y1*(x2+x3)/d1-y2*(x1+x3)/d2-y3*(x1+x2)/d3;
            arcC=y1*x2*x3/d1+y2*x1*x3/d2+y3*x1*x2/d3;
        }
        float arcXA=f.x[172]*w, arcXB=f.x[397]*w;
        int cpCount=0;
        int maxCp=SLIM_IDX.length+32;
        float[] cpx=new float[maxCp], cpy=new float[maxCp], cdx=new float[maxCp], cdy=new float[maxCp];
        float[] cpr=new float[maxCp], cprY=new float[maxCp];
        if(slim>0){
            // Tall ellipses: the narrowing must blend into the neck below the jaw over a long
            // distance, otherwise the jaw silhouette bends inward while the neck stays put and
            // the two look disconnected at 100%.
            float radius=faceW*.20f;
            for(int i=0;i<SLIM_IDX.length;i++){
                int idx=SLIM_IDX[i];
                float px=f.x[idx]*w, py=f.y[idx]*h;
                float dx=(axis-px)*slim*SLIM_FACTOR*SLIM_WEIGHT[i];
                if(Math.abs(dx)<.05f)continue;
                cpx[cpCount]=px;cpy[cpCount]=py;cdx[cpCount]=dx;cdy[cpCount]=0;
                cpr[cpCount]=radius;cprY[cpCount]=radius*2.2f;cpCount++;
            }
        }
        if(nose>0){
            // Pair the alar landmarks and move both by the same amount toward each other,
            // like the chin controls below. A turned or tilted head puts one wing much
            // farther from the mesh axis than the other, and a distance-proportional push
            // then melts one side of the nose into the cheek while the other barely moves.
            // The factor stays small and the radius generous: a stronger push or a tight
            // radius drags the nostril shape with it and reads as deformation at 100%.
            float radius=faceW*.14f;
            float lx=f.x[NOSE_L]*w, ly=f.y[NOSE_L]*h;
            float rx=f.x[NOSE_R]*w, ry=f.y[NOSE_R]*h;
            float dx=Math.max(0f,(rx-lx)*.5f)*nose*NOSE_FACTOR;
            dx=Math.min(dx,radius*.45f);
            if(dx>=.05f){
                cpx[cpCount]=lx;cpy[cpCount]=ly;cdx[cpCount]=dx;cdy[cpCount]=0;
                cpr[cpCount]=radius;cprY[cpCount]=radius;cpCount++;
                cpx[cpCount]=rx;cpy[cpCount]=ry;cdx[cpCount]=-dx;cdy[cpCount]=0;
                cpr[cpCount]=radius;cprY[cpCount]=radius;cpCount++;
            }
        }
        if(chin>0){
            // Pair each left/right landmark and move both by the same amount toward each other.
            // A tilted head puts the mesh axis off the true midline, and a distance-proportional
            // push then pulls one side much harder than the other, skewing the mouth.
            float radius=faceW*.24f;
            for(int i=0;i<CHIN_IDX.length;i+=2){
                float lx=f.x[CHIN_IDX[i]]*w, ly=f.y[CHIN_IDX[i]]*h;
                float rx=f.x[CHIN_IDX[i+1]]*w, ry=f.y[CHIN_IDX[i+1]]*h;
                float dx=Math.max(0f,(rx-lx)*.5f)*chin*CHIN_FACTOR*CHIN_WEIGHT[i];
                if(dx<.05f)continue;
                cpx[cpCount]=lx;cpy[cpCount]=ly;cdx[cpCount]=dx;cdy[cpCount]=0;
                cpr[cpCount]=radius;cprY[cpCount]=radius*2f;cpCount++;
                cpx[cpCount]=rx;cpy[cpCount]=ry;cdx[cpCount]=-dx;cdy[cpCount]=0;
                cpr[cpCount]=radius;cprY[cpCount]=radius*2f;cpCount++;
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
        // Enough room for the tallest control ellipse plus its sampling offset.
        float margin=Math.max(faceW*.52f,faceH*.12f);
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
                            float vx=cpr[i], vy=cprY[i];
                            // Anisotropic distance: smoothstep weight reaches zero with zero
                            // slope at the rim, so no crease line is left behind.
                            float t=1f-(ux*ux/(vx*vx)+uy*uy/(vy*vy));
                            if(t<=0f)continue;
                            float wt=t*t*(3f-2f*t);
                            dxs+=wt*cdx[i];dys+=wt*cdy[i];
                            cover+=wt;
                        }
                        if(cover>0){
                            // Fall off to zero at each control circle's rim; only overlapping controls share by coverage.
                            float norm=cover>1f?cover:1f;
                            offX-=dxs/norm;offY-=dys/norm;
                            // Ease body-skin under the chin arc out of the squeeze (see above).
                            if(seg!=null){
                                float bodyv=sampleBilinear(seg.body,seg.w,seg.h,
                                        (fx+.5f)*seg.w/(float)w-.5f,(fy+.5f)*seg.h/(float)h-.5f);
                                if(bodyv>.05f){
                                    float yarc=arcA*fx*fx+arcB*fx+arcC;
                                    float arc=ss((fy-yarc-20f)/70f)*ss((fx-arcXA+40f)/80f)*ss((arcXB+40f-fx)/80f);
                                    if(arc>0f){
                                        float gat=1f-.85f*Math.min(1f,bodyv)*arc;
                                        offX*=gat;offY*=gat;
                                    }
                                }
                            }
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

package app.photoshare;

import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.Build;
import java.io.*;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

final class Imaging {
    static final ColorSpace SRGB=ColorSpace.get(ColorSpace.Named.SRGB);
    private final ContentResolver resolver;
    private final Context app;
    final LutLibrary luts;
    Imaging(Context app) {
        this.app=app.getApplicationContext();
        resolver=app.getContentResolver();
        luts=new LutLibrary(app);
    }

    List<Faces.Face> detectFaces(Uri uri)throws IOException{
        return detectFaces(uri,()->false);
    }
    // Identical orientation, resolution and tile positions for preview, zoom and export.
    List<Faces.Face> detectFaces(Uri uri,BooleanSupplier stop)throws IOException{
        Bitmap probe=decode(uri,1600,1600L*1600,false);
        try{return Faces.get().detect(app,probe,stop);}
        finally{probe.recycle();}
    }
    void adjust(Bitmap image,Recipe p,List<Faces.Face> faces,BooleanSupplier stop)throws IOException{
        adjust(image,p,faces,stop,false);
    }

    /** {@code fast} requests a coarser grading table for transient gesture previews. */
    void adjust(Bitmap image,Recipe p,List<Faces.Face> faces,BooleanSupplier stop,boolean fast)throws IOException{
        if(p.faceEdited())Portrait.apply(image,p,faces,app,stop);
        if(p.colorChanged())tone(p,fast).apply(image,stop);
    }

    Tone tone(Recipe settings)throws IOException{
        return tone(settings,false);
    }

    Tone tone(Recipe settings,boolean fast)throws IOException{
        CubeLut cube=settings.lut.isEmpty()||settings.strength==0?null:luts.load(settings.lut);
        return new Tone(settings,cube,fast);
    }

    Bitmap decode(Uri uri,int longSide,long pixelLimit,boolean mutable) throws IOException {
        return decode(uri,longSide,pixelLimit,mutable,null);
    }

    /** Also reports the decoded file's original size in {@code original} when non-null. */
    Bitmap decode(Uri uri,int longSide,long pixelLimit,boolean mutable,long[] original) throws IOException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return decodeModern(uri,longSide,pixelLimit,mutable,original);
        }
        if(original!=null){
            BitmapFactory.Options bounds=new BitmapFactory.Options();
            bounds.inJustDecodeBounds=true;
            try(InputStream in=resolver.openInputStream(uri)){
                if(in!=null){
                    BitmapFactory.decodeStream(in,null,bounds);
                    original[0]=bounds.outWidth;
                    original[1]=bounds.outHeight;
                }
            }catch(IOException ignored){}
        }
        Bitmap decoded=AlbumMedia.decodeLegacy(resolver,uri,longSide,pixelLimit,mutable);
        if(!mutable || decoded.isMutable()&&decoded.getConfig()==Bitmap.Config.ARGB_8888)return decoded;
        try{return decoded.copy(Bitmap.Config.ARGB_8888,true);}
        finally{decoded.recycle();}
    }

    @androidx.annotation.RequiresApi(28)
    private Bitmap decodeModern(Uri uri,int longSide,long pixelLimit,boolean mutable,long[] original) throws IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver,uri),(decoder,info,src)->{
            int w=info.getSize().getWidth(), h=info.getSize().getHeight();
            if(original!=null){original[0]=w;original[1]=h;}
            double f=Math.min(1,Math.min(longSide/(double)Math.max(w,h),Math.sqrt(pixelLimit/((double)w*h))));
            if(f<1) decoder.setTargetSize(Math.max(1,(int)Math.round(w*f)), Math.max(1,(int)Math.round(h*f)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetColorSpace(SRGB);
            decoder.setMutableRequired(mutable);
        });
    }
    // Sample the input to the curves, including the current crop and earlier adjustments.
    int[][] histogram(Bitmap photo,Recipe settings,List<Faces.Face> faces)throws IOException{
        Recipe.Frame f=new Recipe.Frame(settings,photo.getWidth(),photo.getHeight());
        float factor=Math.min(1,420f/Math.max(f.rect.width(),f.rect.height()));
        int w=Math.max(1,Math.round(f.rect.width()*factor)), h=Math.max(1,Math.round(f.rect.height()*factor));
        Bitmap sample=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        Bitmap input=photo;
        try{
            if(settings.faceEdited()&&(!faces.isEmpty()||settings.skinEdited())){
                input=photo.copy(Bitmap.Config.ARGB_8888,true);
                Portrait.apply(input,settings,faces,app,()->false);
            }
            new Canvas(sample).drawBitmap(input,f.map(input,f.rect,new RectF(0,0,w,h)),new Paint(Paint.FILTER_BITMAP_FLAG));
        }finally{if(input!=photo)input.recycle();}
        if(settings.colorChanged())tone(settings).apply(sample,()->false);
        int[] pixels=new int[w*h];
        sample.getPixels(pixels,0,w,0,0,w,h);
        sample.recycle();
        int[][] bins=new int[Curves.NAMES.length][256];
        for(int pixel:pixels){
            int r=pixel>>16&255,g=pixel>>8&255,b=pixel&255;
            bins[Curves.RED][r]++;
            bins[Curves.GREEN][g]++;
            bins[Curves.BLUE][b]++;
            bins[Curves.RGB][r]++;bins[Curves.RGB][g]++;bins[Curves.RGB][b]++;
            bins[Curves.LUMA][Curves.luma(r,g,b)]++;
        }
        return bins;
    }
    static int limit(int v) {return v<0?0:Math.min(v,255);}
    // Per-channel curves plus luminance-based colour separation. All paths use the same tables.
    static final class Tone {
        final int[][] table=new int[3][256];
        final int saturation,vibrance,cosine,sine;
        final Curves.Map curves;
        private final CubeLut cube;
        private final Grade.Table grade;
        private final float lutAmount;
        Tone(Recipe p,CubeLut lut) {
            this(p,lut,false);
        }
        Tone(Recipe p,CubeLut lut,boolean fast) {
            cube=lut;
            grade=Grade.bake(p,fast?Grade.FAST_SIZE:Grade.SIZE);
            lutAmount=p.strength*.01f;
            curves=p.curves.edited()?new Curves.Map(p.curves):null;
            // exposure, contrast, highlights, shadows, temperature, saturation, tint, black level
            int[][] looks={{0,0,0,0,0,0,0,0},{9,7,-22,27,-4,8,-2,1},
                    {7,6,-14,19,32,8,2,2},{-2,18,-16,10,7,17,-4,3},
                    {2,12,-32,7,16,-14,5,16},{1,12,-15,14,-28,-8,2,3},
                    {2,26,-18,8,0,-100,0,3},{6,-12,-29,14,9,-24,8,20}};
            int[] k=looks[p.look];
            float mix=p.strength*.01f;
            int[] t=p.tune;
            double gain=Math.pow(2,(t[Recipe.EXPOSURE]+mix*k[0])/100.0);
            double contrast=1+(t[Recipe.CONTRAST]+mix*k[1])*.008;
            double highlights=t[Recipe.HIGHLIGHTS]+mix*k[2], shadows=t[Recipe.SHADOWS]+mix*k[3];
            double temperature=t[Recipe.TEMPERATURE]+mix*k[4];
            saturation=Math.round(256*(1+(t[Recipe.SATURATION]+mix*k[5])*.01f));
            vibrance=t[Recipe.VIBRANCE];
            double angle=Math.toRadians(t[Recipe.HUE]);
            cosine=(int)Math.round(256*Math.cos(angle));
            sine=(int)Math.round(256*Math.sin(angle)/Math.sqrt(3));
            for(int i=0;i<256;i++) {
                double x=i/255.0;
                double y=x*gain;
                y=(y-.46)*contrast+.46;
                double mid=4*x*(1-x);
                y+=mid*(shadows*(1-x)+highlights*x)*.0042;
                // The center curve leaves both endpoints fixed. Whites and blacks act on opposite ends.
                y+=t[Recipe.MIDTONES]*mid*mid*.00145;
                y+=.0017*(t[Recipe.WHITES]*x*x*x+t[Recipe.BLACKS]*(1-x)*(1-x)*(1-x));
                y+=k[7]*mix/255.0*(1-y);
                double temp=temperature*(.25+.15*mid);
                double tint=t[Recipe.TINT]*(.17+.12*mid);
                double red=y*255+temp+tint, green=y*255-k[6]*mix-tint*.8, blue=y*255-temp+tint;
                if(p.look==3) {
                    red+=mix*(40*x-20);
                    green+=mix*9*(1-x);
                    blue+=mix*(20-40*x);
                }
                if(p.look==4) blue+=mix*(8-17*x);
                table[0][i]=limit((int)Math.round(red));
                table[1][i]=limit((int)Math.round(green));
                table[2][i]=limit((int)Math.round(blue));
            }
        }
        void apply(Bitmap b,BooleanSupplier stop) {
            int w=b.getWidth(),h=b.getHeight();
            int band=Math.min(256,h);
            int[] data=new int[w*band], rt=table[0],gt=table[1],bt=table[2];
            int threads=Math.min(4,Math.max(1,Runtime.getRuntime().availableProcessors()));
            // Only multi-megapixel exports and zoomed detail previews gain from parallel rows;
            // on small preview buffers the fork/join hand-off costs more than it saves.
            boolean parallel=threads>1 && (long)w*h>=8_000_000;
            for(int y=0;y<h;y+=band) {
                if(stop.getAsBoolean()) throw new CancellationException();
                int n=Math.min(band,h-y);
                b.getPixels(data,0,w,0,y,w,n);
                if(parallel && n*w>=400_000) {
                    int parts=Math.min(threads,n);
                    int rowsPer=(n+parts-1)/parts;
                    java.util.stream.IntStream.range(0,parts).parallel().forEach(part->{
                        int from=part*rowsPer*w, to=Math.min(n*w,(part+1)*rowsPer*w);
                        if(from<to) pixels(data,from,to,rt,gt,bt);
                    });
                } else pixels(data,0,n*w,rt,gt,bt);
                b.setPixels(data,0,w,0,y,w,n);
            }
        }

        private void pixels(int[] data,int from,int to,int[] rt,int[] gt,int[] bt) {
            for(int i=from;i<to;i++){
                int v=data[i],r=rt[v>>16&255],g=gt[v>>8&255],blue=bt[v&255];
                if(saturation!=256 || vibrance!=0 || cosine!=256 || sine!=0) {
                    int grey=(54*r+183*g+19*blue)>>8;
                    int amount=saturation;
                    if(vibrance!=0) {
                        int chroma=Math.max(r,Math.max(g,blue))-Math.min(r,Math.min(g,blue));
                        amount=Math.max(0,amount+vibrance*(255-chroma)/100);
                    }
                    int dr=r-grey,dg=g-grey,db=blue-grey;
                    if(cosine!=256 || sine!=0) {
                        // Rotate around the neutral axis, subtracting the change in luminance.
                        int shift=(54*(blue-g)+183*(r-blue)+19*(g-r))>>8;
                        dr=(cosine*dr+sine*(blue-g-shift)+128)>>8;
                        dg=(cosine*dg+sine*(r-blue-shift)+128)>>8;
                        db=(cosine*db+sine*(g-r-shift)+128)>>8;
                    }
                    r=limit(grey+((dr*amount+128)>>8));
                    g=limit(grey+((dg*amount+128)>>8));
                    blue=limit(grey+((db*amount+128)>>8));
                }
                if(cube!=null){
                    int mapped=cube.map(r,g,blue,lutAmount);
                    r=mapped>>16;
                    g=mapped>>8&255;
                    blue=mapped&255;
                }
                if(curves!=null){
                    r=curves.red[r];g=curves.green[g];blue=curves.blue[blue];
                    if(curves.light!=null){
                        int l=Curves.luma(r,g,blue);
                        int offset=curves.light[l]-l;
                        r=limit(r+offset);g=limit(g+offset);blue=limit(blue+offset);
                    }
                }
                if(grade!=null){
                    int mapped=grade.map(r,g,blue);
                    r=mapped>>16;g=mapped>>8&255;blue=mapped&255;
                }
                data[i]=(v&0xff000000)|(r<<16)|(g<<8)|blue;
            }
        }
    }

    boolean export(Uri uri,Recipe p,Bitmap logo,Uri target) throws IOException {
        boolean transform=p.turns!=0||p.angle!=0||p.crop.width()<1||p.crop.height()<1;
        long heap=Runtime.getRuntime().maxMemory();
        long free=Math.max(0,heap-(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory()));
        Bitmap source=null,out=null;

        try {
            List<Faces.Face> faces=p.faceEdited()?detectFaces(uri):null;
            boolean warp=(p.face[Recipe.SLIM]>0||p.face[Recipe.EYES]>0||p.face[Recipe.NOSE]>0||p.face[Recipe.CHIN]>0)
                    && p.targetFace(faces)!=null;
            boolean doubleBuffer=transform||warp;
            // Camera originals reach 50MP, while Java heap is the only pool holding bitmaps.
            // Source costs 4B/px and transforms need a second full-size buffer; keep headroom
            // for the decoder, JPEG encoding and UI bitmaps still on the heap.
            long usable=Math.max(0,free-(32L<<20));
            long maxPixels=Math.min(usable/(doubleBuffer?10:6),heap/(doubleBuffer?12:8));
            boolean roomy=heap>=384L<<20;
            maxPixels=Math.min(maxPixels,roomy?30_000_000L:20_000_000L);
            maxPixels=Math.max(maxPixels,1_200_000L);
            int maxEdge=roomy?8192:heap>=256L<<20?5472:4096;
            long[] original=new long[2];
            source=decode(uri,maxEdge,maxPixels,true,original);
            // Anchor and retouch in original coordinates, before rotation, crop or colour grading.
            if(faces!=null)Portrait.apply(source,p,faces,app,()->false);
            int sw=source.getWidth(),sh=source.getHeight();
            // Pixel count is invariant under EXIF rotation, so the decoder's report tells us whether export downscaled.
            boolean reduced=original[0]>0 && original[1]>0 && original[0]*original[1]>(long)sw*sh;
            if(transform) {
                Recipe.Frame frame=new Recipe.Frame(p,sw,sh);
                int w=Math.max(1,Math.round(frame.rect.width())),h=Math.max(1,Math.round(frame.rect.height()));
                out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
                Canvas c=new Canvas(out);
                c.drawColor(Color.WHITE);
                c.drawBitmap(source,frame.map(source,frame.rect,new RectF(0,0,w,h)),new Paint(Paint.FILTER_BITMAP_FLAG));
                source.recycle();
                source=null;
            } else {
                out=source;
                source=null;
            }
            if(p.colorChanged()) tone(p).apply(out,()->false);
            if(p.mark) {
                if(!ExifWatermark.is(p.logo)) {
                    if(!p.logo.isEmpty() && logo==null) throw new IOException("水印图片加载失败");
                }
                String[] exifLines=ExifWatermark.is(p.logo)?ExifWatermark.lines(app,uri,p.exif):null;
                p.watermark(new Canvas(out),new RectF(0,0,out.getWidth(),out.getHeight()),logo,exifLines);
            }
            try(OutputStream stream=resolver.openOutputStream(target,"w")) {
                if(stream==null || !out.compress(Bitmap.CompressFormat.JPEG,96,stream))
                    throw new IOException("成片写入失败");
            }
            return reduced;
        } finally {
            if(out!=null) out.recycle();
            if(source!=null) source.recycle();
        }
    }
}

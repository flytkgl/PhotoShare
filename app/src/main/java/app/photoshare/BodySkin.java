package app.photoshare;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.ByteBufferExtractor;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter;
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenterResult;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Selfie multiclass segmentation (256x256) used to bring body skin (neck, arms, hands, legs)
 * into whitening so face and body keep matching colour. Only the body-skin class is exported;
 * the face is handled by the face mesh.
 */
final class BodySkin {
    private static final int INPUT_SIDE=512;
    private static BodySkin shared;
    private ImageSegmenter segmenter;
    private int bodyLabel=2;
    private int faceLabel=3;
    private int cachedKey;
    private Mask cached;

    static final class Mask {
        final int w,h;
        final float[] body;
        final float[] face;
        Mask(int w,int h,float[] body,float[] face){this.w=w;this.h=h;this.body=body;this.face=face;}
    }

    private BodySkin(){}

    static synchronized BodySkin get(){
        if(shared==null)shared=new BodySkin();
        return shared;
    }

    synchronized Mask mask(Context context,Bitmap bitmap,BooleanSupplier stop) throws IOException {
        if(bitmap==null || bitmap.isRecycled() || bitmap.getWidth()<8 || bitmap.getHeight()<8)return null;
        int key=fingerprint(bitmap);
        if(cached!=null && cachedKey==key)return cached;
        try{
            if(segmenter==null)segmenter=create(context.getApplicationContext());
            if(stop.getAsBoolean())throw new CancellationException();
            int w=bitmap.getWidth(), h=bitmap.getHeight();
            float scale=Math.min(1f,INPUT_SIDE/(float)Math.max(w,h));
            int tw=Math.max(1,Math.round(w*scale)), th=Math.max(1,Math.round(h*scale));
            // Always work on a private copy: closing the MPImage can recycle its backing bitmap.
            Bitmap tile=Bitmap.createBitmap(tw,th,Bitmap.Config.ARGB_8888);
            try{
                new Canvas(tile).drawBitmap(bitmap,(Rect)null,new Rect(0,0,tw,th),new Paint(Paint.FILTER_BITMAP_FLAG));
                Mask result=segment(tile,stop);
                if(result!=null){
                    cachedKey=key;cached=result;
                }
                return result;
            }finally{
                tile.recycle();
            }
        }catch(CancellationException cancelled){
            throw cancelled;
        }catch(RuntimeException|LinkageError failure){
            // Let the next photo retry a fresh interpreter instead of staying broken.
            ImageSegmenter broken=segmenter;
            segmenter=null;
            if(broken!=null)try{broken.close();}catch(RuntimeException|LinkageError ignored){}
            throw new IOException("人体皮肤识别失败",failure);
        }
    }

    private Mask segment(Bitmap tile,BooleanSupplier stop) throws IOException {
        MPImage image=new BitmapImageBuilder(tile).build();
        ImageSegmenterResult result;
        try{
            result=segmenter.segment(image);
        }finally{
            image.close();
        }
        if(stop.getAsBoolean())throw new CancellationException();
        Optional<MPImage> option=result.categoryMask();
        if(option==null || !option.isPresent())return null;
        MPImage category=option.get();
        try{
            int mw=category.getWidth(), mh=category.getHeight();
            if(mw<8 || mh<8)return null;
            int n=mw*mh;
            ByteBuffer buffer=ByteBufferExtractor.extract(category);
            buffer.rewind();
            int remaining=buffer.remaining();
            int stride=remaining>=n*4?4:remaining>=n?1:0;
            if(stride==0)return null;
            float[] body=new float[n];
            float[] face=new float[n];
            for(int i=0;i<n;i++){
                int cls=buffer.get(i*stride)&255;
                body[i]=cls==bodyLabel?1f:0f;
                face[i]=cls==faceLabel?1f:0f;
            }
            softBlur(body,mw,mh,2);
            softBlur(face,mw,mh,1);
            return new Mask(mw,mh,body,face);
        }finally{
            category.close();
        }
    }

    private ImageSegmenter create(Context context){
        BaseOptions base=BaseOptions.builder()
                .setModelAssetPath("selfie_multiclass_256x256.tflite")
                .build();
        ImageSegmenter.ImageSegmenterOptions options=ImageSegmenter.ImageSegmenterOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.IMAGE)
                .setOutputCategoryMask(true)
                .setOutputConfidenceMasks(false)
                .build();
        ImageSegmenter made=ImageSegmenter.createFromOptions(context,options);
        try{
            List<String> labels=made.getLabels();
            if(labels!=null){
                for(int i=0;i<labels.size();i++){
                    String label=labels.get(i);
                    if(label==null)continue;
                    if(label.contains("body-skin"))bodyLabel=i;
                    if(label.contains("face-skin"))faceLabel=i;
                }
            }
        }catch(RuntimeException|LinkageError ignored){}
        return made;
    }

    // Cheap content key so repeated preview renders of the same photo reuse the mask.
    private static int fingerprint(Bitmap bitmap){
        int side=16;
        Bitmap small=Bitmap.createScaledBitmap(bitmap,side,side,true);
        try{
            int hash=bitmap.getWidth()*31+bitmap.getHeight();
            int[] px=new int[side*side];
            small.getPixels(px,0,side,0,0,side,side);
            for(int p:px)hash=hash*31+(p&0xf0f0f0f0); // coarse buckets, ignores tiny edit noise
            return hash;
        }finally{
            small.recycle();
        }
    }

    private static void softBlur(float[] data,int w,int h,int radius){
        if(radius<=0 || w<2 || h<2)return;
        float[] tmp=new float[Math.max(w,h)];
        float scale=1f/(2*radius+1);
        for(int y=0;y<h;y++){
            int row=y*w;
            float sum=0;
            for(int i=-radius;i<=radius;i++)sum+=data[row+Math.max(0,Math.min(w-1,i))];
            for(int x=0;x<w;x++){
                tmp[x]=sum*scale;
                sum+=data[row+Math.min(w-1,x+radius+1)]-data[row+Math.max(0,x-radius)];
            }
            System.arraycopy(tmp,0,data,row,w);
        }
        for(int x=0;x<w;x++){
            float sum=0;
            for(int i=-radius;i<=radius;i++)sum+=data[Math.max(0,Math.min(h-1,i))*w+x];
            for(int y=0;y<h;y++){
                data[y*w+x]=sum*scale;
                sum+=data[Math.min(h-1,y+radius+1)*w+x]-data[Math.max(0,y-radius)*w+x];
            }
        }
    }
}

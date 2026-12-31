package app.photoshare;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.core.Delegate;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** MediaPipe face mesh: up to 8 faces, 478 normalized landmarks each, largest face first. */
final class Faces {
    static final int POINTS=478;
    private static final int MAX_FACES=8, DETECT_SIDE=640;
    private static Faces shared;
    private FaceLandmarker landmarker;

    static synchronized Faces get(){
        if(shared==null)shared=new Faces();
        return shared;
    }

    static final class Face {
        final float[] x=new float[POINTS], y=new float[POINTS];
        final int count;
        final float left,top,right,bottom;
        Face(float x[],float y[],int count){
            this.count=count;
            System.arraycopy(x,0,this.x,0,count);
            System.arraycopy(y,0,this.y,0,count);
            float l=Float.MAX_VALUE,t=Float.MAX_VALUE,r=-Float.MAX_VALUE,b=-Float.MAX_VALUE;
            for(int i=0;i<count;i++){
                if(this.x[i]<l)l=this.x[i];
                if(this.x[i]>r)r=this.x[i];
                if(this.y[i]<t)t=this.y[i];
                if(this.y[i]>b)b=this.y[i];
            }
            left=l;top=t;right=r;bottom=b;
        }
        float width(){return Math.max(1e-4f,right-left);}
        float height(){return Math.max(1e-4f,bottom-top);}
        float centerX(){return (left+right)*.5f;}
        float centerY(){return (top+bottom)*.5f;}
        float area(){return width()*height();}
        boolean hasIris(){return count>477;}
    }

    List<Face> detect(Context context,Bitmap bitmap)throws IOException{
        return detect(context,bitmap,()->false);
    }

    // The model resizes its input internally. Overlapping crops make small heads in groups
    // occupy more of the model input, even when a larger face was found in the first pass.
    synchronized List<Face> detect(Context context,Bitmap bitmap,BooleanSupplier stop)throws IOException{
        int w=bitmap.getWidth(),h=bitmap.getHeight();
        if(w<32||h<32)return Collections.emptyList();
        List<Face> found=new ArrayList<>();
        try{
            if(stop.getAsBoolean())throw new CancellationException();
            if(landmarker==null)landmarker=create(context.getApplicationContext());
            scan(bitmap,new Rect(0,0,w,h),found);
            int side=Math.max(256,Math.round(Math.max(w,h)*.4f));
            if(Math.max(w,h)>=480&&found.size()<MAX_FACES){
                int tw=Math.min(w,side),th=Math.min(h,side);
                int cols=steps(w,tw),rows=steps(h,th);
                for(int y=0;y<=rows;y++)for(int x=0;x<=cols;x++){
                    if(stop.getAsBoolean())throw new CancellationException();
                    int left=x*(w-tw)/Math.max(1,cols),top=y*(h-th)/Math.max(1,rows);
                    scan(bitmap,new Rect(left,top,left+tw,top+th),found);
                }
            }
        }catch(CancellationException cancelled){
            throw cancelled;
        }catch(RuntimeException|LinkageError failure){
            // Leave the next photo (or a manual retry) free to reinitialize the model.
            FaceLandmarker broken=landmarker;
            landmarker=null;
            if(broken!=null)try{broken.close();}catch(RuntimeException|LinkageError ignored){}
            throw new IOException("人脸检测失败，请重试",failure);
        }
        found.sort((a,b)->Float.compare(b.area(),a.area()));
        return new ArrayList<>(found.subList(0,Math.min(MAX_FACES,found.size())));
    }

    private static int steps(int length,int tile){
        return Math.min(2,(int)Math.ceil((length-tile)/(.75f*tile)));
    }

    private void scan(Bitmap source,Rect region,List<Face> found){
        int w=source.getWidth(),h=source.getHeight();
        float scale=Math.min(1,DETECT_SIDE/(float)Math.max(region.width(),region.height()));
        int pw=Math.max(32,Math.round(region.width()*scale)),ph=Math.max(32,Math.round(region.height()*scale));
        // MPImage owns the tile. It must never recycle the editor's original bitmap.
        Bitmap tile=Bitmap.createBitmap(pw,ph,Bitmap.Config.ARGB_8888);
        new Canvas(tile).drawBitmap(source,region,new Rect(0,0,pw,ph),new Paint(Paint.FILTER_BITMAP_FLAG));
        FaceLandmarkerResult result;
        try(MPImage image=new BitmapImageBuilder(tile).build()){
            result=landmarker.detect(image);
        }finally{
            if(!tile.isRecycled())tile.recycle();
        }
        for(List<NormalizedLandmark> points:result.faceLandmarks()){
            int count=Math.min(POINTS,points.size());
            if(count<468)continue;
            float[] x=new float[count],y=new float[count];
            for(int i=0;i<count;i++){
                NormalizedLandmark p=points.get(i);
                x[i]=(region.left+p.x()*region.width())/w;
                y[i]=(region.top+p.y()*region.height())/h;
            }
            Face face=new Face(x,y,count);
            if(face.centerX()<0||face.centerX()>1||face.centerY()<0||face.centerY()>1)continue;
            // Reject truncated meshes at interior seams. The adjacent tile sees the whole face.
            if((region.left>0&&face.left*w<=region.left+1)||(region.right<w&&face.right*w>=region.right-1)
                    ||(region.top>0&&face.top*h<=region.top+1)||(region.bottom<h&&face.bottom*h>=region.bottom-1))continue;
            if(!duplicate(face,found))found.add(face);
        }
    }
    private static boolean duplicate(Face face,List<Face> found){
        for(Face other:found){
            float w=Math.min(face.right,other.right)-Math.max(face.left,other.left);
            float h=Math.min(face.bottom,other.bottom)-Math.max(face.top,other.top);
            if(w>0&&h>0&&w*h>.55f*Math.min(face.area(),other.area()))return true;
        }
        return false;
    }

    private static FaceLandmarker create(Context context){
        BaseOptions base=BaseOptions.builder()
                .setModelAssetPath("face_landmarker.task")
                .setDelegate(Delegate.CPU)
                .build();
        FaceLandmarker.FaceLandmarkerOptions options=FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.IMAGE)
                .setNumFaces(MAX_FACES)
                .setMinFaceDetectionConfidence(.5f)
                .setMinFacePresenceConfidence(.5f)
                .setMinTrackingConfidence(.5f)
                .setOutputFaceBlendshapes(false)
                .setOutputFacialTransformationMatrixes(false)
                .build();
        return FaceLandmarker.createFromOptions(context,options);
    }
}

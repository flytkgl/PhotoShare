package app.photoshare;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.Detection;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.core.Delegate;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.facedetector.FaceDetector;
import com.google.mediapipe.tasks.vision.facedetector.FaceDetectorResult;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * MediaPipe faces: up to 8 faces, 478 normalized landmarks each, largest face first.
 * FaceLandmarker's built-in short-range detector misses turned heads, so a full-range
 * FaceDetector proposes extra boxes that are cropped and handed back to the landmarker.
 */
final class Faces {
    static final int POINTS=478;
    private static final int MAX_FACES=8, DETECT_SIDE=640, MAX_REFINE=10;
    private static final float MIN_DETECT_SCORE=.35f;
    // Faces turned further than this keep no mesh: the 478-point model folds a frontal mesh
    // onto the visible half and its feature landmarks no longer sit on eyes or lips. Such
    // faces fall through to skin-only retouching driven by the segmentation mask.
    static final float MAX_MESH_YAW=48f;
    private static Faces shared;
    private FaceLandmarker landmarker;
    private FaceDetector detector;

    static synchronized Faces get(){
        if(shared==null)shared=new Faces();
        return shared;
    }

    static final class Face {
        final float[] x=new float[POINTS], y=new float[POINTS];
        final int count;
        final float left,top,right,bottom;
        /** Absolute head yaw in degrees from the face pose matrix. */
        final float yaw;
        Face(float x[],float y[],int count){this(x,y,count,0f);}
        Face(float x[],float y[],int count,float yaw){
            this.count=count;
            this.yaw=yaw;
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
        List<float[]> boxes=new ArrayList<>();
        try{
            if(stop.getAsBoolean())throw new CancellationException();
            if(landmarker==null)landmarker=create(context.getApplicationContext());
            if(detector==null)detector=createDetector(context.getApplicationContext());
            scan(bitmap,new Rect(0,0,w,h),found);
            boxes(bitmap,new Rect(0,0,w,h),boxes);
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
            refine(bitmap,boxes,found,stop);
            // Drop meshes folded onto side profiles; segmentation handles those faces instead.
            for(int i=found.size()-1;i>=0;i--)if(found.get(i).yaw>MAX_MESH_YAW)found.remove(i);
        }catch(CancellationException cancelled){
            throw cancelled;
        }catch(RuntimeException|LinkageError failure){
            // Leave the next photo (or a manual retry) free to reinitialize the models.
            FaceLandmarker broken=landmarker;
            landmarker=null;
            if(broken!=null)try{broken.close();}catch(RuntimeException|LinkageError ignored){}
            FaceDetector brokenDetector=detector;
            detector=null;
            if(brokenDetector!=null)try{brokenDetector.close();}catch(RuntimeException|LinkageError ignored){}
            throw new IOException("人脸检测失败，请重试",failure);
        }
        found.sort((a,b)->Float.compare(b.area(),a.area()));
        return new ArrayList<>(found.subList(0,Math.min(MAX_FACES,found.size())));
    }

    private static int steps(int length,int tile){
        return Math.min(2,(int)Math.ceil((length-tile)/(.75f*tile)));
    }

    // Runs the full-range detector on one tile and records boxes (pixels + score) in full-image coordinates.
    private void boxes(Bitmap source,Rect region,List<float[]> out){
        int w=source.getWidth(),h=source.getHeight();
        // The task resizes its input internally, so the region is copied at native resolution.
        int pw=region.width(),ph=region.height();
        Bitmap tile=Bitmap.createBitmap(pw,ph,Bitmap.Config.ARGB_8888);
        new Canvas(tile).drawBitmap(source,region,new Rect(0,0,pw,ph),new Paint(Paint.FILTER_BITMAP_FLAG));
        FaceDetectorResult result;
        try(MPImage image=new BitmapImageBuilder(tile).build()){
            result=detector.detect(image);
        }finally{
            if(!tile.isRecycled())tile.recycle();
        }
        for(Detection detection:result.detections()){
            if(detection.categories().isEmpty())continue;
            float score=detection.categories().get(0).score();
            if(score<MIN_DETECT_SCORE)continue;
            RectF box=detection.boundingBox();
            // Task outputs are pixels of the tile passed in; some builds report normalized corners.
            boolean normalized=box.right<=1.5f && box.bottom<=1.5f;
            float bx0=normalized?box.left*pw:box.left, by0=normalized?box.top*ph:box.top;
            float bx1=normalized?box.right*pw:box.right, by1=normalized?box.bottom*ph:box.bottom;
            float sx=region.width()/(float)pw, sy=region.height()/(float)ph;
            float l=Math.max(0,Math.min(w,region.left+bx0*sx));
            float t=Math.max(0,Math.min(h,region.top+by0*sy));
            float r=Math.max(0,Math.min(w,region.left+bx1*sx));
            float b=Math.max(0,Math.min(h,region.top+by1*sy));
            if(r-l<12||b-t<12)continue;
            out.add(new float[]{l,t,r,b,score});
        }
    }

    private static boolean covers(float[] box,Face face,int w,int h){
        float ix=Math.min(box[2],face.right*w)-Math.max(box[0],face.left*w);
        float iy=Math.min(box[3],face.bottom*h)-Math.max(box[1],face.top*h);
        if(ix<=0||iy<=0)return false;
        float area=Math.max(1f,(box[2]-box[0])*(box[3]-box[1]));
        return ix*iy>=.4f*area;
    }

    private static boolean overlaps(float[] a,float[] b){
        float ix=Math.min(a[2],b[2])-Math.max(a[0],b[0]);
        float iy=Math.min(a[3],b[3])-Math.max(a[1],b[1]);
        if(ix<=0||iy<=0)return false;
        float smallest=Math.min((a[2]-a[0])*(a[3]-a[1]),(b[2]-b[0])*(b[3]-b[1]));
        return smallest>0 && ix*iy>=.5f*smallest;
    }

    // Hands detector boxes that no mesh face explains back to the landmarker as generous crops.
    // A mesh that still fails there (true profile) is simply not added; skin retouching covers it.
    private void refine(Bitmap source,List<float[]> boxes,List<Face> found,BooleanSupplier stop){
        if(boxes.isEmpty())return;
        int w=source.getWidth(),h=source.getHeight();
        boxes.sort((a,b)->Float.compare(b[4],a[4]));
        List<float[]> tried=new ArrayList<>();
        int attempted=0;
        for(float[] box:boxes){
            if(attempted>=MAX_REFINE)break;
            if(stop.getAsBoolean())throw new CancellationException();
            boolean mesh=false;
            for(Face face:found)if(covers(box,face,w,h)){mesh=true;break;}
            if(mesh)continue;
            boolean duplicate=false;
            for(float[] done:tried)if(overlaps(box,done)){duplicate=true;break;}
            if(duplicate)continue;
            tried.add(box);
            float side=Math.max(box[2]-box[0],box[3]-box[1])*1.75f;
            float cx=(box[0]+box[2])*.5f,cy=(box[1]+box[3])*.5f;
            int left=Math.max(0,Math.round(cx-side*.5f)),top=Math.max(0,Math.round(cy-side*.5f));
            int right=Math.min(w,Math.round(cx+side*.5f)),bottom=Math.min(h,Math.round(cy+side*.5f));
            if(right-left<40||bottom-top<40)continue;
            attempted++;
            scan(source,new Rect(left,top,right,bottom),found);
        }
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
        List<float[]> matrices=result.facialTransformationMatrixes().orElse(null);
        int faceIndex=0;
        for(List<NormalizedLandmark> points:result.faceLandmarks()){
            float yaw=matrices!=null&&faceIndex<matrices.size()?yawOf(matrices.get(faceIndex)):0f;
            faceIndex++;
            int count=Math.min(POINTS,points.size());
            if(count<468)continue;
            float[] x=new float[count],y=new float[count];
            for(int i=0;i<count;i++){
                NormalizedLandmark p=points.get(i);
                x[i]=(region.left+p.x()*region.width())/w;
                y[i]=(region.top+p.y()*region.height())/h;
            }
            Face face=new Face(x,y,count,yaw);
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
                .setOutputFacialTransformationMatrixes(true)
                .build();
        return FaceLandmarker.createFromOptions(context,options);
    }

    /** Absolute yaw (degrees) from MediaPipe's column-major 4x4 facial transformation matrix. */
    static float yawOf(float[] m){
        if(m==null||m.length<11)return 0f;
        double r00=m[0],r10=m[1],r20=m[2];
        return (float)Math.abs(Math.toDegrees(Math.atan2(-r20,Math.hypot(r00,r10))));
    }

    private static FaceDetector createDetector(Context context){
        BaseOptions base=BaseOptions.builder()
                .setModelAssetPath("blaze_face_full_range.tflite")
                .setDelegate(Delegate.CPU)
                .build();
        FaceDetector.FaceDetectorOptions options=FaceDetector.FaceDetectorOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.IMAGE)
                .setMinDetectionConfidence(MIN_DETECT_SCORE)
                .setMinSuppressionThreshold(.3f)
                .build();
        return FaceDetector.createFromOptions(context,options);
    }
}

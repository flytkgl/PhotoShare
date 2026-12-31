package app.photoshare;

import android.content.Context;
import android.graphics.Bitmap;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.core.Delegate;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** MediaPipe face mesh: up to 8 faces, 478 normalized landmarks each, largest face first. */
final class Faces {
    static final int POINTS=478;
    private static final int MAX_FACES=8, DETECT_SIDE=640;
    private static Faces shared;
    private FaceLandmarker landmarker;
    private boolean unavailable;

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

    /** Landmark coordinates are normalized to the bitmap passed in; a failed model load degrades to no faces. */
    synchronized List<Face> detect(Context context,Bitmap bitmap){
        if(bitmap==null || bitmap.isRecycled() || bitmap.getWidth()<32 || bitmap.getHeight()<32 || unavailable)
            return Collections.emptyList();
        Bitmap probe=null;
        try {
            probe=bitmap;
            int side=Math.max(bitmap.getWidth(),bitmap.getHeight());
            if(side>DETECT_SIDE){
                float scale=DETECT_SIDE/(float)side;
                Bitmap scaled=Bitmap.createScaledBitmap(bitmap,Math.max(1,Math.round(bitmap.getWidth()*scale)),
                        Math.max(1,Math.round(bitmap.getHeight()*scale)),true);
                if(probe!=bitmap)probe.recycle();
                probe=scaled;
            }
            if(probe.getConfig()!=Bitmap.Config.ARGB_8888){
                Bitmap copy=probe.copy(Bitmap.Config.ARGB_8888,false);
                if(copy!=null){
                    if(probe!=bitmap)probe.recycle();
                    probe=copy;
                }
            }
            if(landmarker==null)landmarker=create(context.getApplicationContext());
            MPImage image=new BitmapImageBuilder(probe).build();
            FaceLandmarkerResult result=landmarker.detect(image);
            List<List<NormalizedLandmark>> lists=result.faceLandmarks();
            List<Face> faces=new ArrayList<>();
            for(List<NormalizedLandmark> list:lists){
                int count=Math.min(POINTS,list.size());
                if(count<468)continue;
                float[] x=new float[count],y=new float[count];
                for(int i=0;i<count;i++){
                    NormalizedLandmark point=list.get(i);
                    x[i]=point.x();
                    y[i]=point.y();
                }
                faces.add(new Face(x,y,count));
            }
            Collections.sort(faces,(a,b)->Float.compare(b.area(),a.area()));
            if(faces.size()>MAX_FACES)return new ArrayList<>(faces.subList(0,MAX_FACES));
            return faces;
        }catch(Throwable error){
            unavailable=true;
            if(landmarker!=null){
                try{landmarker.close();}catch(Throwable ignored){}
                landmarker=null;
            }
            return Collections.emptyList();
        }finally{
            if(probe!=null && probe!=bitmap && !probe.isRecycled())probe.recycle();
        }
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

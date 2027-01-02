package app.photoshare;

import android.graphics.Bitmap;
import android.widget.ImageView;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/** Preview decoding/rendering pipeline and its background tasks. */
final class PreviewRenderer {
    private final Editor e;
    Bitmap source,graded;
    private Bitmap base,pendingDetail;
    private int sourceSide;
    private boolean detailLoading;
    String message="正在读取照片…";
    private long request;
    int tileGeneration;
    private final ArrayList<Bitmap> looks=new ArrayList<>();

    PreviewRenderer(Editor editor){e=editor;}

    List<Bitmap> looks(){return looks;}
    Bitmap base(){return base;}
    boolean comparing(){return source!=null && graded!=null;}

    void resetForSelection(){
        detailLoading=false;
        message="正在读取照片…";
        base=source=graded=pendingDetail=null;
        looks.clear();
        sourceSide=0;
    }

    /** Cancels in-flight renders when leaving the screen. */
    void cancel(){request++;}

    /** Hands editor bitmaps back before the background export allocates full-size buffers. */
    void release(){
        request++;
        Bitmap[] all={source,graded,base,pendingDetail};
        for(Bitmap b:all)if(b!=null)b.recycle();
        source=graded=base=pendingDetail=null;
        for(Bitmap b:looks)if(b!=null)b.recycle();
        looks.clear();
        sourceSide=0;
    }

    void load(Shot shot,int target,int id){
        e.worker.execute(()->{
            if(e.selection!=id)return;
            try {
                Bitmap b=e.imaging.decode(shot.uri,target,4600000,false);
                if(e.selection!=id){b.recycle();return;}
                Bitmap quick=scaled(b,920);
                e.ui.post(()->{
                    if(id!=e.selection)return;
                    source=b;base=quick;sourceSide=target;
                    if(e.panelOpen&&(e.tab==Editor.PORTRAIT||e.tab==Editor.PRESETS))e.panel();
                    e.refreshHistogram();
                    render(false);
                    e.preview.invalidate();
                });
            }catch(Exception|OutOfMemoryError ex) {
                e.ui.post(()->{
                    if(id!=e.selection)return;
                    message="读取失败，点缩略图重试";
                    if(e.tab==Editor.PORTRAIT&&e.panelOpen)e.panel();
                    e.preview.invalidate();
                    e.toast("请尝试本地的 JPG、PNG 或 HEIC 照片");
                });
            }
        });
    }

    private Bitmap scaled(Bitmap b,int side) {
        float s=Math.min(1,side/(float)Math.max(b.getWidth(),b.getHeight()));
        return Bitmap.createScaledBitmap(b,Math.max(1,Math.round(s*b.getWidth())),
                Math.max(1,Math.round(s*b.getHeight())),true);
    }

    void detail(float z){
        int max=Runtime.getRuntime().maxMemory()>=384L<<20?4608:3264;
        if(z<1.6f||source==null||detailLoading||sourceSide>=max||e.busy||Math.max(source.getWidth(),source.getHeight())<sourceSide-1)return;
        if(pendingDetail!=null)return;
        detailLoading=true;
        Shot shot=e.session.currentShot();
        int id=e.selection;
        e.worker.execute(()->{
            if(id!=e.selection)return;
            try{
                Bitmap full=e.imaging.decode(shot.uri,max,max==4608?12800000:6800000,false);
                e.ui.post(()->{
                    if(id!=e.selection){full.recycle();return;}
                    detailLoading=false;
                    if(full.getWidth()<=source.getWidth() && full.getHeight()<=source.getHeight()) {
                        full.recycle();
                        sourceSide=max;
                        return;
                    }
                    // Keep the displayed pair intact while the larger original is being graded.
                    pendingDetail=full;
                    render(false);
                });
            }catch(Exception|OutOfMemoryError error) {
                e.ui.post(()->{if(id==e.selection){detailLoading=false;sourceSide=max;}});
            }
        });
    }

    private void showFrame(Bitmap input,Bitmap result){
        if(input==pendingDetail && input!=null) {
            source=input;
            sourceSide=Integer.MAX_VALUE;
            pendingDetail=null;
        }
        graded=result;
        e.preview.invalidate();
    }

    void render(boolean fast){
        e.ui.removeCallbacks(e.polish);
        long seq=++request;
        Recipe p=e.current();
        if(source==null || p==null || e.busy)return;
        Bitmap full=pendingDetail!=null?pendingDetail:source;
        if(p.faceEdited())e.ensureFaces();
        List<Faces.Face> faceSnapshot=e.faceList();
        // Skin-only retouching also reaches side faces without a mesh, so an empty face
        // list must not short-circuit whitening or smoothing.
        boolean skinOnly=p.face[Recipe.WHITEN]>0 || p.face[Recipe.SMOOTH]>0;
        if(!p.colorChanged() && (!p.faceEdited()||(faceSnapshot.isEmpty()&&!skinOnly))) {
            showFrame(full,null);
            return;
        }
        Bitmap input=fast?base:full;
        Recipe copy=new Recipe(p);
        e.worker.execute(()->{
            if(seq!=request)return;
            Bitmap result=null;
            try{
                result=input.copy(Bitmap.Config.ARGB_8888,true);
                e.imaging.adjust(result,copy,faceSnapshot,()->seq!=request,fast);
                Bitmap ready=result;
                e.ui.post(()->{
                    if(seq!=request){ ready.recycle();return; }
                    showFrame(input,ready);
                });
            }catch(CancellationException stop){if(result!=null)result.recycle();}
            catch(java.io.IOException missing){
                if(result!=null)result.recycle();
                e.ui.post(()->{
                    if(seq!=request || e.leaving)return;
                    showFrame(input,null);
                    e.toast(missing.getMessage());
                });
            }
            catch(OutOfMemoryError oom){
                if(result!=null)result.recycle();
                if(!fast) e.ui.post(()->{
                    if(seq!=request)return;
                    if(input==pendingDetail) {
                        pendingDetail=null;
                        sourceSide=Integer.MAX_VALUE;
                        render(false);
                    } else if(input!=base) renderQuickOnly();
                    else e.toast("预览内存不足，请切换照片后重试");
                });
                else e.ui.post(()->e.toast("预览内存不足，请切换照片后重试"));
            }
        });
        if(fast)e.ui.postDelayed(e.polish,160);
    }

    private void renderQuickOnly() {
        render(true);
        e.ui.removeCallbacks(e.polish);
    }

    void filterTiles(Shot shot) {
        if(shot.thumb==null || e.leaving || e.current()==null)return;
        looks.clear();
        Bitmap thumb=scaled(shot.thumb,118);
        for(int i=0;i<Recipe.LOOKS.length;i++) {
            Recipe p=new Recipe();
            p.look=i;
            Bitmap b=thumb.copy(Bitmap.Config.ARGB_8888,true);
            if(i!=0)new Imaging.Tone(p,null).apply(b,()->false);
            looks.add(b);
        }
        if(e.filtering()||e.tab==Editor.PRESETS||e.tab==Editor.MARK)e.panel();
    }

    void renderTile(ImageView tile,Recipe style,Bitmap thumb){
        // Discard stale card requests before parsing another large LUT.
        int generation=tileGeneration;
        if(style.faceEdited())e.ensureFaces();
        Recipe copy=new Recipe(style);
        copy.targetFrom(e.current());
        List<Faces.Face> snapshot=e.faceList();
        e.small.execute(()->{
            if(generation!=tileGeneration || e.leaving)return;
            Bitmap sample=null;
            try {
                sample=thumb.copy(Bitmap.Config.ARGB_8888,true);
                e.imaging.adjust(sample,copy,snapshot,()->tileGeneration!=generation);
                Bitmap ready=sample;
                e.ui.post(()->{
                    if(!e.leaving&&generation==tileGeneration&&tile.isAttachedToWindow())tile.setImageBitmap(ready);
                    else ready.recycle();
                });
            }catch(java.io.IOException|CancellationException|OutOfMemoryError error){
                if(sample!=null)sample.recycle();
            }
        });
    }
}

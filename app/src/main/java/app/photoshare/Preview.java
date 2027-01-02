package app.photoshare;

import android.graphics.*;
import android.view.*;
import java.util.List;
import java.util.Locale;

final class Preview extends View {
    private final Editor editor;
    private final Paint image=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF safe=new RectF(), box=new RectF(), full=new RectF();
    private final ScaleGestureDetector pinch;
    private final GestureDetector gestures;
    private float zoom=1, dx,dy, lastX,lastY;
    private boolean original, multi, dragging;
    private int handle,facePressed=-1;
    private RectF mark;
    private final Matrix faceInverse=new Matrix();
    private float faceW,faceH;
    private boolean faceOverlay;
    private final float d;
    private final Runnable compare=this::beginCompare;
    private void beginCompare(){
        if(!multi&&!dragging && handle==0 && editor.renderer.source!=null) {
            original=true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            invalidate();
        }
    }
    Preview(Editor activity) {
        super(activity);
        editor=activity;
        d=getResources().getDisplayMetrics().density;
        setBackgroundColor(0xff0c0e11);
        setContentDescription("照片预览，双指缩放，双击放大或复位，长按查看原图");
        pinch=new ScaleGestureDetector(activity,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector g) {
                magnify(g.getFocusX(),g.getFocusY(),zoom*g.getScaleFactor());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        gestures=new GestureDetector(activity,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onSingleTapConfirmed(MotionEvent e){
                if(!multi&&!dragging&&!original && editor.renderer.source!=null&&faceAt(e.getX(),e.getY())<0)
                    editor.toggleOverlay();
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent e) {
                if(zoom>1.01f) resetZoom();
                else magnify(e.getX(),e.getY(),2.6f);
                return true;
            }
        });
        gestures.setIsLongpressEnabled(false);
    }
    void compareOriginal(boolean show){
        removeCallbacks(compare);
        original=show;
        invalidate();
    }
    void resetZoom() {
        zoom=1; dx=dy=0; original=false; mark=null;
        removeCallbacks(compare);
        invalidate();
    }
    void magnify(float x,float y,float next) {
        next=bound(next,1,8);
        float k=next/zoom;
        dx=(dx+getWidth()/2f-x)*k+x-getWidth()/2f;
        dy=(dy+getHeight()/2f-y)*k+y-getHeight()/2f;
        zoom=next;
        editor.detail(zoom);
        invalidate();
    }
    static float bound(float v,float min,float max){return Math.max(min,Math.min(max,v));}
    @Override protected void onDraw(Canvas c) {
        Bitmap src=editor.renderer.source;
        if(src==null || editor.current()==null) {
            badge(c,editor.renderer.message,getWidth()/2f,getHeight()/2f);
            return;
        }
        Recipe p=editor.current();
        boolean framing=editor.framing();
        Recipe.Frame frame=new Recipe.Frame(p,src.getWidth(),src.getHeight());
        full.set(0,0,frame.w,frame.h);
        RectF area=framing?full:frame.rect;
        float pad=framing?18*d:0;
        float scale=zoom*Math.min((getWidth()-2*pad)/area.width(),(getHeight()-2*pad)/area.height());
        if(scale<=0) return;
        float w=area.width()*scale,h=area.height()*scale;
        float x=Math.max(0,(w-getWidth())/2),y=Math.max(0,(h-getHeight())/2);
        dx=bound(dx,-x,x); dy=bound(dy,-y,y);
        float l=(getWidth()-w)/2+dx, t=(getHeight()-h)/2+dy;
        safe.set(l,t,l+w,t+h);
        box.set(safe);
        if(framing) box.set(l+p.crop.left*w,t+p.crop.top*h,l+p.crop.right*w,t+p.crop.bottom*h);
        Bitmap shown=original||editor.renderer.graded==null?src:editor.renderer.graded;
        c.save();
        c.clipRect(safe);
        // The layout is in source coordinates even when the interactive bitmap is smaller.
        Matrix placement=frame.map(src,area,safe);
        if(shown!=src) placement.preScale(src.getWidth()/(float)shown.getWidth(),
                src.getHeight()/(float)shown.getHeight());
        c.drawBitmap(shown,placement,image);
        mark=null;
        if(!original && p.mark) {
            c.save();
            c.clipRect(box);
            mark=p.watermark(c,box,editor.logos.get(p.logo),editor.exifLines(p));
            c.restore();
        }
        drawFaces(c,placement,shown,p,original);
        c.restore();
        if(framing&&!original) grid(c);
        if(original) badge(c,"原图",getWidth()/2f,25*d);
        else if(zoom>1.01f) badge(c,String.format(Locale.ROOT,"%.1f×",zoom),getWidth()-37*d,23*d);
    }
    private void badge(Canvas c,String label,float cx,float cy) {
        pen.setStyle(Paint.Style.FILL);
        pen.setTextSize(12*d);
        pen.setTextAlign(Paint.Align.CENTER);
        float r=pen.measureText(label)*.5f+11*d;
        pen.setColor(0xbf14171a);
        c.drawRoundRect(cx-r,cy-13*d,cx+r,cy+13*d,14*d,14*d,pen);
        pen.setColor(Color.WHITE);
        c.drawText(label,cx,cy-(pen.ascent()+pen.descent())*.5f,pen);
    }
    private void drawFaces(Canvas c,Matrix placement,Bitmap shown,Recipe p,boolean original){
        faceOverlay=false;
        if(original || !editor.facesPickable())return;
        List<Faces.Face> list=editor.faceList();
        int chosen=list.indexOf(p.targetFace(list));
        float sw=shown.getWidth(), sh=shown.getHeight();
        faceW=sw;faceH=sh;
        if(!placement.invert(faceInverse))return;
        faceOverlay=true;
        float[] pts=new float[8];
        for(int i=0;i<list.size();i++){
            Faces.Face f=list.get(i);
            pts[0]=f.left*sw; pts[1]=f.top*sh;
            pts[2]=f.right*sw; pts[3]=f.top*sh;
            pts[4]=f.right*sw; pts[5]=f.bottom*sh;
            pts[6]=f.left*sw; pts[7]=f.bottom*sh;
            placement.mapPoints(pts);
            Path path=new Path();
            path.moveTo(pts[0],pts[1]);
            path.lineTo(pts[2],pts[3]);
            path.lineTo(pts[4],pts[5]);
            path.lineTo(pts[6],pts[7]);
            path.close();
            boolean on=i==chosen;
            pen.setStyle(Paint.Style.STROKE);
            pen.setPathEffect(null);
            pen.setStrokeWidth((on?2.2f:1.2f)*d);
            pen.setColor(on?0xff95efd0:0x99ffffff);
            c.drawPath(path,pen);
            // Numbered handle at the first corner so users can tell which face is active.
            float bx=pts[0], by=pts[1], r=9*d;
            pen.setStyle(Paint.Style.FILL);
            pen.setColor(on?0xff95efd0:0xb314171a);
            c.drawCircle(bx,by,r,pen);
            pen.setColor(on?0xff0c0e11:0xffffffff);
            pen.setTextSize(11*d);
            pen.setTextAlign(Paint.Align.CENTER);
            c.drawText(String.valueOf(i+1),bx,by-(pen.ascent()+pen.descent())*.5f,pen);
        }
    }
    private int faceAt(float x,float y){
        if(!faceOverlay || !safe.contains(x,y) || !editor.facesPickable())return -1;
        float[] pt={x,y};
        faceInverse.mapPoints(pt);
        if(faceW<=0 || faceH<=0)return -1;
        float nx=pt[0]/faceW, ny=pt[1]/faceH;
        List<Faces.Face> list=editor.faceList();
        for(int i=0;i<list.size() && i<8;i++){
            Faces.Face f=list.get(i);
            if(nx>=f.left-.015f && nx<=f.right+.015f && ny>=f.top-.015f && ny<=f.bottom+.015f)return i;
        }
        return -1;
    }
    private void grid(Canvas c) {
        pen.setColor(0x9505080b);
        pen.setStyle(Paint.Style.FILL);
        c.drawRect(safe.left,safe.top,safe.right,box.top,pen);
        c.drawRect(safe.left,box.bottom,safe.right,safe.bottom,pen);
        c.drawRect(safe.left,box.top,box.left,box.bottom,pen);
        c.drawRect(box.right,box.top,safe.right,box.bottom,pen);
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeWidth(d*.85f);
        pen.setColor(0xafffffff);
        c.drawRect(box,pen);
        pen.setColor(0x77ffffff);
        for(int i=1;i<=2;i++) {
            float x=box.left+i*box.width()/3, y=box.top+i*box.height()/3;
            c.drawLine(x,box.top,x,box.bottom,pen);
            c.drawLine(box.left,y,box.right,y,pen);
        }
        pen.setColor(Color.WHITE);
        pen.setStrokeWidth(3*d);
        for(int i=0;i<4;i++) {
            float x=i%2==0?box.left:box.right,y=i<2?box.top:box.bottom;
            c.drawLine(x,y,x+(i%2==0?1:-1)*Math.min(box.width()*.22f,17*d),y,pen);
            c.drawLine(x,y,x,y+(i<2?1:-1)*Math.min(box.height()*.22f,17*d),pen);
        }
    }
    private int hit(float x,float y) {
        if(editor.framing()) {
            for(int i=0;i<4;i++) {
                if(Math.abs(x-(i%2==0?box.left:box.right))<25*d &&
                        Math.abs(y-(i<2?box.top:box.bottom))<25*d) return i+1;
            }
            if(box.contains(x,y) && (zoom==1||box.width()<safe.width()||box.height()<safe.height()))return 5;
        }
        if(editor.marking() && mark!=null) {
            RectF touch=new RectF(mark);
            touch.inset(-18*d,-18*d);
            if(touch.contains(x,y)) return 6;
        }
        return 0;
    }
    private void moveCrop(Recipe p,float x,float y) {
        RectF r=p.crop;
        if(handle==5) {
            r.offset(bound((x-lastX)/safe.width(),-r.left,1-r.right),
                    bound((y-lastY)/safe.height(),-r.top,1-r.bottom));
            return;
        }
        boolean left=handle%2!=0,top=handle<=2;
        float ax=left?r.right:r.left,ay=top?r.bottom:r.top;
        float mx=left?ax:1-ax,my=top?ay:1-ay;
        float width=bound((left?-1:1)*((x-safe.left)/safe.width()-ax),.06f,mx);
        float height=bound((top?-1:1)*((y-safe.top)/safe.height()-ay),.06f,my);
        if(p.ratio>0) {
            float k=p.aspect(editor.renderer.source.getWidth(),editor.renderer.source.getHeight())*safe.height()/safe.width();
            float max=Math.min(mx,my*k);
            width=bound((width+height*k)*.5f,Math.min(max,Math.max(.06f,.06f*k)),max);
            height=width/k;
        }
        r.set(left?ax-width:ax,top?ay-height:ay,left?ax:ax+width,top?ay:ay+height);
    }
    @Override public boolean onTouchEvent(MotionEvent e) {
        Recipe p=editor.current();
        if(editor.renderer.source==null||p==null||safe.width()<=0)return true;
        int action=e.getActionMasked();
        float x=e.getX(),y=e.getY();
        if(action==MotionEvent.ACTION_DOWN) {
            if(zoom>1.01f) editor.detail(zoom);
            multi=dragging=false;
            lastX=x;lastY=y;
            handle=hit(x,y);
            facePressed=faceAt(x,y);
            postDelayed(compare,275);
        } else if(action==MotionEvent.ACTION_POINTER_DOWN) {
            multi=true;
            removeCallbacks(compare);
            original=false;
            invalidate();
        }
        pinch.onTouchEvent(e);
        gestures.onTouchEvent(e);
        if(action==MotionEvent.ACTION_MOVE&&!multi&&!original) {
            if(!dragging&&Math.hypot(x-lastX,y-lastY)>4*d) {
                dragging=true;
                removeCallbacks(compare);
            }
            if(dragging) {
                if(handle==6 && mark!=null) {
                    p.wx=bound(p.wx+(x-lastX)/Math.max(1,box.width()-mark.width()-.068f*Math.min(box.width(),box.height())),0,1);
                    p.wy=bound(p.wy+(y-lastY)/Math.max(1,box.height()-mark.height()-.068f*Math.min(box.width(),box.height())),0,1);
                } else if(handle>0 && handle!=6) moveCrop(p,x,y);
                else {dx+=x-lastX;dy+=y-lastY;}
                lastX=x; lastY=y;
                invalidate();
            }
        }
        if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
            removeCallbacks(compare);
            boolean wasOriginal=original;
            original=false;
            invalidate();
            if(dragging&&handle!=0){
                if(handle==6)editor.markMoved();
                else editor.changed();
            } else if(!dragging && action==MotionEvent.ACTION_UP && !wasOriginal && !multi && facePressed>=0){
                editor.selectFace(facePressed);
            }
            facePressed=-1;
        }
        return true;
    }
}

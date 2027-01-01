package app.photoshare;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.view.MotionEvent;
import android.view.View;

/** Hue–saturation color wheel used by the grading panel: angle picks hue, radius picks saturation. */
final class ToneWheel extends View {
    interface Listener {
        void onStart();
        void onDrag(int hue,int saturation);
        void onFinish(int hue,int saturation);
        void onCancel();
    }
    private static final int[] HUES=new int[25];
    static {
        for(int i=0;i<HUES.length;i++)HUES[i]=Color.HSVToColor(new float[]{(i%24)*15f,1f,1f});
    }
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wheelPaint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip=new Path();
    private final float[] hsv=new float[3];
    private final float d;
    private Bitmap base;
    private int hue,saturation;
    private boolean selected,dragging;
    private Listener listener;

    ToneWheel(Context context){
        super(context);
        d=context.getResources().getDisplayMetrics().density;
        setClickable(true);
        setContentDescription("色轮，拖动调整色相和饱和度");
    }

    void setListener(Listener value){listener=value;}
    void setTone(int hue,int saturation){this.hue=((hue%360)+360)%360;this.saturation=Math.max(0,Math.min(100,saturation));invalidate();}
    void select(boolean value){if(selected!=value){selected=value;invalidate();}}
    int hue(){return hue;}
    int saturation(){return saturation;}

    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        super.onSizeChanged(w,h,oldW,oldH);
        if(base!=null){base.recycle();base=null;}
        if(w<=0 || h<=0)return;
        float cx=w*.5f,cy=h*.5f,r=radius();
        if(r<=0)return;
        clip.reset();
        clip.addCircle(cx,cy,r,Path.Direction.CW);
        // Rasterise the wheel once in software. Drawing the sweep and radial shaders straight
        // to a hardware canvas leaves a bright hairline along the sweep's zero angle.
        base=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(base);
        c.save();
        c.clipPath(clip);
        wheelPaint.setStyle(Paint.Style.FILL);
        wheelPaint.setShader(new SweepGradient(cx,cy,HUES,null));
        c.drawCircle(cx,cy,r,wheelPaint);
        wheelPaint.setShader(new RadialGradient(cx,cy,r,new int[]{0xffffffff,0x00ffffff},new float[]{0f,1f},Shader.TileMode.CLAMP));
        c.drawCircle(cx,cy,r,wheelPaint);
        wheelPaint.setShader(null);
        c.restore();
    }

    private float radius(){return Math.max(1,Math.min(getWidth(),getHeight())*.5f-1.6f*d);}

    @Override protected void onDetachedFromWindow(){
        super.onDetachedFromWindow();
        if(base!=null){base.recycle();base=null;}
    }

    @Override protected void onDraw(Canvas c){
        float cx=getWidth()*.5f,cy=getHeight()*.5f,r=radius();
        if(base==null || base.getWidth()!=getWidth() || base.getHeight()!=getHeight())
            onSizeChanged(getWidth(),getHeight(),0,0);
        if(base!=null)c.drawBitmap(base,0,0,null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth((selected?1.8f:1f)*d);
        paint.setColor(selected?Editor.ACCENT:0xff4a4f58);
        c.drawCircle(cx,cy,r,paint);
        double angle=Math.toRadians(hue);
        float len=r*saturation/100f;
        float mx=cx+(float)(Math.cos(angle)*len),my=cy+(float)(Math.sin(angle)*len);
        float marker=Math.max((dragging?5.2f:4.6f)*d,r*(dragging?.085f:.075f));
        paint.setStyle(Paint.Style.FILL);
        hsv[0]=hue;hsv[1]=saturation/100f;hsv[2]=.96f;
        paint.setColor(Color.HSVToColor(hsv));
        c.drawCircle(mx,my,marker,paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.4f*d);
        paint.setColor(0xff14161b);
        c.drawCircle(mx,my,marker,paint);
        paint.setStrokeWidth(1f*d);
        paint.setColor(0xccffffff);
        c.drawCircle(mx,my,marker-1.2f*d,paint);
    }

    private void track(float x,float y,boolean finish){
        float cx=getWidth()*.5f,cy=getHeight()*.5f,r=radius();
        float dx=x-cx,dy=y-cy,dist=(float)Math.hypot(dx,dy);
        int nextSat=Math.round(Math.max(0,Math.min(1,dist/r))*100);
        int nextHue=hue;
        if(nextSat>0){
            float deg=(float)Math.toDegrees(Math.atan2(dy,dx));
            if(deg<0)deg+=360;
            nextHue=Math.round(deg)%360;
        }
        boolean changed=nextHue!=hue || nextSat!=saturation;
        hue=nextHue;saturation=nextSat;
        if(changed || finish)invalidate();
        if(finish)listener.onFinish(hue,saturation);
        else if(changed)listener.onDrag(hue,saturation);
    }

    @Override public boolean onTouchEvent(MotionEvent e){
        if(listener==null)return false;
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            dragging=true;
            getParent().requestDisallowInterceptTouchEvent(true);
            listener.onStart();
            track(e.getX(),e.getY(),false);
            invalidate();
            return true;
        }
        if(action==MotionEvent.ACTION_MOVE){
            if(dragging)track(e.getX(),e.getY(),false);
            return true;
        }
        if(action==MotionEvent.ACTION_UP){
            // Finish before the panel rebuilds: detaching this view makes the framework send
            // a stray CANCEL, and dragging must already be false so it cannot undo the result.
            boolean active=dragging;
            dragging=false;
            if(active)track(e.getX(),e.getY(),true);
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
            invalidate();
            return true;
        }
        if(action==MotionEvent.ACTION_CANCEL){
            if(dragging && listener!=null)listener.onCancel();
            dragging=false;
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
            invalidate();
            return true;
        }
        return super.onTouchEvent(e);
    }
}

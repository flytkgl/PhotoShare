package app.photoshare;

import android.app.*;
import android.content.res.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import java.util.ArrayDeque;
import java.util.Arrays;

final class CurvePanel extends LinearLayout {
    private static final String[] STYLES={"收白场","线性","抬黑","压黑","提亮","压暗","S 曲线","反 S","阈值"};
    private static final int[][] SHAPES={
        {0,0,219,255}, Curves.LINE,{0,22,255,255},
        {28,0,255,255},{0,0,120,157,255,255},{0,0,148,110,255,255},
        {0,0,75,46,177,216,255,255},{0,0,56,86,209,171,255,255},{126,0,127,255}};
    static final int BAR_HEIGHT=116;
    private static final String[] LABELS={"RGB","红色","绿色","蓝色","亮度"};
    private final Editor activity;
    private final Recipe recipe;
    private final float d;
    private final Graph graph;
    private final TextView coords,remove,back,forward;
    private final LinearLayout channels,tools;
    private final Channel[] tabs=new Channel[Curves.NAMES.length];
    private final ArrayDeque<Edit> history=new ArrayDeque<>(),future=new ArrayDeque<>();
    private boolean hidden,comparing;
    private final Symbol eye;
    private int channel,selected=-1;
    private int[][] bins;

    private static final class Edit {
        final int channel;
        final Curves saved;
        Edit(int c, Curves curves) {channel=c;saved=new Curves(curves);}
    }
    private int px(float n){return Math.round(n*d);}
    private LayoutParams dims(int w,int h){
        return new LayoutParams(w<0?w:px(w),h<0?h:px(h));
    }
    private TextView button(String title,int color,Runnable click) {
        TextView t=new TextView(activity);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(13);
        t.setSingleLine(true);
        t.setText(title);
        t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        t.setOnClickListener(v->click.run());
        return t;
    }
    private TextView floating(String title,Runnable run){
        TextView b=button(title,Editor.TEXT,run);
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(0xa6101319);
        bg.setCornerRadius(px(18));
        b.setBackground(bg);
        return b;
    }
    CurvePanel(Editor editor,Recipe p,int initial) {
        super(editor);
        activity=editor;
        d=getResources().getDisplayMetrics().density;
        recipe=p;
        channel=initial;
        setOrientation(VERTICAL);
        FrameLayout body=new FrameLayout(editor);
        graph=new Graph(false);
        graph.setContentDescription("叠加曲线和直方图，点按加点，拖动调整输入和输出");
        body.addView(graph,new FrameLayout.LayoutParams(-1,-1));
        tools=new LinearLayout(editor);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setPadding(px(12),px(9),px(12),0);
        back=floating("撤销",()->travel(false));
        forward=floating("重做",()->travel(true));
        remove=floating("删除点",this::delete);
        coords=floating("",()->{});
        coords.setClickable(false);
        coords.setTextSize(12);
        tools.addView(back,dims(51,36));
        tools.addView(forward,dims(51,36));
        tools.addView(new View(editor),new LayoutParams(0,1,1));
        tools.addView(coords,dims(104,32));
        tools.addView(new View(editor),new LayoutParams(0,1,1));
        tools.addView(remove,dims(70,34));
        body.addView(tools,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));
        addView(body,new LayoutParams(-1,0,1));

        channels=new LinearLayout(editor);
        channels.setBackgroundColor(Editor.PAPER);
        channels.setPadding(px(12),0,px(12),0);
        for(int i=0;i<tabs.length;i++){
            int k=i;
            Channel ch=new Channel(i);
            ch.setOnClickListener(v->choose(k));
            tabs[i]=ch;
            channels.addView(ch,new LayoutParams(0,-1,1));
        }
        addView(channels,dims(-1,65));
        LinearLayout bar=new LinearLayout(activity);
        bar.setBackgroundColor(Editor.PAPER);
        for(int i=0;i<5;i++){
            int k=i;
            Symbol btn=new Symbol(k,new String[]{"取消曲线调整","重置曲线","轻点隐藏曲线，按住查看原图","曲线预设","应用曲线"}[i]);
            btn.setOnClickListener(v->{
                if(k==0)activity.closeCurves(false);
                else if(k==1)resetMenu();
                else if(k==2) {
                    if(comparing)return;
                    hidden=!hidden;
                    visibility();
                }
                else if(k==3)presets();
                else activity.closeCurves(true);
            });
            bar.addView(btn,new LayoutParams(0,-1,1));
        }
        eye=(Symbol)bar.getChildAt(2);
        eye.setOnLongClickListener(v->{
            comparing=true;
            activity.compareCurves(true);
            visibility();
            return true;
        });
        eye.setOnTouchListener((v,e)->{
            if(comparing&&(e.getActionMasked()==MotionEvent.ACTION_UP || e.getActionMasked()==MotionEvent.ACTION_CANCEL)){
                comparing=false;
                activity.compareCurves(false);
                visibility();
            }
            return false;
        });
        addView(bar,dims(-1,BAR_HEIGHT-65));
        refresh();
    }
    private void visibility(){
        boolean show=!hidden&&!comparing;
        graph.setVisibility(show?VISIBLE:INVISIBLE);
        tools.setVisibility(show?VISIBLE:INVISIBLE);
        eye.invalidate();
    }

    private final class Channel extends View {
        final int id;
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Channel(int i){
            super(activity);
            id=i;
            setContentDescription(LABELS[id]+"通道");
            setClickable(true);
            p.setTextAlign(Paint.Align.CENTER);
        }
        @Override public void onDraw(Canvas c) {
            float x=getWidth()*.5f,y=24*d;
            boolean selected=channel==id;
            int color=id==0?0xffe6e9ef:id==4?0xff979da5:Curves.COLORS[id];
            p.setColor(color);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(x,y,11*d,p);
            if(selected){
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.7f*d);
                p.setColor(Editor.ACCENT);
                c.drawCircle(x,y,14.4f*d,p);
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(selected?Editor.ACCENT:Editor.SOFT);
            p.setTextSize(11.7f*d);
            p.setFakeBoldText(selected);
            c.drawText(LABELS[id],x,54*d,p);
            if(recipe.curves.edited(id)){
                p.setColor(Editor.ACCENT);
                c.drawCircle(x+19*d,y-11*d,2.1f*d,p);
            }
        }
    }
    private final class Symbol extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int kind;
        Symbol(int k,String description){
            super(activity);kind=k;
            setContentDescription(description);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeCap(Paint.Cap.ROUND);
        }
        @Override public void onDraw(Canvas c) {
            float s=d*1.04f;
            c.translate(getWidth()*.5f-12*s,getHeight()*.5f-12*s);
            c.scale(s,s);
            p.setColor(kind==4 || (kind==2&&!hidden&&!comparing)?Editor.ACCENT:Editor.TEXT);
            p.setAlpha(isPressed()?145:255);
            p.setStrokeWidth(1.8f);
            switch(kind) {
                case 0:
                    c.drawLines(new float[]{5,5,19,19,5,19,19,5},p);
                    break;
                case 1:
                    c.drawArc(4,4,21,21,201,304,false,p);
                    c.drawLines(new float[]{3,3,3,9,3,9,9,9},p);
                    break;
                case 2:
                    Path eyePath=new Path();
                    eyePath.moveTo(2,12);
                    eyePath.cubicTo(7,3,17,3,22,12);
                    eyePath.cubicTo(17,21,7,21,2,12);
                    c.drawPath(eyePath,p);
                    c.drawCircle(12,12,3.2f,p);
                    if(hidden||comparing)c.drawLine(4,4,20,20,p);
                    break;
                case 3:
                    c.save();
                    c.rotate(-26,12,20);
                    c.drawRoundRect(9,4,16,20,1.4f,1.4f,p);
                    c.restore();
                    c.drawRoundRect(9,3,16,21,1.4f,1.4f,p);
                    c.drawLine(10,9,15,9,p);
                    c.drawLine(10,14,15,14,p);
                    c.save();
                    c.rotate(26,12,20);
                    c.drawRoundRect(9,4,16,20,1.4f,1.4f,p);
                    c.restore();
                    break;
                case 4:
                    c.drawLines(new float[]{3,12,9,18,9,18,21,5},p);
                    break;
            }
        }
    }
    void histogram(int[][] values){bins=values;graph.invalidate();}
    private int[] points(){return recipe.curves.points(channel);}
    private void choose(int k){
        hidden=false;visibility();
        channel=k;
        activity.curveChannel=k;
        selected=-1;
        refresh();
    }
    private void refresh(){
        graph.table=null;
        for(Channel ch:tabs)ch.invalidate();
        back.setVisibility(history.isEmpty()?INVISIBLE:VISIBLE);
        forward.setVisibility(future.isEmpty()?INVISIBLE:VISIBLE);
        sync();
    }
    private void sync(){
        int[] p=points();
        if(selected>=0 && selected<p.length && graph.before!=null){
            coords.setText(p[selected]+"  →  "+p[selected+1]);
            coords.setVisibility(VISIBLE);
        } else coords.setVisibility(INVISIBLE);
        remove.setVisibility(selected>0 && selected<p.length-2?VISIBLE:INVISIBLE);
        graph.invalidate();
    }
    private void push(Edit edit){
        if(history.size()>=40)history.removeFirst();
        history.addLast(edit);
        future.clear();
    }
    private void finishEdit(){
        refresh();
        hidden=false;visibility();
        activity.curveUpdate(recipe,false);
    }
    private void travel(boolean redo){
        ArrayDeque<Edit> from=redo?future:history;
        ArrayDeque<Edit> to=redo?history:future;
        if(from.isEmpty())return;
        Edit edit=from.removeLast();
        to.addLast(new Edit(edit.channel,recipe.curves));
        recipe.curves=edit.saved;
        choose(edit.channel);
        finishEdit();
    }
    private void delete(){
        int[] p=points();
        if(selected<=0||selected>=p.length-2)return;
        push(new Edit(channel,recipe.curves));
        int[] next=new int[p.length-2];
        System.arraycopy(p,0,next,0,selected);
        System.arraycopy(p,selected+2,next,selected,p.length-selected-2);
        recipe.curves.set(channel,next);
        selected=-1;
        finishEdit();
    }
    private void replace(int[] preset) {
        if(Arrays.equals(points(),preset))return;
        push(new Edit(channel,recipe.curves));
        recipe.curves.set(channel,preset);
        selected=-1;
        finishEdit();
    }
    private void resetMenu(){
        String[] choices={"重置当前通道 · "+Curves.NAMES[channel],"重置所有曲线"};
        new AlertDialog.Builder(activity).setItems(choices,(dialog,k)->{
            if(k==0)replace(Curves.LINE);
            else {
                if(!recipe.curves.edited())return;
                push(new Edit(channel,recipe.curves));
                recipe.curves=new Curves();
                selected=-1;
                finishEdit();
            }
        }).setNegativeButton("取消",null).show();
    }
    private void presets(){
        hidden=false;visibility();
        GridLayout grid=new GridLayout(activity);
        grid.setColumnCount(3);
        grid.setPadding(px(12),px(10),px(12),px(6));
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("曲线预设  ·  "+Curves.NAMES[channel])
                .setView(grid).setNegativeButton("取消",null).create();
        int side=Math.max(38,Math.min(94,Math.min(Math.round(getWidth()/d/4),
                Math.round(getResources().getDisplayMetrics().heightPixels/d/4)-42)));
        for(int i=0;i<SHAPES.length;i++){
            int k=i;
            LinearLayout tile=new LinearLayout(activity);
            tile.setOrientation(VERTICAL);
            tile.setGravity(Gravity.CENTER);
            Graph thumb=new Graph(true);
            thumb.preset=SHAPES[i];
            tile.addView(thumb,dims(side,side));
            tile.addView(button(STYLES[i],Editor.TEXT,()->{replace(SHAPES[k]);dialog.dismiss();}),dims(-1,24));
            tile.setOnClickListener(v->{replace(SHAPES[k]);dialog.dismiss();});
            GridLayout.LayoutParams lp=new GridLayout.LayoutParams();
            lp.width=0;lp.height=px(side+28);
            lp.columnSpec=GridLayout.spec(GridLayout.UNDEFINED,1f);
            grid.addView(tile,lp);
        }
        dialog.show();
    }

    private final class Graph extends View {
        private final boolean mini;
        private final RectF rect=new RectF();
        private final Paint brush=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path=new Path();
        private int[] preset;
        private float[] table;
        private Edit before;
        private int pointer=-1;
        private float startX,startY;
        private boolean moved;
        private long nextPreview;
        Graph(boolean thumb){super(activity);mini=thumb;}
        private float x(int value){return rect.left+rect.width()*value/255f;}
        private float y(float value){return rect.bottom-rect.height()*value/255f;}
        private int input(float x){return Imaging.limit(Math.round((x-rect.left)*255/rect.width()));}
        private int output(float y){return Imaging.limit(Math.round((rect.bottom-y)*255/rect.height()));}
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
            float inset=mini?5*d:16*d;
            float size=Math.max(1,Math.min(w,h)-2*inset);
            float left=(w-size)/2,top=mini?(h-size)/2:h-inset-size;
            rect.set(left,top,left+size,top+size);
        }
        private void curveLine(Canvas c,float[] values,int tint,float width,boolean shadow) {
            path.rewind();
            path.moveTo(x(0),y(values[0]));
            for(int i=1;i<=255;i++)path.lineTo(x(i),y(values[i]));
            brush.setStyle(Paint.Style.STROKE);
            brush.setStrokeJoin(Paint.Join.ROUND);
            if(shadow) {
                brush.setColor(0x70000000);
                brush.setStrokeWidth(width+1.15f*d);
                c.drawPath(path,brush);
            }
            brush.setColor(tint);
            brush.setStrokeWidth(width);
            c.drawPath(path,brush);
        }
        @Override protected void onDraw(Canvas c) {
            int color=Curves.COLORS[channel];
            brush.setStyle(Paint.Style.FILL);
            if(mini){
                brush.setColor(0xff242832);
                c.drawRect(rect,brush);
            }
            if(bins!=null) {
                int[] hist=bins[channel];
                double max=1;
                for(int count:hist)max=Math.max(max,Math.sqrt(count));
                path.rewind();
                path.moveTo(rect.left,rect.bottom);
                for(int i=0;i<256;i++){
                    float y=rect.bottom-(float)(.92*rect.height()*Math.sqrt(hist[i])/max);
                    path.lineTo(x(i),y);
                }
                path.lineTo(rect.right,rect.bottom);
                path.close();
                brush.setColor(color);
                brush.setAlpha(mini?60:channel==0?49:66);
                c.drawPath(path,brush);
            }
            brush.setStyle(Paint.Style.STROKE);
            brush.setStrokeWidth(.65f*d);
            brush.setColor(0x72eff2f8);
            c.drawRect(rect,brush);
            for(int i=1;i<4;i++){
                float xx=rect.left+rect.width()*i/4f,yy=rect.top+rect.height()*i/4f;
                c.drawLine(xx,rect.top,xx,rect.bottom,brush);
                c.drawLine(rect.left,yy,rect.right,yy,brush);
            }
            brush.setColor(0x74c2c7d2);
            c.drawLine(rect.left,rect.bottom,rect.right,rect.top,brush);
            if(!mini) {
                for(int i=0;i<tabs.length;i++){
                    if(i==channel||!recipe.curves.edited(i))continue;
                    int tint=Curves.COLORS[i]&0xffffff;
                    curveLine(c,Curves.samples(recipe.curves.points(i)),0x78000000|tint,1.1f*d,false);
                }
            }
            int[] p=mini?preset:points();
            if(table==null)table=Curves.samples(p);
            curveLine(c,table,color,d*(mini?1.3f:1.9f),!mini);
            if(!mini && selected>=0 && before!=null) {
                float xx=x(p[selected]),yy=y(p[selected+1]);
                brush.setColor(color);brush.setAlpha(110);
                brush.setStrokeWidth(.75f*d);
                c.drawLine(xx,rect.top,xx,rect.bottom,brush);
                c.drawLine(rect.left,yy,rect.right,yy,brush);
            }
            for(int i=0;i<p.length;i+=2){
                float xx=x(p[i]),yy=y(p[i+1]);
                boolean active=!mini&&i==selected;
                brush.setColor(active?0xff468cf7:Color.WHITE);
                brush.setStyle(Paint.Style.FILL);
                float r=d*(mini?2.3f:active?6.7f:5.7f);
                c.drawCircle(xx,yy,r,brush);
                brush.setStyle(Paint.Style.STROKE);
                brush.setStrokeWidth(d*(mini?1:1.55f));
                brush.setColor(active?Color.WHITE:0xff23242b);
                c.drawCircle(xx,yy,r,brush);
            }
        }
        private void update(){
            table=null;
            sync();
            // Let the last quick preview finish between input samples; release always renders full size.
            long now=android.os.SystemClock.uptimeMillis();
            if(now>=nextPreview) {
                activity.curveUpdate(recipe,true);
                nextPreview=now+36;
            }
        }
        private int nearest(float px,float py){
            int[] xy=points();
            int hit=-1;
            double radius=19*d;
            for(int i=0;i<xy.length;i+=2) {
                double dist=Math.hypot(px-x(xy[i]),py-y(xy[i+1]));
                if(dist<radius){hit=i;radius=dist;}
            }
            return hit;
        }
        private void begin(float px,float py) {
            startX=px;startY=py;
            moved=false;
            nextPreview=0;
            before=new Edit(channel,recipe.curves);
            selected=nearest(px,py);
            if(selected!=-1){sync();return;}
            int[] xy=points();
            int u=input(px),v=output(py),at=0;
            while(at<xy.length && xy[at]<u)at+=2;
            if(at==0 || at==xy.length || xy[at]==u || xy.length>=64){
                selected=at==xy.length?at-2:at;
                sync();
                return;
            }
            int[] next=new int[xy.length+2];
            System.arraycopy(xy,0,next,0,at);
            next[at]=u;next[at+1]=v;
            System.arraycopy(xy,at,next,at+2,xy.length-at);
            recipe.curves.set(channel,next);
            selected=at;
            update();
        }
        private void drag(float px,float py) {
            if(selected<0)return;
            if(!moved&&Math.hypot(px-startX,py-startY)<2*d)return;
            moved=true;
            int[] xy=points();
            int min=selected==0?0:xy[selected-2]+1;
            int max=selected==xy.length-2?255:xy[selected+2]-1;
            int u=Math.max(min,Math.min(max,input(px))),v=output(py);
            if(xy[selected]==u&&xy[selected+1]==v)return;
            xy[selected]=u;xy[selected+1]=v;
            update();
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            if(mini||activity.current()!=recipe)return false;
            int a=e.getActionMasked();
            if(a==MotionEvent.ACTION_DOWN && (hidden||comparing))return false;
            if(a==MotionEvent.ACTION_DOWN){
                float x=e.getX(),y=e.getY();
                if(!rect.contains(x,y)&&nearest(x,y)<0)return false;
                getParent().requestDisallowInterceptTouchEvent(true);
                pointer=e.getPointerId(0);
                begin(x,y);
                return true;
            }
            int i=e.findPointerIndex(pointer);
            if(i<0||before==null)return true;
            if(a==MotionEvent.ACTION_MOVE)drag(e.getX(i),e.getY(i));
            if(a==MotionEvent.ACTION_CANCEL||a==MotionEvent.ACTION_UP||
                    (a==MotionEvent.ACTION_POINTER_UP&&e.getActionIndex()==i)){
                if(a!=MotionEvent.ACTION_CANCEL)drag(e.getX(i),e.getY(i));
                else {
                    recipe.curves=before.saved;
                    selected=-1;
                }
                if(!Arrays.equals(before.saved.points(channel),points()))push(before);
                before=null;pointer=-1;
                getParent().requestDisallowInterceptTouchEvent(false);
                finishEdit();
            }
            return true;
        }
    }
}

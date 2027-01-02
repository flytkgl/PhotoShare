package app.photoshare;

import android.app.AlertDialog;
import android.graphics.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Image watermark strip, swatches, position grid and label import. */
final class WatermarkPanel {
    private final Editor e;
    private final Map<String,Bitmap> markSamples=new HashMap<>();
    private final Set<String> sampleLoading=new HashSet<>(),sampleFailed=new HashSet<>();

    WatermarkPanel(Editor editor){e=editor;}

    String watermarkName(Recipe p){
        if(ExifWatermark.is(p.logo))return "拍摄参数";
        return p.logo.isEmpty()?"未启用":e.watermarks.name(p.logo);
    }

    void restoreLogo(Recipe p){
        if(!p.mark||p.logo.isEmpty()||ExifWatermark.is(p.logo)||e.logos.containsKey(p.logo))return;
        String key=p.logo;
        e.logos.put(key,null);
        e.small.execute(()->{
            try {
                Bitmap logo=e.watermarks.load(key);
                e.ui.post(()->{if(!e.leaving){e.logos.put(key,logo);e.preview.invalidate();}});
            }catch(Exception|OutOfMemoryError ex){e.ui.post(()->{if(!e.leaving){e.logos.remove(key);e.toast("水印图片无法读取，请重新选择");}});}
        });
    }

    void markStrip(LinearLayout line,HorizontalScrollView bar,Recipe p,int height){
        int side=Math.min(53,Math.round(height/e.d)-24);
        LinearLayout add=e.col();
        add.setGravity(Gravity.CENTER);
        View plus=new Glyph(e,6,Editor.ACCENT);
        plus.setPadding(e.dp(12),e.dp(10),e.dp(12),e.dp(10));
        plus.setBackground(e.shape(Editor.FADED,9,0xff40675c));
        add.addView(plus,e.lp(56,side));
        e.space(add,3);
        add.addView(e.label("导入水印",11,Editor.ACCENT,true),e.lp(-1,15));
        e.action(add,"导入图片水印",()->e.pick(Editor.LOGO));
        line.addView(add,e.lp(64,-1));e.gap(line,5);
        markCard(line,bar,p,side,null,"无",false);
        exifCard(line,bar,p,side);
        Map<String,String> entries=new LinkedHashMap<>(e.watermarks.entries());
        if(p.mark && !p.logo.isEmpty() && !entries.containsKey(p.logo))
            entries.put(p.logo,watermarkName(p));
        for(Map.Entry<String,String> entry:entries.entrySet())
            markCard(line,bar,p,side,entry.getKey(),entry.getValue(),e.watermarks.imported(entry.getKey()));
        positionCard(line,p,side);
    }

    private void markCard(LinearLayout line,HorizontalScrollView bar,Recipe p,int side,String key,String name,boolean removable){
        boolean selected=key==null?!p.mark:p.mark&&key.equals(p.logo);
        LinearLayout item=e.col();
        item.setGravity(Gravity.CENTER);
        ImageView tile=new ImageView(e);
        tile.setBackground(e.shape(Editor.LINE,9,0));
        tile.setForeground(e.shape(0,9,selected?Editor.ACCENT:0));
        tile.setScaleType(ImageView.ScaleType.CENTER_CROP);
        tile.setClipToOutline(true);
        item.addView(tile,e.lp(56,side));
        e.space(item,3);
        TextView caption=e.label(name,11,selected?Editor.ACCENT:Editor.SOFT,true);
        caption.setEllipsize(android.text.TextUtils.TruncateAt.END);
        item.addView(caption,e.lp(-1,15));
        e.action(item,key==null?"不使用水印":"水印 "+name,()->{
            if(key==null){if(p.mark){p.mark=false;e.panel();e.changed();}}
            else chooseMark(p,key);
        });
        if(removable){
            item.setOnLongClickListener(v->{
                new AlertDialog.Builder(e).setTitle("从水印栏移除「"+name+"」？")
                    .setMessage("本机会保留已修照片使用的水印图片。重新导入同一文件可恢复显示。")
                    .setNegativeButton("取消",null)
                    .setPositiveButton("移除",(dialog,k)->{e.watermarks.hide(key);e.panel();}).show();
                return true;
            });
        }
        line.addView(item,e.lp(key==null?61:76,-1));e.gap(line,4);
        if(selected)e.center(bar,item);
        if(key==null){tile.setImageBitmap(markNoneImage(side));return;}
        Bitmap sample=markSamples.get(key);
        if(sample==null){loadMarkSample(key);return;}
        tile.setImageBitmap(markSwatch(sample,side));
    }

    // Cards preview the mark itself, never the photo being edited.
    private Bitmap markSwatch(Bitmap mark,int side){
        int w=Math.max(1,e.dp(56)),h=Math.max(1,e.dp(side));
        Bitmap out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(out);
        // A light mark needs a dark plate and vice versa; pick from the mark's own opaque pixels.
        c.drawColor(markTone(mark)<136?0xffcfd4db:0xff3d434d);
        float pad=Math.max(e.dp(4),Math.min(w,h)*.1f);
        float fit=Math.min((w-2*pad)/mark.getWidth(),(h-2*pad)/mark.getHeight());
        float mw=mark.getWidth()*fit,mh=mark.getHeight()*fit;
        float left=(w-mw)/2f,top=(h-mh)/2f;
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        c.drawBitmap(mark,null,new RectF(left,top,left+mw,top+mh),paint);
        return out;
    }

    private Bitmap markNoneImage(int side){
        int w=Math.max(1,e.dp(56)),h=Math.max(1,e.dp(side));
        Bitmap out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(out);
        c.drawColor(Editor.LINE);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(Math.max(e.dp(1.4f),Math.min(w,h)*.05f));
        paint.setColor(Editor.SOFT);
        float size=Math.min(w,h)*.40f,cx=w/2f,cy=h/2f;
        c.drawRoundRect(cx-size/2,cy-size/2,cx+size/2,cy+size/2,size*.28f,size*.28f,paint);
        c.drawLine(cx-size*.82f,cy+size*.82f,cx+size*.82f,cy-size*.82f,paint);
        return out;
    }

    private static int markTone(Bitmap mark){
        // Opaque core pixels describe the mark's colour; soft shadow or halo pixels are ignored first.
        int[] floors={240,180,0};
        for(int floor:floors){
            long total=0;int weight=0;
            int stepX=Math.max(1,mark.getWidth()/32),stepY=Math.max(1,mark.getHeight()/32);
            for(int y=0;y<mark.getHeight();y+=stepY){
                for(int x=0;x<mark.getWidth();x+=stepX){
                    int argb=mark.getPixel(x,y);
                    int alpha=argb>>>24;
                    if(alpha<floor)continue;
                    int r=(argb>>16)&255,g=(argb>>8)&255,b=argb&255;
                    total+=(long)((r*54+g*183+b*19)>>8)*alpha;
                    weight+=alpha;
                }
            }
            if(weight>0)return (int)(total/weight);
        }
        return 255;
    }

    private void loadMarkSample(String key){
        if(key==null || markSamples.containsKey(key) || sampleFailed.contains(key) || !sampleLoading.add(key))return;
        e.small.execute(()->{
            Bitmap result=null;
            try{result=e.watermarks.load(key,512,512L*512);}
            catch(Exception|OutOfMemoryError ignored){}
            Bitmap loaded=result;
            e.ui.post(()->{
                sampleLoading.remove(key);
                if(loaded==null){
                    sampleFailed.add(key);
                } else if(e.leaving){
                    loaded.recycle();return;
                } else markSamples.put(key,loaded);
                if(!e.leaving && e.tab==Editor.MARK && e.panelOpen && !e.session.empty())e.panel();
            });
        });
    }

    private void chooseMark(Recipe p,String key){
        if(p==e.current() && p.mark && p.logo.equals(key))return;
        p.logo=key;p.mark=true;
        if(ExifWatermark.is(key) && p.exif==0)p.exif=ExifWatermark.DEFAULT;
        restoreLogo(p);
        e.panel();e.changed();
    }

    /** Capture-parameter card: tap to enable, long-press to pick which EXIF fields to show. */
    private void exifCard(LinearLayout line,HorizontalScrollView bar,Recipe p,int side){
        boolean selected=p.mark&&ExifWatermark.is(p.logo);
        LinearLayout item=e.col();
        item.setGravity(Gravity.CENTER);
        TextView tile=new TextView(e);
        tile.setGravity(Gravity.CENTER);
        tile.setBackground(e.shape(Editor.LINE,9,0));
        tile.setForeground(e.shape(0,9,selected?Editor.ACCENT:0));
        tile.setText("EXIF");
        tile.setTextSize(11);
        tile.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tile.setTextColor(selected?Editor.ACCENT:Editor.SOFT);
        item.addView(tile,e.lp(56,side));
        e.space(item,3);
        TextView caption=e.label("拍摄参数",11,selected?Editor.ACCENT:Editor.SOFT,true);
        item.addView(caption,e.lp(-1,15));
        e.action(item,"拍摄参数水印",()->{
            if(selected)return;
            chooseMark(p,ExifWatermark.KEY);
            e.toast("已启用拍摄参数水印，长按卡片可修改字段");
        });
        item.setOnLongClickListener(v->{chooseFields(p,selected);return true;});
        line.addView(item,e.lp(61,-1));e.gap(line,4);
        if(selected)e.center(bar,item);
    }

    private void chooseFields(Recipe p,boolean enabled){
        int[] bits={ExifWatermark.CAMERA,ExifWatermark.LENS,ExifWatermark.FOCAL,
                ExifWatermark.APERTURE,ExifWatermark.SHUTTER,ExifWatermark.ISO,ExifWatermark.DATE};
        boolean[] on=new boolean[bits.length];
        for(int i=0;i<bits.length;i++)on[i]=(p.exif&bits[i])!=0;
        new AlertDialog.Builder(e).setTitle("拍摄参数水印字段")
                .setMultiChoiceItems(ExifWatermark.FIELD_NAMES,on,(dialog,i,value)->on[i]=value)
                .setNegativeButton("取消",null)
                .setPositiveButton("确定",(dialog,k)->{
                    int mask=0;
                    for(int i=0;i<bits.length;i++)if(on[i])mask|=bits[i];
                    if(mask==0){e.toast("至少保留一个字段");return;}
                    p.exif=mask;
                    if(enabled || p.mark&&ExifWatermark.is(p.logo)){
                        e.panel();e.changed();
                    } else e.toast("已保存字段选择");
                }).show();
    }

    private void positionCard(LinearLayout line,Recipe p,int side){
        LinearLayout item=e.col();
        item.setGravity(Gravity.CENTER);
        FrameLayout tile=new FrameLayout(e);
        tile.setBackground(e.shape(Editor.LINE,9,0));
        tile.setClipToOutline(true);
        LinearLayout grid=e.col();
        grid.setGravity(Gravity.CENTER);
        int activeX=Math.round(p.wx*2),activeY=Math.round(p.wy*2);
        for(int gy=0;gy<3;gy++){
            LinearLayout r=e.row();
            r.setGravity(Gravity.CENTER);
            for(int gx=0;gx<3;gx++){
                View dot=new View(e);
                boolean on=gx==activeX&&gy==activeY;
                dot.setBackground(e.shape(on?Editor.ACCENT:0x77ffffff,on?2.5f:1.5f,0));
                LinearLayout.LayoutParams dotLp=e.lp(on?6:4,on?6:4);
                dotLp.setMargins(e.dp(2),e.dp(2),e.dp(2),e.dp(2));
                r.addView(dot,dotLp);
            }
            grid.addView(r);
        }
        tile.addView(grid,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        item.addView(tile,e.lp(56,side));
        e.space(item,3);
        item.addView(e.label("位置",11,Editor.SOFT,true),e.lp(-1,15));
        e.action(item,"调整水印位置",()->{
            if(!p.mark || p.logo.isEmpty()){e.toast("请先选择水印");return;}
            position(p);
        });
        line.addView(item,e.lp(61,-1));e.gap(line,4);
    }

    void markMoved(){
        e.changed();
        if(e.tab==Editor.MARK && e.panelOpen)e.panel();
    }

    private void position(Recipe p) {
        String[] names={"左上","顶部居中","右上","左侧居中","正中","右侧居中","左下","底部居中","右下"};
        new AlertDialog.Builder(e).setTitle("水印位置").setItems(names,(dialog,k)->{
            p.wx=(k%3)*.5f; p.wy=(k/3)*.5f;
            e.panel();e.changed();
        }).show();
    }

    /** Imports a picked image while the current photo is still the same shot. */
    void importImage(Uri uri){
        Shot target=e.session.currentShot();
        if(e.progress!=null)e.progress.dismiss();
        e.progress=new AlertDialog.Builder(e).setMessage("正在导入水印…").setCancelable(false).show();
        e.small.execute(()->{
            Bitmap bm=null;
            try {
                String key=e.watermarks.importImage(uri);
                bm=e.watermarks.load(key);
                Bitmap ready=bm;
                e.ui.post(()->{
                    if(e.leaving)return;
                    e.progress.dismiss();
                    if(e.current()!=target.settings){ready.recycle();return;}
                    e.logos.put(key,ready);
                    Recipe p=e.current();
                    p.logo=key;p.mark=true;
                    e.panel();e.changed();
                    e.toast("已导入水印「"+e.watermarks.name(key)+"」");
                });
            }catch(Exception|OutOfMemoryError ex){
                if(bm!=null)bm.recycle();
                String message=ex instanceof java.io.IOException?ex.getMessage():null;
                e.ui.post(()->{
                    if(e.leaving)return;
                    e.progress.dismiss();
                    e.toast(message==null?"水印图片读取失败":message);
                });
            }
        });
    }
}

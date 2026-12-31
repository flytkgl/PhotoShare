package app.photoshare;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.util.Map;

/** Filter strip: looks, imported .cube LUTs and their captions. */
final class FilterPanel {
    private final Editor e;

    FilterPanel(Editor editor){e=editor;}

    String filterName(Recipe p){
        return p.lut.isEmpty()?Recipe.LOOKS[p.look]:e.imaging.luts.name(p.lut);
    }

    void chooseFilter(Recipe p,int look,String lut){
        if(p!=e.current())return;
        if(p.look==look && p.lut.equals(lut) && p.strength>0)return;
        if(!lut.isEmpty() || look==6)p.strength=100;
        else if(!p.lut.isEmpty() || p.look==6 || p.strength==0)p.strength=75;
        p.lut=lut;
        p.look=look;
        e.panel();e.renderer.render(false);e.changed();
    }

    void filterStrip(LinearLayout line,HorizontalScrollView bar,Recipe p,int height){
        int side=Math.min(53,Math.round(height/e.d)-24);
        LinearLayout add=e.col();
        add.setGravity(Gravity.CENTER);
        View plus=new Glyph(e,6,Editor.ACCENT);
        plus.setPadding(e.dp(12),e.dp(10),e.dp(12),e.dp(10));
        plus.setBackground(e.shape(Editor.FADED,9,0xff40675c));
        add.addView(plus,e.lp(56,side));
        e.space(add,3);
        add.addView(e.label("导入 LUT",11,Editor.ACCENT,true),e.lp(-1,15));
        e.action(add,"导入 .cube 滤镜",()->e.pick(Editor.IMPORT_LUT));
        line.addView(add,e.lp(64,-1));e.gap(line,5);
        filterCard(line,bar,p,side,0,"",Recipe.LOOKS[0]);
        for(Map.Entry<String,String> entry:e.imaging.luts.entries().entrySet())
            filterCard(line,bar,p,side,0,entry.getKey(),entry.getValue());
        for(int i=1;i<Recipe.LOOKS.length;i++)filterCard(line,bar,p,side,i,"",Recipe.LOOKS[i]);
    }

    private void filterCard(LinearLayout line,HorizontalScrollView bar,Recipe p,int side,int look,String key,String name){
        boolean selected=p.look==look && key.equals(p.lut);
        LinearLayout item=e.col();
        item.setGravity(Gravity.CENTER);
        ImageView tile=new ImageView(e);
        tile.setBackground(e.shape(Editor.LINE,9,0));
        tile.setForeground(e.shape(0,9,selected?Editor.ACCENT:0));
        tile.setScaleType(ImageView.ScaleType.CENTER_CROP);
        tile.setClipToOutline(true);
        int inset=e.dp(2);
        tile.setPadding(inset,inset,inset,inset);
        item.addView(tile,e.lp(56,side));
        e.space(item,3);
        TextView caption=e.label(name,11,selected?Editor.ACCENT:Editor.SOFT,true);
        caption.setEllipsize(android.text.TextUtils.TruncateAt.END);
        caption.setSingleLine();
        item.addView(caption,e.lp(-1,15));
        e.action(item,"滤镜 "+name,()->chooseFilter(p,look,key));
        if(key.isEmpty()){
            java.util.List<Bitmap> looks=e.renderer.looks();
            if(look<looks.size())tile.setImageBitmap(looks.get(look));
        }else{
            Bitmap thumb=e.session.currentShot().thumb;
            if(thumb!=null){
                Recipe style=new Recipe();
                style.lut=key;
                style.strength=100;
                e.renderer.renderTile(tile,style,thumb);
            }
            item.setOnLongClickListener(v->{
                new AlertDialog.Builder(e).setTitle("从滤镜栏移除「"+name+"」？")
                    .setMessage("本机会保留预设和已修照片使用的 LUT。重新导入同一文件可恢复显示。")
                    .setNegativeButton("取消",null)
                    .setPositiveButton("移除",(dialog,k)->{e.imaging.luts.hide(key);e.panel();}).show();
                return true;
            });
        }
        line.addView(item,e.lp(key.isEmpty()?61:78,-1));e.gap(line,4);
        if(selected && (look!=0 || !key.isEmpty()))e.center(bar,item);
    }

    void importLut(Uri uri){
        if(e.busy)return;
        e.progress=new AlertDialog.Builder(e).setMessage("正在读取并校验 LUT…")
                .setCancelable(false).show();
        Shot target=e.session.empty()?null:e.session.currentShot();
        e.small.execute(()->{
            try{
                String key=e.imaging.luts.importCube(uri);
                e.ui.post(()->{
                    if(e.leaving)return;
                    e.progress.dismiss();
                    if(e.current()!=null && e.session.currentShot()==target && e.filtering() && !e.busy)chooseFilter(e.current(),0,key);
                    else if(e.filtering() && e.current()!=null)e.panel();
                    e.toast("已导入滤镜「"+e.imaging.luts.name(key)+"」");
                });
            }catch(Exception|OutOfMemoryError failure){
                String message=failure instanceof java.io.IOException?failure.getMessage():null;
                e.ui.post(()->{
                    if(e.leaving)return;
                    e.progress.dismiss();
                    e.toast(message==null?"导入失败，请检查文件权限和剩余空间":message);
                });
            }
        });
    }
}

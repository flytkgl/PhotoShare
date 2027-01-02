package app.photoshare;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.view.*;
import android.widget.*;
import java.util.Map;

/** Preset strip: built-in looks, saved presets and saving the current style. */
final class PresetPanel {
    private final Editor e;
    private ColorPresets library;

    PresetPanel(Editor editor){e=editor;}

    void presetStrip(){
        if(library==null)library=new ColorPresets(e);
        HorizontalScrollView scroll=e.scroll();
        LinearLayout line=e.row();
        line.setPadding(e.dp(12),0,e.dp(12),0);
        scroll.addView(line);
        e.controls.addView(scroll,e.lp(-1,-1));
        LinearLayout save=e.col();
        save.setGravity(Gravity.CENTER);
        View plus=new Glyph(e,6,Editor.ACCENT);
        plus.setBackground(e.shape(Editor.FADED,11,0xff40675c));
        plus.setPadding(e.dp(16),e.dp(16),e.dp(16),e.dp(16));
        save.addView(plus,e.lp(65,56));
        e.space(save,6);
        save.addView(e.label("保存预设",12,Editor.ACCENT,true),e.lp(-1,18));
        e.action(save,"保存当前调色或人像为预设",this::savePreset);
        line.addView(save,e.lp(79,-1));e.gap(line,6);
        presetCard(line,"原始",new Recipe(),false,scroll);
        for(Map.Entry<String,Recipe> entry:library.custom.entrySet())
            presetCard(line,entry.getKey(),entry.getValue(),true,scroll);
        for(Map.Entry<String,Recipe> entry:library.defaults.entrySet())
            presetCard(line,entry.getKey(),entry.getValue(),false,scroll);
    }

    private void presetCard(LinearLayout line,String name,Recipe style,boolean custom,HorizontalScrollView bar){
        LinearLayout item=e.col();
        item.setGravity(Gravity.CENTER);
        Recipe current=e.current();
        boolean selected=current.sameColor(style) && current.sameBeauty(style);
        ImageView tile=new ImageView(e);
        tile.setScaleType(ImageView.ScaleType.CENTER_CROP);
        tile.setBackground(e.shape(Editor.LINE,10,0));
        tile.setClipToOutline(true);
        tile.setForeground(e.shape(0,10,selected?Editor.ACCENT:0));
        tile.setPadding(e.dp(2),e.dp(2),e.dp(2),e.dp(2));
        item.addView(tile,e.lp(69,56));
        e.space(item,6);
        TextView title=e.label(name,12,selected?Editor.ACCENT:Editor.SOFT,true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        item.addView(title,e.lp(-1,18));
        e.action(item,"套用预设 "+name+(style.faceEdited()?"（含人像）":""),()->{
            Recipe p=e.current();
            if(p.sameColor(style) && p.sameBeauty(style))return;
            p.colorFrom(style);
            p.beautyFrom(style);
            if(style.faceEdited()&&e.session.currentShot().faces!=null&&e.faceList().isEmpty()
                    &&style.face[Recipe.WHITEN]==0&&style.face[Recipe.SMOOTH]==0)
                e.showNotice("未检测到正脸，五官调整已跳过");
            e.panel();e.renderer.render(false);e.changed();
        });
        if(custom) {
            item.setOnLongClickListener(v->{
                new AlertDialog.Builder(e).setTitle("删除预设「"+name+"」？")
                    .setMessage("已套用的照片保留当前效果。使用该预设的相册会关闭自动修图。")
                    .setNegativeButton("取消",null)
                    .setPositiveButton("删除",(dialog,k)->{library.remove(name);e.panel();}).show();
                return true;
            });
        }
        line.addView(item,e.lp(79,-1));e.gap(line,6);
        if(selected)e.center(bar,item);
        Bitmap thumb=e.session.currentShot().thumb;
        if(thumb==null)return;
        if(!style.colorChanged() && !style.faceEdited()){tile.setImageBitmap(thumb);return;}
        e.renderer.renderTile(tile,style,thumb);
    }

    private void savePreset(){
        Recipe current=e.current();
        if(current==null || (!current.colorChanged() && !current.faceEdited())){
            e.toast("先调整调色或人像，再保存预设");
            return;
        }
        Recipe style=new Recipe();
        style.colorFrom(current);
        style.beautyFrom(current);
        EditText input=new EditText(e);
        input.setHint("预设名称");
        input.setText("我的预设 "+(library.custom.size()+1));
        input.setSelectAllOnFocus(true);
        input.setSingleLine();
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});
        FrameLayout box=new FrameLayout(e);
        box.setPadding(e.dp(20),e.dp(6),e.dp(20),0);box.addView(input);
        AlertDialog dialog=new AlertDialog.Builder(e).setTitle("保存预设")
            .setMessage("保存调色、分色、分级、滤镜、曲线和人像。可在拍摄页选择此预设自动修图。")
            .setView(box).setPositiveButton("保存",null).setNegativeButton("取消",null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String name=input.getText().toString().trim();
            if(name.isEmpty()){input.setError("请填写名称");return;}
            if(name.equals("原始")||library.defaults.containsKey(name)){input.setError("请换个名称");return;}
            if(library.custom.containsKey(name)){
                new AlertDialog.Builder(e).setTitle("覆盖预设「"+name+"」？")
                    .setPositiveButton("覆盖",(a,b)->{publishPreset(name,style);dialog.dismiss();})
                    .setNegativeButton("取消",null).show();
            } else {
                publishPreset(name,style);
                dialog.dismiss();
            }
        });
    }

    private void publishPreset(String name,Recipe style){
        library.save(name,style);
        e.panel();
        e.toast("已保存到本机");
    }
}

package app.photoshare;

import android.app.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.BiConsumer;

import static app.photoshare.Editor.*;

final class BatchPicker extends Dialog {
    private final Editor editor;
    private final Shot reference;
    private final List<Shot> targets;
    private final ArrayList<Shot> visible=new ArrayList<>();
    private final Set<Shot> selected=new HashSet<>();
    private final StyleSelection fields;
    private final BiConsumer<List<Shot>,StyleSelection> apply;
    private final GridView grid;
    private final TextView stars,only,all,summary,confirm,empty,count;
    private final float density;
    private boolean selectedOnly;
    private int rating=-1;
    private PhotoRatings.Snapshot ratings;
    private static final String[] RATINGS={"全部星级","未评级","1 星","2 星","3 星","4 星","5 星"};

    BatchPicker(Editor owner,Shot source,List<Shot> photos,BiConsumer<List<Shot>,StyleSelection> apply){
        super(owner,android.R.style.Theme_Material_NoActionBar);
        editor=owner;
        density=owner.getResources().getDisplayMetrics().density;
        reference=source;
        targets=photos;
        this.apply=apply;
        fields=new StyleSelection(source.settings);
        LinearLayout page=column();
        page.setBackgroundColor(BG);
        page.setPadding(dp(12),0,dp(12),dp(10));
        Window window=getWindow();
        window.setStatusBarColor(BG);
        window.setNavigationBarColor(BG);
        page.setOnApplyWindowInsetsListener((v,insets)->{
            v.setPadding(dp(12)+insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),
                    dp(12)+insets.getSystemWindowInsetRight(),dp(10)+insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout top=row();
        top.addView(button("取消",TEXT,this::dismiss),dims(48,50));
        top.addView(text("套用到其他照片",16,TEXT),weight(50));
        all=button("全选当前结果",ACCENT,this::selectVisible);
        top.addView(all,dims(96,50));
        page.addView(top);
        LinearLayout ref=row();
        ref.setBackground(editor.shape(PAPER,12,LINE));
        ref.setPadding(dp(8),dp(8),dp(8),dp(8));
        ImageView image=new ImageView(owner);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        editor.bindBatchImage(reference,image);
        ref.addView(image,dims(52,52));
        LinearLayout info=column();
        info.setPadding(dp(12),0,0,0);
        TextView name=text("参考图   "+source.name,14,TEXT);
        name.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        info.addView(name,dims(-1,26));
        TextView tip=text("保留每张照片的构图和人脸选择",12,SOFT);
        tip.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        info.addView(tip,dims(-1,22));
        ref.addView(info,weight(52));
        page.addView(ref);
        LinearLayout filters=row();
        stars=button("全部星级 ▾",TEXT,this::chooseRating);
        stars.setEnabled(false);
        filters.addView(stars,dims(90,48));
        only=button("仅看已选",SOFT,()->{
            selectedOnly=!selectedOnly;
            refresh();
        });
        filters.addView(only,dims(82,48));
        count=text("",12,SOFT);
        count.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        filters.addView(count,weight(48));
        page.addView(filters);
        FrameLayout center=new FrameLayout(owner);
        grid=new GridView(owner);
        grid.setColumnWidth(dp(98));
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(4));
        grid.setVerticalSpacing(dp(4));
        grid.setAdapter(new Tiles());
        grid.setOnItemClickListener((parent,v,pos,id)->{
            Shot shot=visible.get(pos);
            if(!selected.remove(shot))selected.add(shot);
            if(selectedOnly)refresh();
            else {
                paintTile((FrameLayout)v,shot);
                update();
            }
        });
        grid.setOnItemLongClickListener((parent,view,pos,id)->{
            Shot shot=visible.get(pos);
            ImageView large=new ImageView(owner);
            large.setScaleType(ImageView.ScaleType.FIT_CENTER);
            editor.bindBatchImage(shot,large,1280);
            new AlertDialog.Builder(owner).setTitle(shot.name).setView(large)
                    .setNegativeButton("返回",null).show();
            return true;
        });
        center.addView(grid);
        empty=text("没有符合条件的照片",14,SOFT);
        center.addView(empty);
        page.addView(center,new LinearLayout.LayoutParams(-1,0,1));
        summary=button("",TEXT,this::chooseFields);
        page.addView(summary,dims(-1,52));
        confirm=button("",Color.BLACK,this::submit);
        confirm.setBackground(editor.shape(ACCENT,12,0));
        page.addView(confirm,dims(-1,48));
        setContentView(page);
        refresh();
    }
    private int dp(int v){return v<0?v:Math.round(v*density);}
    private LinearLayout.LayoutParams dims(int w,int h){return new LinearLayout.LayoutParams(dp(w),dp(h));}
    private LinearLayout.LayoutParams weight(int h){return new LinearLayout.LayoutParams(0,dp(h),1);}
    private LinearLayout row(){
        LinearLayout r=new LinearLayout(editor);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }
    private LinearLayout column(){
        LinearLayout c=row();
        c.setOrientation(LinearLayout.VERTICAL);
        return c;
    }
    private TextView text(String name,int size,int color){
        return editor.label(name,size,color,true);
    }
    private TextView button(String name,int color,Runnable run){
        TextView b=text(name,13,color);
        b.setOnClickListener(v->run.run());
        return b;
    }
    void showRatings(PhotoRatings.Snapshot snapshot){
        ratings=snapshot;
        stars.setEnabled(true);
        refresh();
    }
    private void chooseRating(){
        new AlertDialog.Builder(editor).setTitle("按星级筛选")
                .setSingleChoiceItems(RATINGS,rating+1,(dialog,pos)->{
                    rating=pos-1;
                    selectedOnly=false;
                    refresh();
                    dialog.dismiss();
                }).show();
    }
    private void refresh(){
        visible.clear();
        for(Shot shot:targets){
            if(selectedOnly?selected.contains(shot):rating<0 || ratings.stars(shot.photo)==rating)visible.add(shot);
        }
        ((BaseAdapter)grid.getAdapter()).notifyDataSetChanged();
        empty.setVisibility(visible.isEmpty()?View.VISIBLE:View.GONE);
        stars.setText(selectedOnly?"全部星级 ▾":RATINGS[rating+1]+" ▾");
        only.setText(selectedOnly?"返回筛选":"仅看已选");
        only.setTextColor(selectedOnly?ACCENT:SOFT);
        update();
    }
    private void selectVisible(){
        if(selected.containsAll(visible))selected.removeAll(visible);
        else selected.addAll(visible);
        refresh();
    }
    private void update(){
        int hidden=0;
        if(!selectedOnly && rating>=0)
            for(Shot shot:selected)if(ratings.stars(shot.photo)!=rating)hidden++;
        count.setText("已选 "+selected.size()+" 张"+(hidden==0?"":" · 筛选外 "+hidden+" 张"));
        all.setText(!visible.isEmpty()&&selected.containsAll(visible)?"取消当前全选":"全选当前结果");
        all.setEnabled(!visible.isEmpty());
        summary.setSingleLine(false);
        summary.setMaxLines(2);
        summary.setText("套用内容    "+fields.summary()+"   ›");
        summary.setContentDescription("选择套用内容，"+fields.summary());
        summary.setTextSize(fields.summary().length()>18?12:13);
        confirm.setText("套用到 "+selected.size()+" 张");
        confirm.setEnabled(!selected.isEmpty()&&!fields.empty());
        confirm.setAlpha(confirm.isEnabled()?1f:.38f);
    }
    private void submit(){
        if(fields.watermark && reference.settings.mark && !reference.settings.logo.isEmpty()
                && editor.logos.get(reference.settings.logo)==null){
            Toast.makeText(editor,"请先检查水印图片是否已加载",Toast.LENGTH_SHORT).show();
            return;
        }
        ArrayList<Shot> ordered=new ArrayList<>();
        for(Shot shot:targets)if(selected.contains(shot))ordered.add(shot);
        dismiss();
        apply.accept(ordered,fields);
    }
    @Override protected void onStart(){
        super.onStart();
        getWindow().setLayout(-1,-1);
    }
    private void paintTile(FrameLayout tile,Shot shot){
        boolean on=selected.contains(shot);
        tile.setForeground(editor.shape(0,6,on?ACCENT:0));
        FrameLayout badge=(FrameLayout)tile.getChildAt(1);
        badge.getChildAt(0).setVisibility(on?View.VISIBLE:View.INVISIBLE);
        badge.setBackground(editor.shape(on?ACCENT:0x77000000,12,on?ACCENT:TEXT));
        int score=ratings==null?0:ratings.stars(shot.photo);
        TextView ratingLabel=(TextView)tile.getChildAt(2);
        ratingLabel.setText(score>0?"★ "+score:"");
        ratingLabel.setVisibility(score>0?View.VISIBLE:View.GONE);
        tile.setContentDescription(shot.name+"，"+score+" 星，"+(on?"已选":"未选"));
    }
    private final class Tiles extends BaseAdapter {
        @Override public int getCount(){return visible.size();}
        @Override public Shot getItem(int pos){return visible.get(pos);}
        @Override public long getItemId(int pos){return pos;}
        @Override public View getView(int pos,View recycled,ViewGroup parent){
            FrameLayout tile=(FrameLayout)recycled;
            if(tile==null){
                tile=new FrameLayout(editor);
                tile.setBackground(editor.shape(PAPER,6,0));
                tile.setClipToOutline(true);
                ImageView image=new ImageView(editor);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                tile.addView(image,new FrameLayout.LayoutParams(-1,-1));
                FrameLayout.LayoutParams badge=new FrameLayout.LayoutParams(dp(23),dp(23),Gravity.END|Gravity.TOP);
                badge.setMargins(0,dp(6),dp(6),0);
                FrameLayout circle=new FrameLayout(editor);
                circle.addView(new Glyph(editor,22,Color.BLACK),new FrameLayout.LayoutParams(dp(16),dp(16),Gravity.CENTER));
                tile.addView(circle,badge);
                TextView rating=text("",11,0xffffd681);
                rating.setBackground(editor.shape(0xb0000000,6,0));
                FrameLayout.LayoutParams corner=new FrameLayout.LayoutParams(dp(35),dp(21),Gravity.START|Gravity.BOTTOM);
                corner.setMargins(dp(5),0,0,dp(5));
                tile.addView(rating,corner);
            }
            int side=Math.max(dp(78),((GridView)parent).getColumnWidth());
            tile.setLayoutParams(new AbsListView.LayoutParams(-1,side));
            Shot shot=getItem(pos);
            ImageView image=(ImageView)tile.getChildAt(0);
            if(image.getTag()!=shot)editor.bindBatchImage(shot,image);
            paintTile(tile,shot);
            return tile;
        }
    }

    private void chooseFields(){
        Recipe p=reference.settings;
        LinearLayout list=column();
        list.setPadding(dp(12),0,dp(12),0);
        list.addView(text("勾选的参数会覆盖目标值，未勾选的保留",12,SOFT),dims(-1,38));
        list.addView(check("滤镜   "+editor.filterName(p)+(!p.hasFilter()?" · 清除": "  "+p.strength+"%"),
                fields.filter,on->fields.filter=on));
        for(int group:new int[]{StyleSelection.LIGHT,StyleSelection.COLOR,StyleSelection.PORTRAIT}){
            boolean portrait=group==StyleSelection.PORTRAIT;
            String title=portrait?"人像":group==StyleSelection.LIGHT?"光影":"色彩";
            boolean[] checked=portrait?fields.portrait:fields.tune;
            String[] names=portrait?Recipe.FACE_NAMES:Recipe.ADJUST;
            int[] values=portrait?p.face:p.tune;
            LinearLayout heading=row();
            LinearLayout items=column();
            int[] keys=StyleSelection.parameters(group);
            items.setPadding(dp(16),0,0,0);
            TextView fold=text("",14,TEXT);
            fold.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            items.setVisibility(View.GONE);
            TextView toggle=text("",13,ACCENT);
            Runnable refreshGroup=()->{
                int n=fields.count(group);
                fold.setText((items.getVisibility()==View.GONE?"▸  ":"▾  ")+title+"    "+n+" / "+keys.length);
                toggle.setText(n==keys.length?"清空":"全选");
                update();
            };
            fold.setOnClickListener(v->{
                items.setVisibility(items.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE);
                refreshGroup.run();
            });
            toggle.setOnClickListener(v->{
                boolean select=fields.count(group)!=keys.length;
                for(int i=0;i<keys.length;i++)((CheckBox)items.getChildAt(i)).setChecked(select);
            });
            heading.addView(fold,weight(48));
            heading.addView(toggle,dims(62,48));
            list.addView(heading);
            list.addView(items);
            for(int k:keys){
                int value=values[k];
                String display;
                if(value==0)display="归零";
                else if(portrait)display=value+"%";
                else if(k==Recipe.EXPOSURE)display=String.format(Locale.ROOT,"%+.2f",value/100f);
                else display=(value>0?"+":"")+value+(k==Recipe.HUE?"°":"");
                items.addView(check(names[k]+"    "+display,checked[k],on->{
                    checked[k]=on;
                    refreshGroup.run();
                }));
            }
            refreshGroup.run();
        }
        list.addView(check(p.curves.edited()?"曲线":"曲线   ·  归零",fields.curves,on->fields.curves=on));
        list.addView(check(p.hslEdited()?"分色":"分色   ·  归零",fields.hsl,on->fields.hsl=on));
        list.addView(check(p.gradeEdited()?"分级":"分级   ·  归零",fields.grading,on->fields.grading=on));
        list.addView(check(p.mark?"水印   "+editor.watermarkName(p):"水印   ·  未启用",
                fields.watermark,on->fields.watermark=on));
        ScrollView scroll=new ScrollView(editor);
        scroll.addView(list);
        AlertDialog dialog=new AlertDialog.Builder(editor).setTitle("套用内容").setView(scroll)
                .setPositiveButton("确定",null).create();
        dialog.show();
        Window window=dialog.getWindow();
        window.setGravity(Gravity.BOTTOM);
        window.setBackgroundDrawable(editor.shape(PAPER,18,0));
        window.setLayout(-1,(int)(editor.getWindow().getDecorView().getHeight()*.69f));
    }
    private CheckBox check(String name,boolean checked,java.util.function.Consumer<Boolean> updateValue){
        CheckBox item=new CheckBox(editor);
        item.setText(name);
        item.setTextSize(14);
        item.setTextColor(TEXT);
        item.setMinHeight(dp(44));
        item.setButtonTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        item.setChecked(checked);
        item.setOnCheckedChangeListener((v,on)->{updateValue.accept(on);update();});
        return item;
    }
}

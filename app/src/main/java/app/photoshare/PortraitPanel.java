package app.photoshare;

import android.content.res.ColorStateList;
import android.view.*;
import android.widget.*;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;

/** Portrait retouch panel: skin / features / contour groups, face target picking and detection. */
final class PortraitPanel {
    private static final int TEXT=Editor.TEXT,SOFT=Editor.SOFT,ACCENT=Editor.ACCENT,FADED=Editor.FADED;
    // Skin items apply to every detected face; features and contour apply to the selected face only.
    static final String[] GROUPS={"肤质","五官","轮廓"};
    static final int[][] GROUP_ITEMS={
            {Recipe.SMOOTH,Recipe.WHITEN,Recipe.ROSY,Recipe.CLARITY,Recipe.BLEMISH},
            {Recipe.EYES,Recipe.BRIGHT,Recipe.UNDEREYE,Recipe.TEETH,Recipe.NOSE,Recipe.NOSE_HL,Recipe.LIP},
            {Recipe.SLIM,Recipe.CHIN}};

    private final Editor e;
    int faceGroup;
    private boolean detectingFaces,faceError;
    private TextView resetButton;

    PortraitPanel(Editor editor){e=editor;}

    void resetForSelection(){
        detectingFaces=faceError=false;
    }

    void refreshAvailability(Recipe p){
        if(resetButton!=null)e.availability(resetButton,p.faceEdited());
    }

    void ensureFaces(){
        if(e.renderer.source==null||e.session.empty()||e.leaving||detectingFaces||faceError)return;
        Shot shot=e.session.currentShot();
        if(shot.faces!=null)return;
        detectingFaces=true;
        int id=e.selection;
        e.small.execute(()->{
            if(id!=e.selection)return;
            List<Faces.Face> detected;
            try{detected=e.imaging.detectFaces(shot.uri,()->id!=e.selection);}
            catch(CancellationException cancelled){return;}
            catch(java.io.IOException|RuntimeException|OutOfMemoryError failure){detected=null;}
            List<Faces.Face> ready=detected;
            e.ui.post(()->{
                if(e.leaving||id!=e.selection)return;
                detectingFaces=false;
                faceError=ready==null;
                shot.faces=ready;
                if(e.tab==Editor.PORTRAIT||e.tab==Editor.PRESETS)e.panel();
                if(e.current().faceEdited()){
                    if(faceError)e.toast("人脸检测失败，请在人像面板重试");
                    else if(ready.isEmpty()&&e.tab!=Editor.PORTRAIT){
                        Recipe now=e.current();
                        if(now.face[Recipe.WHITEN]==0&&now.face[Recipe.SMOOTH]==0)
                            e.showNotice("未检测到正脸，五官调整已跳过");
                    }
                    e.refreshHistogram();
                    e.renderer.render(false);
                }
                e.preview.invalidate();
            });
        });
    }

    boolean facesPickable(){
        if(e.tab!=Editor.PORTRAIT||!e.panelOpen||e.renderer.source==null)return false;
        List<Faces.Face> faces=faceList();
        return faces.size()>1 || (faces.size()==1&&e.current().targetFace(faces)==null);
    }

    List<Faces.Face> faceList(){
        List<Faces.Face> list=e.session.empty()?null:e.session.currentShot().faces;
        return list==null?Collections.emptyList():list;
    }

    void selectFace(int choice){
        Recipe p=e.current();
        List<Faces.Face> faces=faceList();
        if(p==null||choice<0||choice>=faces.size()||p.targetFace(faces)==faces.get(choice))return;
        p.selectFace(choice,faces.get(choice));
        if(p.featuresEdited()){e.changed();e.renderer.render(false);}
        else e.session.currentShot().committed.targetFrom(p);
        e.panel();
        e.preview.invalidate();
    }

    private SeekBar sliderBar(){
        SeekBar slider=new SeekBar(e);
        slider.setProgressTintList(ColorStateList.valueOf(ACCENT));
        slider.setProgressBackgroundTintList(ColorStateList.valueOf(0xff3d434b));
        slider.setThumbTintList(ColorStateList.valueOf(ACCENT));
        slider.setSplitTrack(false);
        return slider;
    }

    void portraitPanel(Recipe p){
        ensureFaces();
        List<Faces.Face> faces=faceList();
        int selected=faces.indexOf(p.targetFace(faces));
        LinearLayout tabs=e.row();
        tabs.setPadding(e.dp(10),0,e.dp(10),0);
        for(int group=0;group<GROUPS.length;group++){
            int value=group;
            boolean active=faceGroup==value;
            TextView chip=e.label(GROUPS[group],13,active?ACCENT:TEXT,true);
            chip.setPadding(e.dp(13),0,e.dp(13),0);
            chip.setBackground(e.shape(active?FADED:0xff262a31,17,active?0xff437762:0));
            e.action(chip,GROUPS[group]+(active?"，已展开":"，展开"),()->{
                if(faceGroup==value)return;
                faceGroup=value;
                e.compact();e.panel();
            });
            tabs.addView(chip,e.lp(-2,32));
            e.gap(tabs,7);
        }
        tabs.addView(new View(e),e.weight(1));
        TextView natural=e.label("一键自然",13,ACCENT,true);
        e.action(natural,"调整磨皮、美白、红润和亮眼",()->{
            p.face[Recipe.SMOOTH]=38;
            p.face[Recipe.WHITEN]=24;
            p.face[Recipe.ROSY]=18;
            p.face[Recipe.BRIGHT]=25;
            e.panel();e.renderer.render(false);e.changed();
        });
        e.availability(natural,selected>=0);
        tabs.addView(natural,e.lp(78,40));
        resetButton=e.label("归零",13,TEXT,false);
        e.action(resetButton,"清除全部人像调整",()->{
            Arrays.fill(p.face,0);
            e.panel();e.renderer.render(false);e.changed();
        });
        e.availability(resetButton,p.faceEdited());
        tabs.addView(resetButton,e.lp(52,40));
        e.controls.addView(tabs,e.lp(-1,40));
        String status=e.renderer.source==null?e.renderer.message:faceError?"人脸检测失败，点此重试":
                detectingFaces?"正在检测人脸…":faces.isEmpty()?"未检测到正脸 · 侧脸仍可磨皮、美白":
                selected<0?"未找到原选人脸，点脸框重新选择":
                faces.size()==1?"已检测到 1 张脸":faceGroup==0?"肤质调整应用于全部 "+faces.size()+" 张脸":
                "当前第 "+(selected+1)+" / "+faces.size()+" 张脸 · 点脸框切换";
        TextView hint=e.label(status,12,faceError?ACCENT:SOFT,false);
        if(faceError)e.action(hint,status,()->{faceError=false;e.panel();});
        e.controls.addView(hint,e.lp(-1,24));
        ScrollView scroll=new ScrollView(e);
        LinearLayout sliders=e.col();
        scroll.addView(sliders);
        e.controls.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        for(int slot:GROUP_ITEMS[faceGroup])faceSlider(sliders,p,slot,faceGroup==0 || selected>=0);
    }

    /** Controls height in dp: tab row, hint line and one row per slider in the current group. */
    int panelHeight(boolean shortScreen){
        if(shortScreen)return 144;
        return 64+40*GROUP_ITEMS[Math.max(0,Math.min(GROUP_ITEMS.length-1,faceGroup))].length;
    }

    private void faceSlider(LinearLayout sliders,Recipe p,int slot,boolean enabled){
        LinearLayout row=e.row();
        e.gap(row,14);
        TextView name=e.label(Recipe.FACE_NAMES[slot],13,TEXT,true);
        TextView value=e.label("",13,ACCENT,true);
        SeekBar slider=sliderBar();
        row.addView(name,e.lp(64,40));
        row.addView(slider,e.weight(40));
        row.addView(value,e.lp(47,40));
        Glyph reset=new Glyph(e,5,Editor.DIM);
        reset.setPadding(e.dp(6),e.dp(6),e.dp(6),e.dp(6));
        reset.setEnabled(enabled);
        e.gap(row,3);
        row.addView(reset,e.lp(30,30));
        e.gap(row,6);
        sliders.addView(row,e.lp(-1,40));
        e.availability(slider,enabled);
        slider.setMax(100);
        slider.setProgress(p.face[slot]);
        slider.setContentDescription(Recipe.FACE_NAMES[slot]);
        name.setTooltipText(Recipe.FACE_TIPS[slot]);
        value.setText(p.face[slot]+"%");
        Runnable syncReset=()->{
            boolean active=enabled && p.face[slot]!=0;
            reset.tint(active?ACCENT:Editor.DIM);
            value.setTextColor(active?ACCENT:SOFT);
        };
        e.action(reset,"复位"+Recipe.FACE_NAMES[slot],()->{
            if(!enabled || p.face[slot]==0)return;
            p.face[slot]=0;
            slider.setProgress(0);
            value.setText("0%");
            syncReset.run();
            e.renderer.render(false);e.changed();
        });
        syncReset.run();
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            private boolean tracking;
            @Override public void onProgressChanged(SeekBar s,int i,boolean user){
                if(!user||e.current()!=p)return;
                p.face[slot]=i;
                value.setText(i+"%");
                syncReset.run();
                e.renderer.render(tracking);
                if(!tracking)e.changed();
            }
            @Override public void onStartTrackingTouch(SeekBar s){tracking=true;}
            @Override public void onStopTrackingTouch(SeekBar s){
                tracking=false;
                if(e.current()!=p)return;
                e.renderer.render(false);e.changed();
            }
        });
    }
}

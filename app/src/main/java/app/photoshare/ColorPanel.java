package app.photoshare;

import android.graphics.Color;
import android.view.*;
import android.widget.*;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Light / colour tuning, colour bands and grading: group chooser, parameter chips and sliders. */
final class ColorPanel {
    static final int HSL=4,GRADE=5;
    private static final int[] BAND_HUES={0,30,60,120,180,240,270,300};
    private static final String[] HSL_PARAMS={"色相","饱和","明度"};
    private static final String[] HSL_TIPS={"旋转该色段的色相","提高或降低该色段的饱和度","压暗或提亮该色段的明度"};
    private static final String[] GRADE_PARAMS={"色相","饱和","明度","混合","平衡"};
    private static final String[] GRADE_TIPS={"旋转所选色轮的色相","所选色轮的着色强度","压暗或提亮所选色轮",
            "过渡范围：小则分段分明，大则平缓衔接阴影、中间调和高光","平衡阴影与高光的范围"};
    private final Editor e;
    int group;
    int adjust;
    int band,wheel;
    int lastLight=Recipe.EXPOSURE,lastColor=Recipe.TEMPERATURE,lastHsl=0,lastGrade=0;
    final int[] toolScroll=new int[6];
    HorizontalScrollView toolBar;
    boolean normalReel;
    private int bandScrollX;
    private final Map<Integer,TextView> toolLabels=new HashMap<>();
    private final TextView[] bandLabels=new TextView[Recipe.HSL_BANDS];
    private final TextView[] wheelLabels=new TextView[Recipe.GRADE_WHEELS];
    private final ToneWheel[] wheels=new ToneWheel[Recipe.GRADE_WHEELS];
    private Runnable refreshLabels;

    ColorPanel(Editor editor){e=editor;}

    boolean adjusting(){return e.tab==Editor.COLOR && group!=0;}
    boolean whiteBalance(){return adjusting() && group==StyleSelection.COLOR && adjust==Recipe.TEMPERATURE;}
    int toolBarScroll(){return toolBar==null?0:toolBar.getScrollX();}
    String groupName(){
        return group==StyleSelection.LIGHT?"光影":group==StyleSelection.COLOR?"色彩":group==HSL?"分色":"分级";
    }
    int panelHeight(){
        if(group==StyleSelection.COLOR && adjust==Recipe.TEMPERATURE)return 142;
        if(group==HSL)return 132;
        if(group==GRADE)return 154;
        return 96;
    }

    void colorGroups(Recipe p){
        LinearLayout tabs=e.row();
        tabs.setPadding(e.dp(6),0,e.dp(6),0);
        String[] groups={"光影","色彩","分色","分级","曲线"};
        int[] targets={StyleSelection.LIGHT,StyleSelection.COLOR,HSL,GRADE,0};
        int[] icons={1,0,17,23,12};
        for(int i=0;i<groups.length;i++){
            int target=targets[i];
            LinearLayout button=e.row();
            button.setGravity(Gravity.CENTER);
            button.setBackground(e.shape(Editor.PAPER,12,Editor.LINE));
            boolean edited=target==0?p.curves.edited():target==HSL?p.hslEdited():target==GRADE?p.gradeEdited():tuneEdited(p,target);
            button.addView(new Glyph(e,icons[i],edited?Editor.ACCENT:Editor.TEXT),e.lp(18,18));
            e.gap(button,4);
            button.addView(e.label(groups[i],13,Editor.TEXT,true),e.lp(-2,32));
            if(edited){
                View dot=new View(e);
                dot.setBackground(e.shape(Editor.ACCENT,3,0));
                e.gap(button,3);
                button.addView(dot,e.lp(5,5));
            }
            e.action(button,groups[i],()->{
                if(target==0)e.switchTab(Editor.CURVE);
                else startTool(target);
            });
            tabs.addView(button,e.weight(48));
            if(i<groups.length-1)e.gap(tabs,6);
        }
        e.controls.addView(tabs,e.lp(-1,76));
    }
    private boolean tuneEdited(Recipe p,int group){
        for(int k:StyleSelection.parameters(group))if(p.tune[k]!=0)return true;
        return false;
    }

    void startTool(int target){
        normalReel=e.reelOpen;
        e.reelOpen=false;
        group=target;
        if(target==StyleSelection.LIGHT)adjust=lastLight;
        else if(target==StyleSelection.COLOR)adjust=lastColor;
        else if(target==HSL){adjust=lastHsl;band=Math.max(0,Math.min(Recipe.HSL_BANDS-1,band));}
        else {adjust=lastGrade;wheel=Math.max(0,Math.min(Recipe.GRADE_WHEELS-1,wheel));}
        e.beginDraft();
        e.switchTab(Editor.COLOR);
        e.updateHistory();
    }

    void finishTool(boolean accept){
        if(accept)e.acceptDraft();
        else {
            // Undo/redo may have crossed the tool entry point. Cancel restores that cursor too.
            Shot shot=e.session.currentShot();
            int offset=e.history.offset();
            while(offset!=0){
                EditHistory.step(shot,offset<0);
                offset+=offset<0?1:-1;
            }
            shot.settings=new Recipe(shot.committed);
            e.watermarkPanel.restoreLogo(e.current());
            e.history.reset();
            e.renderer.render(false);
        }
        toolScroll[group]=toolBar==null?0:toolBar.getScrollX();
        group=0;
        e.reelOpen=normalReel;
        e.switchTab(Editor.COLOR);
        e.changed();
        e.centerReel();
    }

    void updateToolDots(){
        if(refreshLabels!=null)refreshLabels.run();
    }

    void tuningPanel(Recipe p){
        if(toolBar!=null)toolScroll[group]=toolBar.getScrollX();
        refreshLabels=null;
        toolBar=null;
        if(group==HSL){hslPanel(p);return;}
        if(group==GRADE){gradePanel(p);return;}
        toolBar=e.scroll();
        HorizontalScrollView bar=toolBar;
        LinearLayout line=e.row();
        line.setPadding(e.dp(12),0,e.dp(12),0);
        bar.addView(line);
        toolLabels.clear();
        e.buildSlider(p,adjust,-1);
        if(whiteBalance())e.buildSlider(p,Recipe.TINT,-1);
        e.controls.addView(bar,e.lp(-1,50));
        for(int k:StyleSelection.parameters(group)){
            if(k==Recipe.TINT)continue;
            String name=k==Recipe.TEMPERATURE?"白平衡":Recipe.ADJUST[k];
            TextView item=e.chip(line,name,adjust==k,()->{
                if(adjust==k)return;
                adjust=k;
                if(group==StyleSelection.LIGHT)lastLight=k;
                else lastColor=k;
                e.compact();e.panel();
                View active=toolLabels.get(k);
                HorizontalScrollView next=toolBar;
                next.post(()->{
                    int left=active.getLeft()-e.dp(10),right=active.getRight()+e.dp(10);
                    if(left<next.getScrollX())next.scrollTo(left,0);
                    else if(right>next.getScrollX()+next.getWidth())next.scrollTo(right-next.getWidth(),0);
                });
            });
            toolLabels.put(k,item);
        }
        e.chip(line,"本组归零",false,()->{
            for(int k:StyleSelection.parameters(group))p.tune[k]=0;
            e.rememberDraft();
            e.panel();e.renderer.render(false);e.changed();
        });
        refreshLabels=()->{
            for(Map.Entry<Integer,TextView> entry:toolLabels.entrySet()){
                int k=entry.getKey();
                boolean wb=k==Recipe.TEMPERATURE;
                boolean edited=p.tune[k]!=0 || (wb&&p.tune[Recipe.TINT]!=0);
                entry.getValue().setText((wb?"白平衡":Recipe.ADJUST[k])+(edited?" ·":""));
            }
        };
        refreshLabels.run();
        bar.post(()->bar.scrollTo(toolScroll[group],0));
    }

    private void hslPanel(Recipe p){
        if(adjust<0 || adjust>2)adjust=lastHsl;
        if(band<0 || band>=Recipe.HSL_BANDS)band=0;
        int selected=band;
        HorizontalScrollView bandBar=e.scroll();
        LinearLayout bands=e.row();
        bands.setPadding(e.dp(10),0,e.dp(10),0);
        bandBar.addView(bands);
        bandBar.setOnScrollChangeListener((v,x,y,oldX,oldY)->bandScrollX=x);
        for(int i=0;i<Recipe.HSL_BANDS;i++){
            int k=i;
            boolean active=selected==i;
            LinearLayout item=e.row();
            item.setGravity(Gravity.CENTER);
            item.setPadding(e.dp(10),0,e.dp(10),0);
            item.setBackground(e.shape(active?Editor.FADED:0xff262a31,16,active?0xff437762:0));
            View dot=new View(e);
            dot.setBackground(e.shape(swatch(i),20,0));
            item.addView(dot,e.lp(11,11));
            e.gap(item,6);
            TextView name=e.label(Recipe.HSL_NAMES[i],12,active?Editor.ACCENT:Editor.TEXT,true);
            item.addView(name,e.lp(-2,28));
            bandLabels[i]=name;
            e.action(item,Recipe.HSL_NAMES[i]+"色段",()->{
                if(band==k)return;
                band=k;
                e.panel();
            });
            bands.addView(item,e.lp(-2,32));
            e.gap(bands,6);
        }
        e.controls.addView(bandBar,e.lp(-1,40));
        bandBar.post(()->bandBar.scrollTo(bandScrollX,0));
        toolBar=e.scroll();
        HorizontalScrollView bar=toolBar;
        LinearLayout line=e.row();
        line.setPadding(e.dp(12),0,e.dp(12),0);
        bar.addView(line);
        toolLabels.clear();
        for(int c=0;c<HSL_PARAMS.length;c++){
            int k=c;
            TextView item=e.chip(line,HSL_PARAMS[k],adjust==k,()->{
                if(adjust==k)return;
                adjust=k;lastHsl=k;
                e.panel();
            });
            item.setTooltipText(HSL_TIPS[k]);
            toolLabels.put(k,item);
        }
        e.chip(line,"本组归零",false,()->{
            Arrays.fill(p.hsl,0);
            e.rememberDraft();
            e.panel();e.renderer.render(false);e.changed();
        });
        e.controls.addView(bar,e.lp(-1,44));
        int comp=adjust;
        addSlider(p,HSL_PARAMS[comp],p.hsl[band*3+comp],-100,100,0,false,n->p.hsl[band*3+comp]=n);
        refreshLabels=()->{
            for(int c=0;c<HSL_PARAMS.length;c++){
                TextView t=toolLabels.get(c);
                if(t!=null)t.setText(HSL_PARAMS[c]+(p.hsl[band*3+c]!=0?" ·":""));
            }
            for(int i=0;i<Recipe.HSL_BANDS;i++)
                if(bandLabels[i]!=null)bandLabels[i].setText(Recipe.HSL_NAMES[i]+(bandEdited(p,i)?" ·":""));
        };
        refreshLabels.run();
    }

    private void gradePanel(Recipe p){
        if(adjust<0 || adjust>4)adjust=lastGrade;
        if(wheel<0 || wheel>=Recipe.GRADE_WHEELS)wheel=0;
        int current=wheel;
        LinearLayout wheelsRow=e.row();
        wheelsRow.setPadding(e.dp(8),e.dp(2),e.dp(8),0);
        for(int i=0;i<Recipe.GRADE_WHEELS;i++){
            int k=i;
            LinearLayout item=e.col();
            item.setGravity(Gravity.CENTER);
            ToneWheel tone=new ToneWheel(e);
            tone.setTone(p.grade[k*3],p.grade[k*3+1]);
            tone.select(k==current);
            tone.setListener(new ToneWheel.Listener(){
                private int startHue,startSat;
                @Override public void onStart(){
                    startHue=p.grade[k*3];startSat=p.grade[k*3+1];
                    for(int j=0;j<wheels.length;j++)if(wheels[j]!=null)wheels[j].select(j==k);
                }
                @Override public void onDrag(int hue,int saturation){
                    p.grade[k*3]=hue;p.grade[k*3+1]=saturation;
                    e.renderer.render(true);
                }
                @Override public void onFinish(int hue,int saturation){
                    p.grade[k*3]=hue;p.grade[k*3+1]=saturation;
                    wheel=k;
                    e.rememberDraft();
                    e.renderer.render(false);
                    e.changed();
                    e.panel();
                }
                @Override public void onCancel(){
                    p.grade[k*3]=startHue;p.grade[k*3+1]=startSat;
                    tone.setTone(startHue,startSat);
                    e.renderer.render(false);
                }
            });
            wheels[i]=tone;
            item.addView(tone,e.lp(40,40));
            e.space(item,1);
            TextView name=e.label(Recipe.GRADE_NAMES[i],11,Editor.SOFT,true);
            wheelLabels[i]=name;
            item.addView(name,e.lp(-1,16));
            e.action(item,Recipe.GRADE_NAMES[i]+"色轮",()->{
                if(wheel==k)return;
                wheel=k;
                e.panel();
            });
            wheelsRow.addView(item,e.weight(60));
        }
        e.controls.addView(wheelsRow,e.lp(-1,60));
        toolBar=e.scroll();
        HorizontalScrollView bar=toolBar;
        LinearLayout line=e.row();
        line.setPadding(e.dp(12),0,e.dp(12),0);
        bar.addView(line);
        toolLabels.clear();
        for(int c=0;c<GRADE_PARAMS.length;c++){
            int k=c;
            TextView item=e.chip(line,GRADE_PARAMS[k],adjust==k,()->{
                if(adjust==k)return;
                adjust=k;lastGrade=k;
                e.panel();
            });
            item.setTooltipText(GRADE_TIPS[k]);
            toolLabels.put(k,item);
        }
        e.chip(line,"本组归零",false,()->{
            Arrays.fill(p.grade,0);
            p.blend=50;p.balance=0;
            e.rememberDraft();
            e.panel();e.renderer.render(false);e.changed();
        });
        e.controls.addView(bar,e.lp(-1,44));
        int comp=adjust;
        int value=comp<=2?p.grade[wheel*3+comp]:comp==3?p.blend:p.balance;
        int low=comp==2 || comp==4?-100:0;
        int high=comp==0?360:100;
        int reset=comp==3?50:0;
        addSlider(p,GRADE_PARAMS[comp],value,low,high,reset,comp==0,n->{
            if(comp<=2)p.grade[wheel*3+comp]=n;
            else if(comp==3)p.blend=n;
            else p.balance=n;
        });
        refreshLabels=()->{
            for(int c=0;c<GRADE_PARAMS.length;c++){
                TextView t=toolLabels.get(c);
                if(t==null)continue;
                boolean edited=c<=2?p.grade[wheel*3+c]!=0:c==3?p.blend!=50:p.balance!=0;
                t.setText(GRADE_PARAMS[c]+(edited?" ·":""));
            }
            for(int i=0;i<Recipe.GRADE_WHEELS;i++)
                if(wheelLabels[i]!=null)wheelLabels[i].setText(Recipe.GRADE_NAMES[i]+(gradeEdited(p,i)?" ·":""));
        };
        refreshLabels.run();
    }

    private static boolean bandEdited(Recipe p,int index){
        return p.hsl[index*3]!=0 || p.hsl[index*3+1]!=0 || p.hsl[index*3+2]!=0;
    }
    private static boolean gradeEdited(Recipe p,int index){
        return p.grade[index*3+1]!=0 || p.grade[index*3+2]!=0;
    }
    private static int swatch(int index){
        return Color.HSVToColor(new float[]{BAND_HUES[index],.72f,.92f});
    }

    private static String sliderText(int value,int low,boolean degree){
        if(degree)return value+"°";
        if(low==0)return ""+value;
        return (value>0?"+":"")+value;
    }

    private void addSlider(Recipe p,String what,int value,int low,int high,int reset,boolean degree,
                           java.util.function.IntConsumer apply){
        LinearLayout row=e.row();
        e.gap(row,14);
        TextView name=e.label(what,13,Editor.TEXT,true);
        TextView val=e.label(sliderText(value,low,degree),13,Editor.ACCENT,true);
        SeekBar slider=new SeekBar(e);
        slider.setProgressTintList(android.content.res.ColorStateList.valueOf(Editor.ACCENT));
        slider.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff3d434b));
        slider.setThumbTintList(android.content.res.ColorStateList.valueOf(Editor.ACCENT));
        slider.setSplitTrack(false);
        row.addView(name,e.lp(60,40));
        row.addView(slider,e.weight(46));
        row.addView(val,e.lp(54,40));
        e.gap(row,9);
        e.controls.addView(row,e.lp(-1,46));
        slider.setMin(low);slider.setMax(high);
        slider.setProgress(Math.max(low,Math.min(high,value)));
        slider.setContentDescription(what);
        name.setContentDescription(what);
        e.action(val,"复位"+what,()->{
            slider.setProgress(reset);
            apply.accept(reset);
            val.setText(sliderText(reset,low,degree));
            e.rememberDraft();
            e.renderer.render(false);
            e.changed();
        });
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            private boolean tracking;
            @Override public void onProgressChanged(SeekBar s,int i,boolean user){
                if(!user || e.current()!=p)return;
                apply.accept(i);
                if(!tracking)e.rememberDraft();
                val.setText(sliderText(i,low,degree));
                if(tracking)e.renderer.render(true);
                else {e.renderer.render(false);e.changed();}
            }
            @Override public void onStartTrackingTouch(SeekBar s){tracking=true;}
            @Override public void onStopTrackingTouch(SeekBar s){
                tracking=false;
                if(e.current()!=p)return;
                e.rememberDraft();
                e.renderer.render(false);
                e.changed();
            }
        });
    }
}

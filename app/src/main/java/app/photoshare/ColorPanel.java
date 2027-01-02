package app.photoshare;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/**
 * Light / colour tuning, colour bands and grading.
 *
 * <p>Each group lists every slider on one screen with its own reset button. Grading shows one
 * large wheel beside its hue, saturation and luminance sliders, then blending and balance.
 */
final class ColorPanel {
    static final int HSL=4,GRADE=5;
    private static final int[] BAND_HUES={0,30,60,120,180,240,270,300};
    private static final int ROW_H=42;
    private static final int SIGNED=0,PLAIN=1,DEGREE_SIGNED=2,DEGREE_PLAIN=3,EXPOSURE=4;
    private static final String[] HSL_NAMES={"色相","饱和","明度"};
    private static final String[] HSL_TIPS={"旋转该色段的色相","提高或降低该色段的饱和度","压暗或提亮该色段的明度"};
    private static final String[] GRADE_NAMES={"色相","饱和","明度","混合","平衡"};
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
    private final TextView[] bandLabels=new TextView[Recipe.HSL_BANDS];
    private final TextView[] wheelLabels=new TextView[Recipe.GRADE_WHEELS];
    private final View[] wheelDots=new View[Recipe.GRADE_WHEELS];
    private final List<SliderRow> rows=new ArrayList<>();
    private Runnable refreshLabels;
    private ToneWheel toneWheel;

    ColorPanel(Editor editor){e=editor;}

    boolean adjusting(){return e.tab==Editor.COLOR && group!=0;}
    int toolBarScroll(){return toolBar==null?0:toolBar.getScrollX();}
    String groupName(){
        return group==StyleSelection.LIGHT?"光影":group==StyleSelection.COLOR?"色彩":group==HSL?"分色":"分级";
    }
    int panelHeight(){
        if(group==HSL)return 168;
        if(group==GRADE)return 278;
        if(group==StyleSelection.LIGHT)return 300;
        return 216;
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
        rows.clear();
        refreshLabels=null;
        toneWheel=null;
        toolBar=null;
        e.reelOpen=normalReel;
        e.switchTab(Editor.COLOR);
        e.changed();
        e.centerReel();
    }

    void updateToolDots(){
        for(SliderRow row:rows)row.sync();
        refresh();
    }

    void tuningPanel(Recipe p){
        toolBar=null;
        rows.clear();
        refreshLabels=null;
        toneWheel=null;
        if(group==HSL){hslPanel(p);return;}
        if(group==GRADE){gradePanel(p);return;}
        LinearLayout pane=pane();
        for(int k:StyleSelection.parameters(group)){
            boolean hue=k==Recipe.HUE, exposure=k==Recipe.EXPOSURE;
            addRow(pane,p,Recipe.ADJUST[k],Recipe.TIPS[k],()->p.tune[k],value->p.tune[k]=value,
                    hue?-180:-100,hue?180:100,0,exposure?EXPOSURE:hue?DEGREE_SIGNED:SIGNED,false,
                    group==StyleSelection.COLOR?colorTrack(k):null);
        }
    }

    private LinearLayout pane(){
        LinearLayout pane=e.col();
        pane.setPadding(e.dp(12),e.dp(3),e.dp(12),e.dp(3));
        e.controls.addView(pane,new LinearLayout.LayoutParams(-1,-1));
        return pane;
    }

    private void hslPanel(Recipe p){
        if(band<0 || band>=Recipe.HSL_BANDS)band=0;
        int selected=band;
        LinearLayout pane=pane();
        HorizontalScrollView bandBar=e.scroll();
        LinearLayout bands=e.row();
        bandBar.addView(bands);
        bandBar.setOnScrollChangeListener((v,x,y,oldX,oldY)->bandScrollX=x);
        for(int i=0;i<Recipe.HSL_BANDS;i++){
            int k=i;
            boolean active=selected==i;
            LinearLayout item=e.row();
            item.setGravity(Gravity.CENTER);
            item.setPadding(e.dp(9),0,e.dp(9),0);
            item.setBackground(e.shape(active?Editor.FADED:0xff262a31,16,active?0xff437762:0));
            View dot=new View(e);
            dot.setBackground(e.shape(swatch(i),20,0));
            item.addView(dot,e.lp(11,11));
            e.gap(item,5);
            TextView name=e.label(Recipe.HSL_NAMES[i],12,active?Editor.ACCENT:Editor.TEXT,true);
            item.addView(name,e.lp(-2,28));
            bandLabels[i]=name;
            e.action(item,Recipe.HSL_NAMES[i]+"色段",()->{
                if(band==k)return;
                band=k;
                e.panel();
            });
            bands.addView(item,e.lp(-2,30));
            e.gap(bands,5);
        }
        pane.addView(bandBar,e.lp(-1,36));
        int bandHue=BAND_HUES[band];
        for(int c=0;c<HSL_NAMES.length;c++){
            final int comp=c;
            // The track itself carries the meaning: hue spans the band's ±30° shift, saturation
            // runs grey to the band colour, luminance runs dark to bright.
            int[] track=comp==0?gradient(bandHue-30,.72f,.9f,bandHue+30,.72f,.9f)
                    :comp==1?gradient(bandHue,.15f,.55f,bandHue,.85f,.92f)
                    :gradient(bandHue,.6f,.2f,bandHue,.35f,1f);
            addRow(pane,p,HSL_NAMES[c],HSL_TIPS[c],()->p.hsl[band*3+comp],n->p.hsl[band*3+comp]=n,
                    -100,100,0,SIGNED,false,track);
        }
        refreshLabels=()->{
            for(int i=0;i<Recipe.HSL_BANDS;i++)
                if(bandLabels[i]!=null)bandLabels[i].setText(Recipe.HSL_NAMES[i]+(bandEdited(p,i)?" ·":""));
        };
        refresh();
        bandBar.post(()->bandBar.scrollTo(bandScrollX,0));
    }

    private void gradePanel(Recipe p){
        if(wheel<0 || wheel>=Recipe.GRADE_WHEELS)wheel=0;
        final int selected=wheel;
        LinearLayout pane=pane();

        LinearLayout chips=e.row();
        chips.setBackground(e.shape(0xff262a31,11,0));
        chips.setPadding(e.dp(3),e.dp(3),e.dp(3),e.dp(3));
        for(int i=0;i<Recipe.GRADE_WHEELS;i++){
            final int k=i;
            boolean active=selected==i;
            LinearLayout item=e.row();
            item.setGravity(Gravity.CENTER);
            item.setBackground(e.shape(active?Editor.FADED:0,9,active?0xff437762:0));
            View dot=new View(e);
            dot.setBackground(e.shape(wheelColor(p,i),9,0));
            item.addView(dot,e.lp(9,9));
            e.gap(item,5);
            TextView name=e.label(Recipe.GRADE_NAMES[i],12,active?Editor.ACCENT:Editor.TEXT,true);
            item.addView(name,e.lp(-2,32));
            wheelLabels[i]=name;
            wheelDots[i]=dot;
            e.action(item,Recipe.GRADE_NAMES[i]+"色轮",()->{
                if(wheel==k)return;
                wheel=k;
                e.panel();
            });
            chips.addView(item,e.weight(32));
        }
        pane.addView(chips,e.lp(-1,38));

        LinearLayout area=e.row();
        ToneWheel tone=new ToneWheel(e);
        tone.setTone(p.grade[selected*3],p.grade[selected*3+1]);
        tone.select(true);
        tone.setListener(new ToneWheel.Listener(){
            private int startHue,startSat;
            @Override public void onStart(){
                startHue=p.grade[selected*3];startSat=p.grade[selected*3+1];
            }
            @Override public void onDrag(int hue,int saturation){
                p.grade[selected*3]=hue;p.grade[selected*3+1]=saturation;
                e.renderer.render(true);
                updateToolDots();
            }
            @Override public void onFinish(int hue,int saturation){
                p.grade[selected*3]=hue;p.grade[selected*3+1]=saturation;
                e.rememberDraft();
                e.renderer.render(false);
                e.changed();
                e.panel();
            }
            @Override public void onCancel(){
                p.grade[selected*3]=startHue;p.grade[selected*3+1]=startSat;
                tone.setTone(startHue,startSat);
                e.renderer.render(false);
            }
        });
        area.addView(tone,e.lp(146,146));
        toneWheel=tone;
        e.gap(area,10);
        LinearLayout sliders=e.col();
        sliders.setGravity(Gravity.CENTER_VERTICAL);
        addRow(sliders,p,GRADE_NAMES[0],GRADE_TIPS[0],()->p.grade[selected*3],n->p.grade[selected*3]=n,
                0,360,0,DEGREE_PLAIN,true,spectrum());
        addRow(sliders,p,GRADE_NAMES[1],GRADE_TIPS[1],()->p.grade[selected*3+1],n->p.grade[selected*3+1]=n,
                0,100,0,PLAIN,true,new int[]{0xff79818b,Color.HSVToColor(new float[]{p.grade[selected*3],.85f,.92f})});
        addRow(sliders,p,GRADE_NAMES[2],GRADE_TIPS[2],()->p.grade[selected*3+2],n->p.grade[selected*3+2]=n,
                -100,100,0,SIGNED,true,gradient(0,.3f,.14f,0,.08f,1f));
        area.addView(sliders,e.weight(146));
        pane.addView(area,e.lp(-1,150));

        addRow(pane,p,GRADE_NAMES[3],GRADE_TIPS[3],()->p.blend,n->p.blend=n,0,100,50,PLAIN,false,null);
        addRow(pane,p,GRADE_NAMES[4],GRADE_TIPS[4],()->p.balance,n->p.balance=n,-100,100,0,SIGNED,false,null);
        refreshLabels=()->{
            for(int i=0;i<Recipe.GRADE_WHEELS;i++){
                if(wheelLabels[i]!=null)
                    wheelLabels[i].setText(Recipe.GRADE_NAMES[i]+(gradeEdited(p,i)?" ·":""));
                if(wheelDots[i]!=null && wheelDots[i].getBackground() instanceof GradientDrawable)
                    ((GradientDrawable)wheelDots[i].getBackground()).setColor(wheelColor(p,i));
            }
        };
        refresh();
    }

    private static boolean bandEdited(Recipe p,int index){
        return p.hsl[index*3]!=0 || p.hsl[index*3+1]!=0 || p.hsl[index*3+2]!=0;
    }
    private static boolean gradeEdited(Recipe p,int index){
        return p.grade[index*3+1]!=0 || p.grade[index*3+2]!=0;
    }
    private static int wheelColor(Recipe p,int index){
        int sat=p.grade[index*3+1];
        if(sat<=0)return 0xff8a9099;
        return Color.HSVToColor(new float[]{p.grade[index*3],Math.min(100,sat)/100f,.9f});
    }
    private static int swatch(int index){
        return Color.HSVToColor(new float[]{BAND_HUES[index],.72f,.92f});
    }
    private void refresh(){
        if(refreshLabels!=null)refreshLabels.run();
    }

    /** A slider changed the recipe: mirror it back onto the grading wheel and chip dots. */
    private void rowApplied(Recipe p){
        if(group==GRADE && toneWheel!=null && e.current()==p)
            toneWheel.setTone(p.grade[wheel*3],p.grade[wheel*3+1]);
        refresh();
    }

    private static String format(int v,int style){
        switch(style){
            case EXPOSURE:return String.format(Locale.ROOT,"%+.2f",v/100f);
            case DEGREE_SIGNED:return (v>0?"+":"")+v+"°";
            case DEGREE_PLAIN:return v+"°";
            case PLAIN:return ""+v;
            default:return v>0?"+"+v:""+v;
        }
    }

    private void addRow(LinearLayout parent,Recipe p,String what,String tip,IntSupplier get,IntConsumer set,
                        int low,int high,int neutral,int style,boolean narrow,int[] trackColors){
        SliderRow row=new SliderRow(p,what,tip,get,set,low,high,neutral,style,narrow,trackColors);
        parent.addView(row.line,e.lp(-1,ROW_H));
    }

    // ---- coloured slider tracks ------------------------------------------------------------

    /** Track colours per colour-group parameter; null keeps the plain accent track. */
    private static int[] colorTrack(int k){
        switch(k){
            case Recipe.TEMPERATURE:return gradient(210,.72f,1f,30,.72f,1f);
            case Recipe.TINT:return gradient(150,.6f,.9f,320,.62f,1f);
            case Recipe.VIBRANCE:
            case Recipe.SATURATION:return new int[]{0xff79818b,Editor.ACCENT};
            case Recipe.HUE:return spectrum();
            default:return null;
        }
    }
    private static int[] gradient(float h0,float s0,float v0,float h1,float s1,float v1){
        return new int[]{Color.HSVToColor(new float[]{(h0%360+360)%360,s0,v0}),
                Color.HSVToColor(new float[]{(h1%360+360)%360,s1,v1})};
    }
    /** Full hue ring; shifted so a centred signed hue slider starts and ends at red. */
    private static int[] spectrum(){
        int[] colors=new int[13];
        for(int i=0;i<colors.length;i++)colors[i]=Color.HSVToColor(new float[]{(i*30f+180f)%360f,1f,.95f});
        return colors;
    }

    /** Rounded left-to-right gradient axis rendered behind a transparent-track SeekBar. */
    private View coloredTrack(int[] colors){
        GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,colors);
        d.setCornerRadius(e.dp(5));
        View v=new View(e);
        v.setBackground(d);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }

    /** One label / slider / value / reset line that always reflects the recipe it edits. */
    private final class SliderRow {
        final Recipe owner;
        final IntSupplier get;
        final IntConsumer set;
        final int neutral,style;
        final LinearLayout line;
        final SeekBar bar;
        final TextView value;
        final Glyph reset;

        SliderRow(Recipe p,String what,String tip,IntSupplier get,IntConsumer set,
                  int low,int high,int neutral,int style,boolean narrow,int[] trackColors){
            this.owner=p;this.get=get;this.set=set;this.neutral=neutral;this.style=style;
            rows.add(this);
            line=e.row();
            int nameW=narrow?34:76,valW=narrow?38:46,resetW=narrow?26:30;
            TextView name=e.label(what,narrow?12:13,Editor.TEXT,true);
            name.setTooltipText(tip);
            name.setContentDescription(what);
            bar=new SeekBar(e);
            bar.setContentDescription(what);
            value=e.label("",narrow?12:13,Editor.ACCENT,true);
            reset=new Glyph(e,5,Editor.DIM);
            int pad=narrow?5:6;
            reset.setPadding(e.dp(pad),e.dp(pad),e.dp(pad),e.dp(pad));
            line.addView(name,e.lp(nameW,ROW_H));
            if(trackColors!=null){
                // The gradient axis is a plain view behind the bar; tinting the SeekBar's own
                // drawable replaces the track but throws the thumb placement off on this theme.
                FrameLayout holder=new FrameLayout(e);
                View axis=coloredTrack(trackColors);
                FrameLayout.LayoutParams axisLp=new FrameLayout.LayoutParams(-1,e.dp(10));
                axisLp.gravity=Gravity.CENTER_VERTICAL;
                axisLp.setMargins(e.dp(10),0,e.dp(10),0);
                holder.addView(axis,axisLp);
                bar.setProgressTintList(ColorStateList.valueOf(0x00000000));
                bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x00000000));
                bar.setThumbTintList(ColorStateList.valueOf(0xffffffff));
                bar.setSplitTrack(false);
                holder.addView(bar,new FrameLayout.LayoutParams(-1,-1));
                line.addView(holder,e.weight(ROW_H));
            }else{
                bar.setProgressTintList(ColorStateList.valueOf(Editor.ACCENT));
                bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xff3d434b));
                bar.setThumbTintList(ColorStateList.valueOf(Editor.ACCENT));
                bar.setSplitTrack(false);
                line.addView(bar,e.weight(ROW_H));
            }
            line.addView(value,e.lp(valW,ROW_H));
            e.gap(line,3);
            line.addView(reset,e.lp(resetW,resetW));
            bar.setMin(low);bar.setMax(high);bar.setProgress(Math.max(low,Math.min(high,neutral)));
            e.action(reset,"复位"+what,()->{
                if(get.getAsInt()==neutral)return;
                set.accept(neutral);
                rowApplied(owner);
                sync();
                e.rememberDraft();
                e.renderer.render(false);
                e.changed();
            });
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                private boolean tracking;
                @Override public void onProgressChanged(SeekBar s,int i,boolean user){
                    if(!user || e.current()!=owner)return;
                    set.accept(i);
                    rowApplied(owner);
                    if(!tracking)e.rememberDraft();
                    sync();
                    if(tracking)e.renderer.render(true);
                    else {e.renderer.render(false);e.changed();}
                }
                @Override public void onStartTrackingTouch(SeekBar s){tracking=true;}
                @Override public void onStopTrackingTouch(SeekBar s){
                    tracking=false;
                    if(e.current()!=owner)return;
                    e.rememberDraft();
                    e.renderer.render(false);
                    e.changed();
                }
            });
            sync();
        }

        /** Pulls the control state back from the recipe, e.g. after undo, redo or wheel dragging. */
        void sync(){
            int v=Math.max(bar.getMin(),Math.min(bar.getMax(),get.getAsInt()));
            if(bar.getProgress()!=v)bar.setProgress(v);
            value.setText(format(v,style));
            reset.tint(v!=neutral?Editor.ACCENT:Editor.DIM);
            value.setTextColor(v!=neutral?Editor.ACCENT:Editor.SOFT);
        }
    }
}

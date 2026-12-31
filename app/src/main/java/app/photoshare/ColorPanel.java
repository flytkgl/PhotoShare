package app.photoshare;

import android.view.*;
import android.widget.*;
import java.util.HashMap;
import java.util.Map;

/** Light / colour tuning: group chooser, parameter chips and sliders. */
final class ColorPanel {
    private final Editor e;
    int group;
    int adjust;
    int lastLight=Recipe.EXPOSURE,lastColor=Recipe.TEMPERATURE;
    final int[] toolScroll=new int[3];
    HorizontalScrollView toolBar;
    boolean normalReel;
    private final Map<Integer,TextView> toolLabels=new HashMap<>();

    ColorPanel(Editor editor){e=editor;}

    boolean adjusting(){return e.tab==Editor.COLOR && group!=0;}
    boolean whiteBalance(){return adjusting() && adjust==Recipe.TEMPERATURE;}
    int toolBarScroll(){return toolBar==null?0:toolBar.getScrollX();}

    void colorGroups(Recipe p){
        LinearLayout tabs=e.row();
        tabs.setPadding(e.dp(10),0,e.dp(10),0);
        String[] groups={"光影","色彩","曲线"};
        for(int i=0;i<groups.length;i++){
            int target=i+1;
            LinearLayout button=e.row();
            button.setGravity(Gravity.CENTER);
            button.setBackground(e.shape(Editor.PAPER,12,Editor.LINE));
            boolean edited=p.curves.edited();
            if(target!=3){
                edited=false;
                for(int k:StyleSelection.parameters(target))if(p.tune[k]!=0)edited=true;
            }
            button.addView(new Glyph(e,i==2?12:i==0?1:0,edited?Editor.ACCENT:Editor.TEXT),e.lp(19,19));
            e.gap(button,7);
            button.addView(e.label(groups[i],14,Editor.TEXT,true),e.lp(-2,32));
            if(edited){
                View dot=new View(e);
                dot.setBackground(e.shape(Editor.ACCENT,3,0));
                e.gap(button,5);
                button.addView(dot,e.lp(5,5));
            }
            e.action(button,groups[i],()->{
                if(target==3)e.switchTab(Editor.CURVE);
                else startTool(target);
            });
            tabs.addView(button,e.weight(48));
            if(i<2)e.gap(tabs,8);
        }
        e.controls.addView(tabs,e.lp(-1,76));
    }

    void startTool(int target){
        normalReel=e.reelOpen;
        e.reelOpen=false;
        group=target;
        adjust=target==StyleSelection.LIGHT?lastLight:lastColor;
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
        toolScroll[group]=toolBar.getScrollX();
        group=0;
        e.reelOpen=normalReel;
        e.switchTab(Editor.COLOR);
        e.changed();
        e.centerReel();
    }

    void updateToolDots(){
        Recipe p=e.current();
        for(Map.Entry<Integer,TextView> entry:toolLabels.entrySet()){
            int k=entry.getKey();
            boolean wb=k==Recipe.TEMPERATURE;
            boolean edited=p.tune[k]!=0 || (wb&&p.tune[Recipe.TINT]!=0);
            entry.getValue().setText((wb?"白平衡":Recipe.ADJUST[k])+(edited?" ·":""));
        }
    }

    void tuningPanel(Recipe p){
        if(toolBar!=null)toolScroll[group]=toolBar.getScrollX();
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
        updateToolDots();
        bar.post(()->bar.scrollTo(toolScroll[group],0));
    }
}

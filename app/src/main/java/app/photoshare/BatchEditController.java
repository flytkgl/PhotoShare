package app.photoshare;

import android.view.View;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Batch apply / undo state and the "this batch" review reel. */
final class BatchEditController {
    private record Applied(Recipe before,Recipe applied,StyleSelection fields){}

    private final ArrayList<Shot> review=new ArrayList<>();
    private final Map<Shot,Applied> before=new HashMap<>();
    private boolean reviewing,keepExposure;
    private BatchPicker activePicker;

    List<Shot> reel(List<Shot> shots){return reviewing?review:shots;}
    boolean reviewing(){return reviewing;}

    void dismissPicker(){if(activePicker!=null)activePicker.dismiss();}

    /** Opens the picker; the callback lands in {@link #apply}. */
    void chooseTargets(Editor e){
        if(e.session.shots.size()<2){e.toast("没有其他可套用的照片");return;}
        List<Shot> targets=new ArrayList<>(e.session.shots);
        Shot reference=targets.remove(e.session.index);
        BatchPicker picker=new BatchPicker(e,reference,targets,
                (list,fields)->apply(e,reference,list,fields));
        activePicker=picker;
        picker.setOnDismissListener(dialog->activePicker=null);
        picker.show();
        e.small.execute(()->{
            try{
                PhotoRatings.Snapshot ratings=RatingStore.get(e).forAlbum(e.album.id()).snapshot();
                e.ui.post(()->{if(!e.leaving&&picker.isShowing())picker.showRatings(ratings);});
            }catch(RuntimeException ex){
                e.ui.post(()->{if(!e.leaving&&picker.isShowing())e.toast("星级读取失败，请手动选择");});
            }
        });
    }

    void apply(Editor e,Shot reference,List<Shot> targets,StyleSelection fields){
        e.acceptDraft();
        if(e.colorPanel.adjusting())e.beginDraft();
        review.clear();
        review.add(reference);
        review.addAll(targets);
        before.clear();
        for(Shot target:targets){
            Recipe previous=target.committed;
            fields.copy(reference.settings,target.settings);
            EditHistory.commit(target);
            if(previous!=target.committed)
                before.put(target,new Applied(previous,new Recipe(target.committed),fields));
        }
        keepExposure=!fields.tune[Recipe.EXPOSURE];
        reviewing=true;
        e.overlay.setVisibility(View.VISIBLE);
        e.reelOpen=true;
        e.compact();
        e.changed();
        e.centerReel();
        e.showNotice("已套用 "+targets.size()+" 张 · 更新 "+before.size()+" 张");
    }

    void undo(Editor e){
        e.acceptDraft();
        for(Map.Entry<Shot,Applied> entry:before.entrySet()){
            Applied change=entry.getValue();
            EditHistory.undoBatch(entry.getKey(),change.before,change.applied,change.fields);
        }
        before.clear();
        if(e.colorPanel.adjusting())e.beginDraft();
        e.watermarkPanel.restoreLogo(e.current());
        e.updateBatchBar();
        e.panel();
        e.renderer.render(false);
        e.changed();
        e.showNotice("已撤销本次套用，保留后续微调");
    }

    void toggleReview(Editor e){
        reviewing=!reviewing;
        if(reviewing && !review.contains(e.session.currentShot())){
            e.acceptDraft();
            e.select(e.session.shots.indexOf(review.get(0)));
        }
        e.updateBatchBar();
        e.thumbnails();
        e.centerReel();
    }

    void reviewExposure(Editor e){
        e.acceptDraft();
        if(e.tab==Editor.CROP)e.preview.resetZoom();
        if(!e.colorPanel.adjusting())e.colorPanel.normalReel=true;
        if(e.colorPanel.adjusting()&&e.colorPanel.toolBar!=null)
            e.colorPanel.toolScroll[e.colorPanel.group]=e.colorPanel.toolBar.getScrollX();
        e.colorPanel.toolBar=null;
        reviewing=true;
        e.colorPanel.group=StyleSelection.LIGHT;
        e.colorPanel.toolScroll[StyleSelection.LIGHT]=0;
        e.colorPanel.lastLight=e.colorPanel.adjust=Recipe.EXPOSURE;
        e.panelOpen=true;
        e.reelOpen=true;
        e.tab=Editor.COLOR;
        e.compact();
        e.select(e.session.shots.indexOf(review.get(1)));
    }

    void updateBar(Editor e){
        if(e.positionLabel==null)return;
        e.positionLabel.setText(reviewing?(review.indexOf(e.session.currentShot())+1)+" / "+review.size():
                (e.session.index+1)+" / "+e.session.shots.size());
        e.positionLabel.setContentDescription("第 "+(e.session.index+1)+" 张，共 "+e.session.shots.size()+" 张，点击切换照片列表");
        e.batchTools.setVisibility(review.size()<2 || !e.reelOpen?View.GONE:View.VISIBLE);
        e.reviewLabel.setText(reviewing?"全部照片":"查看这组 · "+(review.size()-1));
        e.exposureButton.setVisibility(keepExposure?View.VISIBLE:View.GONE);
        e.undoBatchButton.setVisibility(before.isEmpty()?View.GONE:View.VISIBLE);
    }

    void removed(Shot shot){
        before.remove(shot);
        review.remove(shot);
        if(review.size()<2){
            reviewing=false;
            review.clear();
        }
    }

    void clearReview(){
        reviewing=false;
        review.clear();
    }
}

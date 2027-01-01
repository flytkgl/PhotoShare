package app.photoshare;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;

/** Undo/redo timelines: committed per-photo recipes and live adjustment drafts. */
final class EditHistory {
    private final ArrayDeque<int[]> drafts=new ArrayDeque<>(),redrafts=new ArrayDeque<>();
    private int[] baseline;
    private int historyOffset;

    static void commit(Shot shot){
        if(shot.settings.same(shot.committed))return;
        if(shot.past.size()>=60)shot.past.removeFirst();
        shot.past.addLast(shot.committed);
        shot.committed=new Recipe(shot.settings);
        shot.future.clear();
    }

    static boolean canStep(Shot shot,boolean forward){
        return !(forward?shot.future:shot.past).isEmpty();
    }

    static void step(Shot shot,boolean forward){
        (forward?shot.past:shot.future).addLast(shot.committed);
        shot.committed=(forward?shot.future:shot.past).removeLast();
        shot.settings=new Recipe(shot.committed);
    }

    /** Reverts a batch apply only where each field still holds the value the batch wrote. */
    static void undoBatch(Shot shot,Recipe before,Recipe applied,StyleSelection fields){
        ArrayList<Recipe> timeline=new ArrayList<>(shot.past);
        int cursor=timeline.size();
        timeline.add(shot.committed);
        shot.future.descendingIterator().forEachRemaining(timeline::add);
        int start=timeline.indexOf(before);
        if(start<0 || start+1>=timeline.size())return;
        for(int i=start+1;i<timeline.size();i++)
            fields.revertUnchanged(before,applied,timeline.get(i));
        shot.past.clear();
        shot.future.clear();
        shot.committed=timeline.get(cursor);
        shot.settings=new Recipe(shot.committed);
        for(int i=0;i<cursor;i++)if(!timeline.get(i).same(timeline.get(i+1)))shot.past.addLast(timeline.get(i));
        for(int i=timeline.size()-1;i>cursor;i--)if(!timeline.get(i).same(timeline.get(i-1)))shot.future.addLast(timeline.get(i));
    }

    boolean hasDrafts(){return !drafts.isEmpty();}
    boolean hasRedrafts(){return !redrafts.isEmpty();}
    boolean dirty(Recipe current){return baseline!=null && !Arrays.equals(baseline,current.colorState());}

    void begin(Recipe current){
        historyOffset=0;
        drafts.clear();
        redrafts.clear();
        if(baseline==null)baseline=current.colorState();
    }
    void remember(Recipe current){
        int[] previous=drafts.isEmpty()?baseline:drafts.peekLast();
        int[] state=current.colorState();
        if(Arrays.equals(previous,state))return;
        if(drafts.size()>=60)drafts.removeFirst();
        drafts.addLast(state);
        redrafts.clear();
    }
    /** Steps inside the live adjustment; false means the committed photo timeline should handle it. */
    boolean step(Recipe current,boolean forward){
        ArrayDeque<int[]> from=forward?redrafts:drafts;
        if(from.isEmpty())return false;
        (forward?drafts:redrafts).addLast(from.removeLast());
        current.applyColorState(drafts.isEmpty()?baseline:drafts.peekLast());
        return true;
    }
    boolean blocked(boolean forward){return forward && !drafts.isEmpty();}
    int offset(){return historyOffset;}
    void offset(int delta){historyOffset+=delta;}
    void clearRedrafts(){redrafts.clear();}
    void rebase(Recipe current){baseline=current.colorState();}
    boolean hasBaseline(){return baseline!=null;}
    int[] baseline(){return baseline;}
    void restoreBaseline(int[] saved){baseline=saved!=null && saved.length==Recipe.STATE_SIZE?saved:null;}
    void reset(){
        baseline=null;
        historyOffset=0;
        drafts.clear();
        redrafts.clear();
    }
}

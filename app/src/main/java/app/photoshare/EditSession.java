package app.photoshare;

import java.util.ArrayList;
import java.util.List;

/** Current photo and edit state for one editing session. */
final class EditSession {
    final List<Shot> shots=new ArrayList<>();
    final List<Shot> excluded=new ArrayList<>();
    int index;

    Recipe current(){return shots.isEmpty()?null:shots.get(index).settings;}
    Shot currentShot(){return shots.isEmpty()?null:shots.get(index);}

    int dirtyCount(){
        int count=0;
        for(Shot shot:shots)if(shot.dirty())count++;
        return count;
    }
    boolean empty(){return shots.isEmpty();}
}

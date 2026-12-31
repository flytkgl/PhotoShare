package app.photoshare;

import android.graphics.Bitmap;
import android.net.Uri;
import java.util.ArrayDeque;
import java.util.List;

/** One photo in the editing session. Timelines never keep image copies, only recipes. */
final class Shot {
    final Uri uri;
    final String identity,name;
    final Photo photo;
    Recipe initial=new Recipe();
    Recipe settings=new Recipe();
    Bitmap thumb;
    volatile boolean wanted;
    boolean loading;
    // UI thread only. Null = not analysed, an empty list = no faces found.
    List<Faces.Face> faces;
    Recipe committed=new Recipe();
    final ArrayDeque<Recipe> past=new ArrayDeque<>(),future=new ArrayDeque<>();

    Shot(Uri uri,Photo photo){
        this.uri=uri;
        this.photo=photo;
        identity=photo.ratingKey();
        name=photo.name();
    }
    boolean dirty(){return !settings.same(initial);}
    boolean usesLogo(String key){
        if(settings.logo.equals(key))return true;
        for(Recipe entry:past)if(entry.logo.equals(key))return true;
        for(Recipe entry:future)if(entry.logo.equals(key))return true;
        return false;
    }
}

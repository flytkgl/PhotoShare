package app.photoshare;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.util.Map;
import org.json.JSONException;

/** A camera preset belongs to its destination album, even when multiple FTP sessions overlap. */
final class AutoEdit {
    private static SharedPreferences prefs(Context context){
        return context.getSharedPreferences("camera_presets",Context.MODE_PRIVATE);
    }
    static String selected(Context context,String album){
        return prefs(context).getString(album,null);
    }
    static void choose(Context context,String album,String name){
        // Passing null removes the setting. New albums start disabled.
        prefs(context).edit().putString(album,name).apply();
    }
    static void presetRemoved(Context context,String name){
        SharedPreferences saved=prefs(context);
        SharedPreferences.Editor edit=saved.edit();
        for(Map.Entry<String,?> entry:saved.getAll().entrySet()){
            if(name.equals(entry.getValue()))edit.remove(entry.getKey());
        }
        edit.apply();
    }

    // Called on the FTP transfer thread only after close, byte count validation and final rename.
    static void received(Context context,AlbumStore.Album album,AlbumMedia.Upload upload)
            throws IOException,JSONException {
        String name=selected(context,album.id());
        if(name==null || PhotoNames.format(upload.name())==PhotoNames.Format.RAW)return;
        ColorPresets presets=new ColorPresets(context);
        Recipe style=presets.custom.get(name);
        if(style==null)style=presets.defaults.get(name);
        if(style==null)throw new IOException("预设不存在");
        AlbumStore.Album latest=new AlbumStore(context).find(album.id());
        if(latest==null || !EditStore.folder(latest).equals(EditStore.folder(album)))return;
        String key=upload.sourceId(context.getContentResolver());
        String recipe=style.json();
        EditStore edits=EditStore.get(context);
        if(!edits.enqueueUpload(album,key,recipe))return;
        try{
            EditService.start(context);
        }catch(RuntimeException denied){
            edits.complete(new EditStore.Job(album.id(),EditStore.folder(album),key,recipe),null,
                    "系统未允许后台生成，请在选片页重试");
            throw denied;
        }
    }
}

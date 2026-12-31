package app.photoshare;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class ColorPresets {
    private final SharedPreferences storage;
    private final Context app;
    final Map<String,Recipe> custom=new LinkedHashMap<>();
    final Map<String,Recipe> defaults=new LinkedHashMap<>();

    ColorPresets(Context context){
        app=context.getApplicationContext();
        storage=context.getSharedPreferences("color_presets_v1",Context.MODE_PRIVATE);
        for(Map.Entry<String,?> entry:new TreeMap<>(storage.getAll()).entrySet()){
            try{
                custom.put(entry.getKey(),decode((String)entry.getValue()));
            }catch(JSONException|ClassCastException ignored){
                // Ignore just the damaged entry so other presets are still available.
            }
        }
        Recipe sun=new Recipe();
        sun.tune[Recipe.EXPOSURE]=9;
        sun.tune[Recipe.TEMPERATURE]=14;
        sun.tune[Recipe.HIGHLIGHTS]=-22;
        sun.tune[Recipe.SHADOWS]=20;
        sun.tune[Recipe.VIBRANCE]=9;
        sun.curves.set(Curves.RGB,new int[]{0,7,118,131,255,250});
        defaults.put("日光人像",sun);
        Recipe coast=new Recipe();
        coast.look=3;coast.strength=42;
        coast.tune[Recipe.HIGHLIGHTS]=-37;
        coast.tune[Recipe.CONTRAST]=16;
        coast.curves.set(Curves.BLUE,new int[]{0,9,128,137,255,248});
        defaults.put("海岸",coast);
        Recipe mono=new Recipe();
        mono.tune[Recipe.SATURATION]=-100;
        mono.tune[Recipe.CONTRAST]=14;
        mono.curves.set(Curves.RGB,new int[]{0,8,68,56,188,209,255,252});
        defaults.put("银盐",mono);
    }

    void save(String name,Recipe source) {
        Recipe p=new Recipe();
        p.colorFrom(source);
        p.portraitFrom(source);
        try {
            JSONObject data=encode(p);
            storage.edit().putString(name,data.toString()).apply();
            custom.put(name,p);
        }catch(JSONException e){throw new IllegalStateException(e);}
    }
    void remove(String name){
        storage.edit().remove(name).apply();
        custom.remove(name);
        AutoEdit.presetRemoved(app,name);
    }
    static JSONObject encode(Recipe p) throws JSONException {
            JSONObject data=new JSONObject();
            data.put("look",p.look);
            if(!p.lut.isEmpty())data.put("lut",p.lut);
            data.put("strength",p.strength);
            data.put("tune",new JSONArray(p.tune));
            for(int ch=0;ch<Curves.NAMES.length;ch++)
                data.put("curve"+ch,new JSONArray(p.curves.points(ch)));
            data.put("face",new JSONArray(p.face));
            data.put("faceIndex",p.faceIndex);
        return data;
    }
    static Recipe decode(String json) throws JSONException {
        JSONObject data=new JSONObject(json);
        Recipe p=new Recipe();
        p.look=data.getInt("look");
        p.lut=data.optString("lut","");
        if(!p.lut.isEmpty() && (p.look!=0 || !p.lut.matches("[0-9a-f]{64}")))
            throw new JSONException("LUT");
        p.strength=data.getInt("strength");
        if(p.look<0 || p.look>=Recipe.LOOKS.length || p.strength<0||p.strength>100)
            throw new JSONException("filter");
        JSONArray adjustments=data.getJSONArray("tune");
        for(int j=0;j<p.tune.length;j++){
            int n=adjustments.getInt(j);
            int max=j==Recipe.HUE?180:100;
            if(n< -max||n>max)throw new JSONException("parameter");
            p.tune[j]=n;
        }
        for(int i=0;i<Curves.NAMES.length;i++) {
            JSONArray points=data.getJSONArray("curve"+i);
            int count=points.length();
            if(count<4 || count>64 || count%2!=0)throw new JSONException("curve size");
            int[] xy=new int[count];
            for(int j=0;j<count;j++){
                xy[j]=points.getInt(j);
                if(xy[j]<0 || xy[j]>255 || (j>0&&j%2==0&&xy[j]<=xy[j-2]))
                    throw new JSONException("curve point");
            }
            p.curves.set(i,xy);
        }
        JSONArray face=data.optJSONArray("face");
        if(face!=null){
            if(face.length()!=Recipe.FACE_COUNT)throw new JSONException("portrait");
            for(int i=0;i<Recipe.FACE_COUNT;i++){
                int n=face.getInt(i);
                if(n<0 || n>100)throw new JSONException("portrait");
                p.face[i]=n;
            }
        }
        int auto=data.optInt("faceAuto",0);
        if(auto<0 || auto>100)throw new JSONException("portrait");
        Recipe.foldLegacyAuto(p.face,auto);
        p.faceIndex=Math.max(0,Math.min(7,data.optInt("faceIndex",0)));
        return p;
    }
}

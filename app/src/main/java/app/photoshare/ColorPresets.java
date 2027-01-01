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
        sun.face[Recipe.SMOOTH]=22;
        sun.face[Recipe.WHITEN]=14;
        sun.face[Recipe.ROSY]=8;
        sun.face[Recipe.BRIGHT]=12;
        defaults.put("日光人像",sun);
        Recipe clean=new Recipe();
        clean.look=1;clean.strength=30;
        clean.tune[Recipe.SHADOWS]=10;
        clean.tune[Recipe.VIBRANCE]=6;
        clean.face[Recipe.SMOOTH]=28;
        clean.face[Recipe.WHITEN]=20;
        clean.face[Recipe.ROSY]=12;
        clean.face[Recipe.BLEMISH]=25;
        clean.face[Recipe.BRIGHT]=15;
        clean.face[Recipe.NOSE_HL]=12;
        defaults.put("清透人像",clean);
        Recipe texture=new Recipe();
        texture.tune[Recipe.CONTRAST]=8;
        texture.tune[Recipe.SATURATION]=-6;
        texture.face[Recipe.SMOOTH]=15;
        texture.face[Recipe.CLARITY]=22;
        texture.face[Recipe.NOSE_HL]=20;
        texture.face[Recipe.UNDEREYE]=18;
        texture.face[Recipe.SLIM]=14;
        texture.face[Recipe.CHIN]=12;
        defaults.put("质感人像",texture);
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
        p.beautyFrom(source);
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
            data.put("hsl",new JSONArray(p.hsl));
            data.put("grade",new JSONArray(p.grade));
            data.put("gradeMix",new JSONArray(new int[]{p.blend,p.balance}));
            data.put("face",new JSONArray(p.face));
        return data;
    }
    private static int[] intValues(JSONArray values,int count) throws JSONException {
        if(values.length()!=count)throw new JSONException("int array size");
        int[] result=new int[count];
        for(int i=0;i<count;i++){
            Object value=values.get(i);
            if(!(value instanceof Number))throw new JSONException("int array value");
            double n=((Number)value).doubleValue();
            if(n!=(int)n)throw new JSONException("int array value");
            result[i]=(int)n;
        }
        return result;
    }
    private static int[] portraitValues(JSONArray values,int count) throws JSONException {
        if(values.length()!=count)throw new JSONException("portrait size");
        int[] result=new int[count];
        for(int i=0;i<count;i++){
            Object value=values.get(i);
            if(!(value instanceof Number))throw new JSONException("portrait value");
            double n=((Number)value).doubleValue();
            if(n<0 || n>100 || n!=(int)n)throw new JSONException("portrait value");
            result[i]=(int)n;
        }
        return result;
    }
    // Current presets carry every slot; older presets stop at the legacy count and pad with zeroes.
    private static int[] faceValues(JSONArray values) throws JSONException {
        int length=values.length();
        if(length!=Recipe.FACE_COUNT && length!=Recipe.LEGACY_FACE_COUNT)throw new JSONException("portrait size");
        int[] result=new int[Recipe.FACE_COUNT];
        for(int i=0;i<length;i++){
            Object value=values.get(i);
            if(!(value instanceof Number))throw new JSONException("portrait value");
            double n=((Number)value).doubleValue();
            if(n<0 || n>100 || n!=(int)n)throw new JSONException("portrait value");
            result[i]=(int)n;
        }
        return result;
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
        if(data.has("hsl")){
            int[] values=intValues(data.getJSONArray("hsl"),p.hsl.length);
            for(int n:values)if(n<-100 || n>100)throw new JSONException("color band");
            p.hsl=values;
        }
        if(data.has("grade")){
            int[] values=intValues(data.getJSONArray("grade"),p.grade.length);
            for(int j=0;j<values.length;j++){
                boolean hue=j%3==Recipe.GRADE_H, sat=j%3==Recipe.GRADE_S;
                if(hue && (values[j]<0 || values[j]>360))throw new JSONException("grade wheel");
                if(sat && (values[j]<0 || values[j]>100))throw new JSONException("grade wheel");
                if(!hue && !sat && (values[j]<-100 || values[j]>100))throw new JSONException("grade wheel");
            }
            p.grade=values;
        }
        if(data.has("gradeMix")){
            int[] values=intValues(data.getJSONArray("gradeMix"),2);
            if(values[0]<0 || values[0]>100 || values[1]<-100 || values[1]>100)
                throw new JSONException("grade mix");
            p.blend=values[0];
            p.balance=values[1];
        }
        if(data.has("face")){
            p.face=faceValues(data.getJSONArray("face"));
        }else if(data.has("portrait")){
            p.face=Recipe.fromLegacyPortrait(portraitValues(data.getJSONArray("portrait"),4));
        }
        int auto=data.optInt("faceAuto",0);
        if(auto<0 || auto>100)throw new JSONException("portrait");
        Recipe.foldLegacyAuto(p.face,auto);
        return p;
    }
}

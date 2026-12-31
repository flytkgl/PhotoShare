package app.photoshare;

import android.graphics.*;
import android.os.Bundle;

final class Recipe {
    static final String[] LOOKS={"原图","清透","暖阳","青橙","胶片","冷调","黑白","褪色"};
    static final int EXPOSURE=0,CONTRAST=1,HIGHLIGHTS=2,SHADOWS=3,MIDTONES=4,WHITES=5,BLACKS=6;
    static final int TEMPERATURE=7,TINT=8,SATURATION=9,VIBRANCE=10,HUE=11;
    static final String[] ADJUST={"曝光","对比度","高光","阴影","中间调","白场","黑场",
            "色温","色调","饱和度","自然饱和度","色相"};
    static final String[] TIPS={"降低曝光  ·  提高曝光","柔和  ·  强烈","压低高光  ·  提亮高光",
            "加深阴影  ·  提亮阴影","压暗中间调  ·  提亮中间调","降低白场  ·  提升白场",
            "加深黑场  ·  抬高黑场","偏冷  ·  偏暖","偏绿  ·  偏洋红","降低饱和度  ·  提高饱和度",
            "优先调整低饱和度区域","左右移动旋转色相"};
    static final String[] RATIOS={"自由","原比例","1:1","3:4","4:5","2:3","16:9","9:16"};
    static final float[] ASPECT={0,0,1,.75f,.8f,2f/3,16f/9,9f/16};
    int look, strength=75;
    String lut="";
    boolean hasFilter(){return look!=0 || !lut.isEmpty();}
    boolean filterEdited(){return hasFilter() && strength>0;}
    boolean sameFilter(Recipe other){
        return look==other.look && strength==other.strength && lut.equals(other.lut);
    }
    void filterFrom(Recipe other){
        look=other.look;
        strength=other.strength;
        lut=other.lut;
    }
    int[] tune=new int[ADJUST.length];
    Curves curves=new Curves();
    int turns, ratio;
    float angle;
    RectF crop=new RectF(0,0,1,1);
    String label="FRAME";
    String logo="";
    boolean mark, dark;
    int size=24, opacity=80;
    float wx=1,wy=1;

    Recipe() {}
    Recipe(Recipe other) {
        style(other);
        crop.set(other.crop);
        turns=other.turns;
        ratio=other.ratio;
        angle=other.angle;
    }
    void colorFrom(Recipe other) {
        filterFrom(other);
        tune=other.tune.clone();
        curves=new Curves(other.curves);
    }
    void style(Recipe other) {
        colorFrom(other);
        watermarkFrom(other);
    }
    void watermarkFrom(Recipe other) {
        label=other.label;
        logo=other.logo;
        mark=other.mark;
        dark=other.dark;
        size=other.size;
        opacity=other.opacity;
        wx=other.wx;
        wy=other.wy;
    }
    boolean sameColor(Recipe other) {
        return sameFilter(other) &&
                java.util.Arrays.equals(tune,other.tune) && curves.same(other.curves);
    }
    boolean same(Recipe other) {
        return sameColor(other) &&
                turns==other.turns && ratio==other.ratio && angle==other.angle && crop.equals(other.crop) &&
                sameWatermark(other);
    }
    boolean sameWatermark(Recipe other){
        return label.equals(other.label) && logo.equals(other.logo) && mark==other.mark &&
                dark==other.dark && size==other.size && opacity==other.opacity && wx==other.wx && wy==other.wy;
    }
    boolean colorChanged() {
        if(filterEdited()) return true;
        for(int v:tune) if(v!=0) return true;
        return curves.edited();
    }
    boolean edited() {
        return colorChanged() || mark || turns!=0 || angle!=0 || !crop.equals(new RectF(0,0,1,1));
    }
    String json() throws org.json.JSONException {
        return ColorPresets.encode(this).put("frame",new org.json.JSONArray(
                new float[]{turns,ratio,angle,crop.left,crop.top,crop.right,crop.bottom,wx,wy}))
                .put("label",label).put("logo",logo).put("mark",mark).put("dark",dark)
                .put("size",size).put("opacity",opacity).toString();
    }
    static Recipe parse(String value) throws org.json.JSONException {
        if(value==null)return new Recipe();
        Recipe p=ColorPresets.decode(value);
        org.json.JSONObject json=new org.json.JSONObject(value);
        org.json.JSONArray a=json.getJSONArray("frame");
        p.turns=a.getInt(0);p.ratio=a.getInt(1);p.angle=(float)a.getDouble(2);
        p.crop.set((float)a.getDouble(3),(float)a.getDouble(4),(float)a.getDouble(5),(float)a.getDouble(6));
        p.wx=(float)a.getDouble(7);p.wy=(float)a.getDouble(8);
        p.label=json.getString("label");p.logo=json.getString("logo");
        p.mark=json.getBoolean("mark");p.dark=json.getBoolean("dark");
        p.size=json.getInt("size");p.opacity=json.getInt("opacity");
        return p;
    }

    Bundle save() {
        Bundle state=new Bundle();
        state.putIntArray("settings",new int[]{look,strength,turns,ratio,size,opacity});
        state.putString("lut",lut);
        state.putIntArray("tune",tune);
        curves.save(state);
        state.putFloatArray("frame",new float[]{angle,wx,wy});
        state.putParcelable("crop",new RectF(crop));
        state.putString("label",label);
        state.putString("logo",logo);
        state.putBoolean("mark",mark);
        state.putBoolean("dark",dark);
        return state;
    }
    Recipe(Bundle state) {
        lut=state.getString("lut","");
        int[] values=state.getIntArray("settings");
        look=values[0];strength=values[1];turns=values[2];ratio=values[3];
        size=values[4];opacity=values[5];
        int[] saved=state.getIntArray("tune");
        if(saved.length==6) {
            System.arraycopy(saved,0,tune,0,4);
            tune[TEMPERATURE]=saved[4];
            tune[SATURATION]=saved[5];
        } else tune=saved;
        curves=new Curves(state);
        float[] frame=state.getFloatArray("frame");
        angle=frame[0];wx=frame[1];wy=frame[2];
        crop=state.getParcelable("crop");
        label=state.getString("label");
        logo=state.getString("logo");
        mark=state.getBoolean("mark");
        dark=state.getBoolean("dark");
    }
    // A centered, rotated safe frame keeps empty corners out of both the preview and export.
    static final class Frame {
        final float w,h,degrees;
        final RectF rect;
        Frame(Recipe p, float iw, float ih) {
            degrees=p.turns*90+p.angle;
            float a=p.turns%2==0?iw:ih, b=p.turns%2==0?ih:iw;
            double radians=Math.toRadians(Math.abs(p.angle));
            double c=Math.cos(radians),s=Math.sin(radians);
            float fit=(float)Math.min(a/(a*c+b*s),b/(a*s+b*c));
            w=a*fit;
            h=b*fit;
            rect=new RectF(p.crop.left*w,p.crop.top*h,p.crop.right*w,p.crop.bottom*h);
        }
        Matrix map(Bitmap source, RectF area,RectF target) {
            Matrix m=new Matrix();
            m.setTranslate(-source.getWidth()/2f,-source.getHeight()/2f);
            m.postRotate(degrees);
            m.postTranslate(w/2-area.left,h/2-area.top);
            m.postScale(target.width()/area.width(),target.height()/area.height());
            m.postTranslate(target.left,target.top);
            return m;
        }
    }
    float aspect(float w,float h) {
        if (ratio==1) return turns%2==0?w/h:h/w;
        return ASPECT[ratio];
    }
    void fit(float w,float h) {
        float a=aspect(w,h);
        crop.set(0,0,1,1);
        if(a<=0) return;
        Frame frame=new Frame(this,w,h);
        float unit=a*frame.h/frame.w;
        float halfW=.5f*Math.min(1,unit),halfH=.5f*Math.min(1,1/unit);
        crop.set(.5f-halfW,.5f-halfH,.5f+halfW,.5f+halfH);
    }
    RectF watermark(Canvas canvas, RectF area, Bitmap image) {
        if (!mark) return null;
        Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        float shortSide=Math.min(area.width(),area.height());
        float pad=shortSide*.034f;
        boolean png=!logo.isEmpty();
        if(png && image==null) return null;
        float w,h;
        if(png) {
            w=area.width()*size*.01f;
            h=w*image.getHeight()/image.getWidth();
        } else {
            pen.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            pen.setTextSize(shortSide*size*.00165f);
            pen.setLetterSpacing(.06f);
            w=pen.measureText(label);
            h=pen.descent()-pen.ascent();
        }
        if(w<=0 || h<=0) return null;
        float f=Math.min(1,Math.min((area.width()-2*pad)/w,(area.height()-2*pad)/h));
        w*=f;
        h*=f;
        float left=area.left+pad+wx*(area.width()-2*pad-w);
        float top=area.top+pad+wy*(area.height()-2*pad-h);
        RectF box=new RectF(left,top,left+w,top+h);
        pen.setColor(dark?Color.BLACK:Color.WHITE);
        pen.setAlpha(Math.round(opacity*2.55f));
        if(png) canvas.drawBitmap(image,null,box,pen);
        else {
            pen.setTextSize(pen.getTextSize()*f);
            if(!dark) pen.setShadowLayer(shortSide*.002f,0,shortSide*.001f,0x60000000);
            canvas.drawText(label,left,top-pen.ascent(),pen);
        }
        return box;
    }
}

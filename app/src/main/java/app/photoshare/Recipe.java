package app.photoshare;

import android.graphics.*;
import android.os.Bundle;
import java.util.List;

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
    // Per-band HSL (hue/saturation/luminance, -100..100) and four grading wheels (hue 0..360,
    // saturation 0..100, luminance -100..100). Blend and balance shape the tonal masks.
    static final int HSL_BANDS=8, GRADE_WHEELS=4, GRADE_H=0, GRADE_S=1, GRADE_L=2;
    static final String[] HSL_NAMES={"红","橙","黄","绿","青","蓝","紫","洋红"};
    static final String[] GRADE_NAMES={"阴影","中间调","高光","全局"};
    static final int STATE_SIZE=ADJUST.length+HSL_BANDS*3+GRADE_WHEELS*3+2;
    int[] hsl=new int[HSL_BANDS*3];
    int[] grade=new int[GRADE_WHEELS*3];
    int blend=50,balance=0;
    boolean hslEdited(){
        for(int value:hsl)if(value!=0)return true;
        return false;
    }
    boolean gradeEdited(){
        for(int i=0;i<GRADE_WHEELS;i++)if(grade[i*3+1]!=0 || grade[i*3+2]!=0)return true;
        return false;
    }
    boolean advancedEdited(){return hslEdited() || gradeEdited();}
    boolean hasTone(){
        for(int value:tune)if(value!=0)return true;
        return curves.edited() || advancedEdited();
    }
    /** Live undo snapshots cover every color field edited by the sliders, not only tune. */
    int[] colorState(){
        int[] state=new int[STATE_SIZE];
        System.arraycopy(tune,0,state,0,tune.length);
        System.arraycopy(hsl,0,state,tune.length,hsl.length);
        System.arraycopy(grade,0,state,tune.length+hsl.length,grade.length);
        state[STATE_SIZE-2]=blend;state[STATE_SIZE-1]=balance;
        return state;
    }
    void applyColorState(int[] state){
        if(state==null || state.length!=STATE_SIZE)return;
        System.arraycopy(state,0,tune,0,tune.length);
        System.arraycopy(state,tune.length,hsl,0,hsl.length);
        System.arraycopy(state,tune.length+hsl.length,grade,0,grade.length);
        blend=state[STATE_SIZE-2];balance=state[STATE_SIZE-1];
    }
    int turns, ratio;
    float angle;
    RectF crop=new RectF(0,0,1,1);
    String logo="";
    boolean mark;
    int size=24, opacity=80;
    // Field bitmask for the EXIF capture-parameter watermark, ignored while logo is an image key.
    int exif=ExifWatermark.DEFAULT;
    float wx=1,wy=1;
    // Portrait: skin texture first, then local features and liquify. Index order is shared by UI and presets.
    static final int SMOOTH=0,WHITEN=1,ROSY=2,CLARITY=3,SLIM=4,EYES=5,NOSE=6,BRIGHT=7,TEETH=8,
            BLEMISH=9,UNDEREYE=10,NOSE_HL=11,CHIN=12,LIP=13;
    static final String[] FACE_NAMES={"磨皮","美白","红润","清晰","瘦脸","大眼","瘦鼻","亮眼","白牙",
            "祛斑","去黑眼圈","鼻影","下巴","唇色"};
    static final String[] FACE_TIPS={"柔化肤质  ·  保留边缘","提亮肤色  ·  减淡暗沉","增加好气色  ·  自然红润",
            "还原纹理  ·  强化细节","收窄脸颊轮廓","放大双眼","收窄鼻翼","提亮眼神  ·  减淡黑眼圈",
            "淡化牙黄","淡化痘痘与斑点","提亮眼周  ·  淡化黑眼圈","鼻梁提亮  ·  两侧修容",
            "收窄下颌  ·  下巴更立体","提升唇部气色"};
    /** Slots written by v2.6 and earlier; later additions sit after them so old presets only need zero padding. */
    static final int LEGACY_FACE_COUNT=9;
    static final int FACE_COUNT=FACE_NAMES.length;
    // Weights of the removed one-tap slider; kept to fold old presets and saved states into manual values.
    private static final int[] LEGACY_AUTO={55,32,24,14,36,34,26,30,26};
    int[] face=new int[FACE_COUNT];
    int faceIndex;
    // Only a point on this particular source photo, never copied with a preset.
    private float faceX=-1,faceY=-1;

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
        hsl=other.hsl.clone();
        grade=other.grade.clone();
        blend=other.blend;
        balance=other.balance;
    }
    void style(Recipe other) {
        colorFrom(other);
        watermarkFrom(other);
        portraitFrom(other);
    }
    void portraitFrom(Recipe other) {
        face=other.face.clone();
        targetFrom(other);
    }
    void targetFrom(Recipe other){
        faceIndex=other.faceIndex;
        faceX=other.faceX;
        faceY=other.faceY;
    }
    void selectFace(int index,Faces.Face target){
        faceIndex=index;
        faceX=target.centerX();
        faceY=target.centerY();
    }
    Faces.Face targetFace(List<Faces.Face> list){
        if(list==null||list.isEmpty())return null;
        if(faceX<0)return faceIndex<list.size()?list.get(faceIndex):null;
        // Adding a newly detected person may reorder the list. Never switch to a bystander.
        Faces.Face match=null;
        float best=.25f;
        for(Faces.Face candidate:list){
            float dx=(candidate.centerX()-faceX)/candidate.width();
            float dy=(candidate.centerY()-faceY)/candidate.height();
            float distance=dx*dx+dy*dy;
            if(distance<best){best=distance;match=candidate;}
        }
        return match;
    }
    void beautyFrom(Recipe other){face=other.face.clone();}
    boolean sameBeauty(Recipe other){return java.util.Arrays.equals(face,other.face);}
    boolean samePortrait(Recipe other){
        return sameBeauty(other) && (!featuresEdited() ||
                (faceIndex==other.faceIndex && faceX==other.faceX && faceY==other.faceY));
    }
    boolean featuresEdited(){
        for(int k=SLIM;k<FACE_COUNT;k++)if(k!=BLEMISH && face[k]!=0)return true;
        return false;
    }
    /** Skin-texture sliders: they read facial skin from segmentation, so side faces get them too. */
    boolean skinEdited(){
        return face[SMOOTH]>0||face[WHITEN]>0||face[ROSY]>0||face[CLARITY]>0||face[BLEMISH]>0;
    }
    static int[] fromLegacyPortrait(int[] old){
        int[] face=new int[FACE_COUNT];
        face[SMOOTH]=old[0];face[WHITEN]=old[1];face[ROSY]=old[2];face[BRIGHT]=old[3];
        return face;
    }
    boolean faceEdited(){
        for(int value:face)if(value!=0)return true;
        return false;
    }
    /** Legacy one-tap value folded into manual slots, each clipped to the slider range. */
    static void foldLegacyAuto(int[] face,int auto){
        if(auto<=0)return;
        for(int i=0;i<Math.min(FACE_COUNT,LEGACY_AUTO.length);i++)
            face[i]=Math.min(100,Math.max(0,face[i])+Math.round(auto*LEGACY_AUTO[i]/100f));
    }
    void watermarkFrom(Recipe other) {
        logo=other.logo;
        mark=other.mark;
        size=other.size;
        opacity=other.opacity;
        exif=other.exif;
        wx=other.wx;
        wy=other.wy;
    }
    boolean sameColor(Recipe other) {
        return sameFilter(other) &&
                java.util.Arrays.equals(tune,other.tune) && curves.same(other.curves) &&
                java.util.Arrays.equals(hsl,other.hsl) && java.util.Arrays.equals(grade,other.grade) &&
                blend==other.blend && balance==other.balance;
    }
    boolean same(Recipe other) {
        return sameColor(other) &&
                turns==other.turns && ratio==other.ratio && angle==other.angle && crop.equals(other.crop) &&
                sameWatermark(other) && samePortrait(other);
    }
    boolean sameWatermark(Recipe other){
        return logo.equals(other.logo) && mark==other.mark &&
                size==other.size && opacity==other.opacity && exif==other.exif && wx==other.wx && wy==other.wy;
    }
    boolean colorChanged() {
        if(filterEdited()) return true;
        for(int v:tune) if(v!=0) return true;
        return curves.edited() || advancedEdited();
    }
    boolean edited() {
        return colorChanged() || mark || turns!=0 || angle!=0 || !crop.equals(new RectF(0,0,1,1)) || faceEdited();
    }
    String json() throws org.json.JSONException {
        org.json.JSONObject result=ColorPresets.encode(this).put("faceIndex",faceIndex);
        if(faceX>=0 && featuresEdited())result.put("faceX",faceX).put("faceY",faceY);
        return result.put("frame",new org.json.JSONArray(
                new float[]{turns,ratio,angle,crop.left,crop.top,crop.right,crop.bottom,wx,wy}))
                .put("logo",logo).put("mark",mark)
                .put("size",size).put("opacity",opacity).put("exif",exif).toString();
    }
    static Recipe parse(String value) throws org.json.JSONException {
        if(value==null)return new Recipe();
        Recipe p=ColorPresets.decode(value);
        org.json.JSONObject json=new org.json.JSONObject(value);
        p.faceIndex=Math.max(0,Math.min(7,json.optInt("faceIndex",0)));
        if(json.has("faceX")){
            p.faceX=(float)json.getDouble("faceX");
            p.faceY=(float)json.getDouble("faceY");
            if(!(p.faceX>=0&&p.faceX<=1&&p.faceY>=0&&p.faceY<=1))
                throw new org.json.JSONException("face position");
        }
        org.json.JSONArray a=json.getJSONArray("frame");
        p.turns=a.getInt(0);p.ratio=a.getInt(1);p.angle=(float)a.getDouble(2);
        p.crop.set((float)a.getDouble(3),(float)a.getDouble(4),(float)a.getDouble(5),(float)a.getDouble(6));
        p.wx=(float)a.getDouble(7);p.wy=(float)a.getDouble(8);
        p.logo=json.optString("logo","");
        p.mark=json.optBoolean("mark",false) && !p.logo.isEmpty();
        p.size=json.optInt("size",24);p.opacity=json.optInt("opacity",80);
        p.exif=json.optInt("exif",ExifWatermark.DEFAULT);
        if(p.exif==0 || (p.exif&~ExifWatermark.ALL)!=0)p.exif=ExifWatermark.DEFAULT;
        if(p.size<5 || p.size>80 || p.opacity<0 || p.opacity>100)throw new org.json.JSONException("watermark");
        return p;
    }

    Bundle save() {
        Bundle state=new Bundle();
        state.putIntArray("settings",new int[]{look,strength,turns,ratio,size,opacity});
        state.putString("lut",lut);
        state.putIntArray("tune",tune);
        curves.save(state);
        state.putIntArray("hsl",hsl.clone());
        state.putIntArray("grade",grade.clone());
        state.putIntArray("gradeMix",new int[]{blend,balance});
        state.putFloatArray("frame",new float[]{angle,wx,wy});
        state.putParcelable("crop",new RectF(crop));
        state.putString("logo",logo);
        state.putBoolean("mark",mark);
        state.putIntArray("face",face.clone());
        state.putFloat("faceX",faceX);
        state.putFloat("faceY",faceY);
        // Same layout as before: the first slot used to hold the one-tap value and is now always 0.
        state.putIntArray("faceState",new int[]{0,faceIndex});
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
        int[] savedHsl=state.getIntArray("hsl");
        if(savedHsl!=null && savedHsl.length==hsl.length)hsl=savedHsl;
        int[] savedGrade=state.getIntArray("grade");
        if(savedGrade!=null && savedGrade.length==grade.length)grade=savedGrade;
        int[] savedMix=state.getIntArray("gradeMix");
        if(savedMix!=null && savedMix.length==2){
            blend=Math.max(0,Math.min(100,savedMix[0]));
            balance=Math.max(-100,Math.min(100,savedMix[1]));
        }
        float[] frame=state.getFloatArray("frame");
        angle=frame[0];wx=frame[1];wy=frame[2];
        crop=state.getParcelable("crop");
        logo=state.getString("logo","");
        mark=state.getBoolean("mark",false) && !logo.isEmpty();
        int[] savedFace=state.getIntArray("face");
        if(savedFace!=null && (savedFace.length==FACE_COUNT || savedFace.length==LEGACY_FACE_COUNT)){
            face=new int[FACE_COUNT];
            System.arraycopy(savedFace,0,face,0,Math.min(savedFace.length,FACE_COUNT));
        } else {
            int[] old=state.getIntArray("portrait");
            if(old!=null&&old.length==4)face=fromLegacyPortrait(old);
        }
        faceX=state.getFloat("faceX",-1);
        faceY=state.getFloat("faceY",-1);
        int[] faceState=state.getIntArray("faceState");
        if(faceState!=null && faceState.length==2){
            foldLegacyAuto(face,Math.max(0,Math.min(100,faceState[0])));
            faceIndex=Math.max(0,faceState[1]);
        }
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
    // Image watermark only: the mark is a bitmap referenced by key, never text.
    RectF watermark(Canvas canvas, RectF area, Bitmap image, String[] exifLines) {
        if (!mark || logo.isEmpty()) return null;
        if (ExifWatermark.is(logo)) return exifText(canvas, area, exifLines);
        if (image==null || image.getWidth()<=0 || image.getHeight()<=0) return null;
        Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        float shortSide=Math.min(area.width(),area.height());
        float pad=shortSide*.034f;
        float w=area.width()*size*.01f;
        float h=w*image.getHeight()/image.getWidth();
        if(w<=0 || h<=0) return null;
        float f=Math.min(1,Math.min((area.width()-2*pad)/w,(area.height()-2*pad)/h));
        w*=f;
        h*=f;
        float left=area.left+pad+wx*(area.width()-2*pad-w);
        float top=area.top+pad+wy*(area.height()-2*pad-h);
        RectF box=new RectF(left,top,left+w,top+h);
        pen.setAlpha(Math.round(opacity*2.55f));
        canvas.drawBitmap(image,null,box,pen);
        return box;
    }

    /**
     * Capture-parameter watermark: up to two lines of white text with a thin dark outline,
     * scaled by the shared size slider and placed by the shared position grid. Lines align
     * to the chosen side, so right-corner placement stays flush.
     */
    private RectF exifText(Canvas canvas, RectF area, String[] lines) {
        if (lines==null || lines.length==0) return null;
        float shortSide=Math.min(area.width(),area.height());
        float pad=shortSide*.034f;
        Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
        pen.setTextSize(Math.max(9f,shortSide*.021f*size/24f));
        float lead=pen.getTextSize()*1.32f, w=0;
        for(String line:lines) w=Math.max(w,pen.measureText(line));
        float h=lead*lines.length;
        float f=Math.min(1,Math.min((area.width()-2*pad)/w,(area.height()-2*pad)/h));
        if(f<1){
            pen.setTextSize(pen.getTextSize()*f);
            lead*=f; w*=f; h*=f;
        }
        float left=area.left+pad+wx*(area.width()-2*pad-w);
        float top=area.top+pad+wy*(area.height()-2*pad-h);
        pen.setColor(0xffffffff);
        pen.setAlpha(Math.round(opacity*2.55f));
        Paint edge=new Paint(pen);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(1f,pen.getTextSize()*.09f));
        edge.setColor(0xff171a1f);
        float y=top+pen.getTextSize()*.85f;
        for(String line:lines){
            float x=wx<.25f?left:wx>.75f?left+w-pen.measureText(line)
                    :left+(w-pen.measureText(line))/2f;
            canvas.drawText(line,x,y,edge);
            canvas.drawText(line,x,y,pen);
            y+=lead;
        }
        return new RectF(left,top,left+w,top+h);
    }
}

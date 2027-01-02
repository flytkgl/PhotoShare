package app.photoshare;

import android.graphics.Bitmap;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class GradeTest {
    private static int r(int rgb){return rgb>>16&255;}
    private static int g(int rgb){return rgb>>8&255;}
    private static int b(int rgb){return rgb&255;}

    @Test public void bakesOnlyWhenActive(){
        Recipe p=new Recipe();
        assertNull(Grade.bake(p));
        assertFalse(p.colorChanged());
        p.grade[3*3+1]=30;
        assertTrue(p.colorChanged());
        assertTrue(Grade.active(p));
        assertNotNull(Grade.bake(p));
        p.grade[3*3+1]=0;
        p.grade[3*3]=120; // hue alone with no saturation or luminance does nothing
        assertFalse(p.gradeEdited());
        assertNull(Grade.bake(p));
    }

    @Test public void redBandSaturationGreysRedAndLeavesBlue(){
        Recipe p=new Recipe();
        p.hsl[1]=-100;
        Grade.Table table=Grade.bake(p);
        int red=table.map(255,0,0);
        assertEquals(128,r(red),3);
        assertEquals(128,g(red),3);
        assertEquals(128,b(red),3);
        int blue=table.map(0,0,255);
        assertEquals(0,r(blue),2);
        assertEquals(0,g(blue),2);
        assertEquals(255,b(blue),2);
    }

    @Test public void hueBandRotatesOnlyThatRange(){
        Recipe p=new Recipe();
        p.hsl[0]=100;
        int orange=Grade.bake(p).map(255,0,0);
        assertTrue(r(orange)>240);
        assertTrue(g(orange)>100 && g(orange)<160);
        assertEquals(0,b(orange),2);
    }

    @Test public void globalWheelTintsNeutralsAndShadowWheelStaysDark(){
        Recipe p=new Recipe();
        p.grade[3*3]=30;p.grade[3*3+1]=100;
        int warm=Grade.bake(p).map(128,128,128);
        assertTrue(r(warm)>b(warm)+10);

        Recipe shadows=new Recipe();
        shadows.grade[0]=240;shadows.grade[1]=100;
        Grade.Table table=Grade.bake(shadows);
        int dark=table.map(48,48,48);
        assertTrue(b(dark)>r(dark)+4);
        int bright=table.map(250,250,250);
        assertEquals(250,r(bright),1);
        assertEquals(250,g(bright),1);
        assertEquals(250,b(bright),1);
    }

    @Test public void luminanceWheelLiftsAndLowersTones(){
        Recipe down=new Recipe();
        down.grade[3*3+2]=-100;
        assertTrue(r(Grade.bake(down).map(128,128,128))<110);
        Recipe up=new Recipe();
        up.grade[3*3+2]=100;
        assertTrue(r(Grade.bake(up).map(128,128,128))>146);
    }

    @Test public void tonalWeightsPartitionAndRespondToBlendingAndBalance(){
        for(float blend:new float[]{0,.5f,1})
            for(int i=0;i<=10;i++){
                float[] w=Grade.weights(i/10f,blend,0);
                assertEquals(1f,w[0]+w[1]+w[2],1e-4f);
                assertTrue(w[0]>=0 && w[1]>=0 && w[2]>=0);
            }
        float[] pivot=Grade.weights(.5f,.5f,0);
        assertTrue(pivot[1]>pivot[0] && pivot[1]>pivot[2]);
        float[] dark=Grade.weights(.4f,.5f,-1), light=Grade.weights(.4f,.5f,1);
        assertTrue(dark[0]>light[0]);
        // Widening the blending range spreads shadow influence further into the midtones.
        float narrow=Grade.weights(.4f,0,0)[0], wide=Grade.weights(.4f,1,0)[0];
        assertTrue(wide>narrow);
    }

    @Test public void recipeRoundTripPreservesAdvancedColor() throws Exception {
        Recipe p=new Recipe();
        p.hsl[0]=40;p.hsl[5]=-25;p.hsl[23]=15;
        p.grade[0]=120;p.grade[1]=60;p.grade[2]=-20;
        p.grade[3*3]=300;p.grade[3*3+1]=35;p.grade[3*3+2]=10;
        p.blend=70;p.balance=-30;
        Recipe parsed=Recipe.parse(p.json());
        assertArrayEquals(p.hsl,parsed.hsl);
        assertArrayEquals(p.grade,parsed.grade);
        assertEquals(70,parsed.blend);
        assertEquals(-30,parsed.balance);
        assertTrue(p.sameColor(parsed));
        Recipe saved=new Recipe(p.save());
        assertArrayEquals(p.hsl,saved.hsl);
        assertArrayEquals(p.grade,saved.grade);
        assertEquals(70,saved.blend);
        assertEquals(-30,saved.balance);
        Recipe copy=new Recipe();
        copy.colorFrom(p);
        assertTrue(copy.sameColor(p));

        JSONObject legacy=new JSONObject(ColorPresets.encode(new Recipe()).toString());
        legacy.remove("hsl");legacy.remove("grade");legacy.remove("gradeMix");
        Recipe old=ColorPresets.decode(legacy.toString());
        assertArrayEquals(new int[Recipe.HSL_BANDS*3],old.hsl);
        assertArrayEquals(new int[Recipe.GRADE_WHEELS*3],old.grade);
        assertEquals(50,old.blend);
        assertEquals(0,old.balance);
        assertTrue(new Recipe().sameColor(old));
    }

    @Test public void rejectsOutOfRangeAdvancedColor() throws Exception {
        JSONObject mix=new JSONObject(new Recipe().json());
        mix.put("gradeMix",new JSONArray(new int[]{50,120}));
        try{ColorPresets.decode(mix.toString());fail("balance must be -100..100");}catch(JSONException expected){}
        int[] badHsl=new int[Recipe.HSL_BANDS*3];
        badHsl[0]=101;
        JSONObject hsl=new JSONObject(new Recipe().json());
        hsl.put("hsl",new JSONArray(badHsl));
        try{ColorPresets.decode(hsl.toString());fail("band value must be -100..100");}catch(JSONException expected){}
        int[] badGrade=new int[Recipe.GRADE_WHEELS*3];
        badGrade[0]=361;
        JSONObject grade=new JSONObject(new Recipe().json());
        grade.put("grade",new JSONArray(badGrade));
        try{ColorPresets.decode(grade.toString());fail("wheel hue must be 0..360");}catch(JSONException expected){}
    }

    @Test public void batchCopiesAndRevertsAdvancedColor(){
        Recipe reference=new Recipe();
        reference.hsl[3]=55;
        reference.grade[4]=70;
        reference.blend=65;
        reference.balance=-15;
        StyleSelection fields=new StyleSelection(reference);
        assertTrue(fields.hsl);
        assertTrue(fields.grading);
        assertFalse(fields.empty());
        assertTrue(fields.summary().contains("分色"));
        assertTrue(fields.summary().contains("分级"));

        Recipe target=new Recipe();
        target.hsl[0]=10;
        target.grade[3]=44;
        target.blend=20;
        target.balance=30;
        fields.copy(reference,target);
        assertArrayEquals(reference.hsl,target.hsl);
        assertArrayEquals(reference.grade,target.grade);
        assertEquals(65,target.blend);
        assertEquals(-15,target.balance);

        Recipe before=new Recipe();
        Recipe applied=new Recipe();
        fields.copy(reference,applied);
        Recipe unchanged=new Recipe(applied);
        fields.revertUnchanged(before,applied,unchanged);
        assertArrayEquals(before.hsl,unchanged.hsl);
        assertArrayEquals(before.grade,unchanged.grade);
        assertEquals(50,unchanged.blend);
        assertEquals(0,unchanged.balance);
        Recipe tweaked=new Recipe(applied);
        tweaked.hsl[1]=7;
        fields.revertUnchanged(before,applied,tweaked);
        assertEquals(7,tweaked.hsl[1]);
        assertArrayEquals(before.grade,tweaked.grade);
    }

    @Test public void liveHistorySnapshotsAllColorFields(){
        Recipe p=new Recipe();
        EditHistory history=new EditHistory();
        history.begin(p);
        assertFalse(history.dirty(p));
        p.hsl[0]=25;
        assertTrue(history.dirty(p));
        history.remember(p);
        Recipe next=new Recipe(p);
        next.grade[1]=40;
        next.blend=80;
        assertTrue(history.dirty(next));
        history.remember(next);
        assertTrue(history.step(next,false));
        assertEquals(0,next.grade[1]);
        assertEquals(50,next.blend);
        assertEquals(25,next.hsl[0]);
        assertTrue(history.step(next,true));
        assertEquals(40,next.grade[1]);
        assertEquals(80,next.blend);
        assertEquals(25,next.hsl[0]);
    }

    @Test public void tonePipelineAppliesBakedGrade(){
        Recipe p=new Recipe();
        p.hsl[0]=100;
        Bitmap bitmap=Bitmap.createBitmap(3,1,Bitmap.Config.ARGB_8888);
        bitmap.setPixel(0,0,0xffff0000);
        bitmap.setPixel(1,0,0xff808080);
        bitmap.setPixel(2,0,0xff0000ff);
        new Imaging.Tone(p,null).apply(bitmap,()->false);
        Grade.Table table=Grade.bake(p);
        assertEquals(table.map(255,0,0),bitmap.getPixel(0,0)&0xffffff);
        assertEquals(table.map(128,128,128),bitmap.getPixel(1,0)&0xffffff);
        assertEquals(table.map(0,0,255),bitmap.getPixel(2,0)&0xffffff);
    }

    @Test public void fastTonePipelineUsesCoarseTable(){
        Recipe p=new Recipe();
        p.grade[3*3+1]=80;
        p.hsl[2]=-60;
        Bitmap bitmap=Bitmap.createBitmap(2,1,Bitmap.Config.ARGB_8888);
        bitmap.setPixel(0,0,0xff2060a0);
        bitmap.setPixel(1,0,0xffc08040);
        new Imaging.Tone(p,null,true).apply(bitmap,()->false);
        Grade.Table coarse=Grade.bake(p,Grade.FAST_SIZE);
        assertEquals(coarse.map(0x20,0x60,0xa0),bitmap.getPixel(0,0)&0xffffff);
        assertEquals(coarse.map(0xc0,0x80,0x40),bitmap.getPixel(1,0)&0xffffff);
        assertNotSame(Grade.bake(p),coarse);
    }

    @Test public void coarseTableTracksFullTableWithinTolerance(){
        Recipe p=new Recipe();
        p.hsl[0]=70;p.hsl[4]=-45;p.hsl[8]=35;p.hsl[17]=-60;p.hsl[21]=50;
        p.grade[0]=200;p.grade[1]=85;p.grade[2]=-30;
        p.grade[3*3+0]=40;p.grade[3*3+1]=60;p.grade[3*3+2]=25;
        p.grade[4+3]=280;p.grade[4+4]=70;p.grade[4+5]=-20;
        p.blend=60;p.balance=-20;
        Grade.Table full=Grade.bake(p,Grade.SIZE),coarse=Grade.bake(p,Grade.FAST_SIZE);
        java.util.Random random=new java.util.Random(7);
        long sum=0;
        int max=0;
        int n=60_000;
        for(int i=0;i<n;i++){
            int r=random.nextInt(256),g=random.nextInt(256),b=random.nextInt(256);
            int a=full.map(r,g,b),c=coarse.map(r,g,b);
            for(int shift=0;shift<=16;shift+=8){
                int diff=Math.abs((a>>shift&255)-(c>>shift&255));
                sum+=diff;
                max=Math.max(max,diff);
            }
        }
        double mean=sum/(n*3.0);
        // The 17^3 grid is only shown while a gesture is moving; the 33^3 table replaces it on release.
        assertTrue("mean coarse error "+mean,mean<1.0);
        assertTrue("max coarse error "+max,max<=48);
    }

    @Test public void bakeReusesTableForIdenticalSettings(){
        Recipe p=new Recipe();
        p.grade[1]=45;
        Grade.Table full=Grade.bake(p);
        assertNotNull(full);
        assertSame(full,Grade.bake(p));
        Grade.Table coarse=Grade.bake(p,Grade.FAST_SIZE);
        assertNotSame(full,coarse);
        assertSame(coarse,Grade.bake(p,Grade.FAST_SIZE));
        Grade.Table fullAgain=Grade.bake(p);
        assertNotSame(coarse,fullAgain);
        assertSame(fullAgain,Grade.bake(p));
        Recipe changed=new Recipe(p);
        changed.grade[1]=46;
        Grade.Table altered=Grade.bake(changed);
        assertNotSame(fullAgain,altered);
        Recipe blend=new Recipe(p);
        blend.blend=70;
        Grade.Table reblended=Grade.bake(blend);
        assertNotSame(altered,reblended);
        assertNotSame(fullAgain,Grade.bake(p));
    }
}

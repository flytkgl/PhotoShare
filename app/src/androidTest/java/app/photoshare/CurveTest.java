package app.photoshare;

import android.graphics.Bitmap;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class CurveTest {
    private static final int[] DARKEN={0,0,150,128,255,255};
    private static final int[] BRIGHTEN={0,0,100,158,255,255};
    private static final int[] RED_LIFT={0,0,128,200,255,255};

    private static int r(int rgb){return rgb>>16&255;}
    private static int g(int rgb){return rgb>>8&255;}
    private static int b(int rgb){return rgb&255;}

    @Test public void darkeningMasterCurveDoesNotCollapseToBlack(){
        Curves curves=new Curves();
        curves.set(Curves.RGB,DARKEN);
        Curves.Map map=new Curves.Map(curves);
        int[] master=Curves.table(DARKEN);
        for(int i=0;i<256;i++){
            assertEquals(master[i],map.red[i]);
            assertEquals(master[i],map.green[i]);
            assertEquals(master[i],map.blue[i]);
        }
        assertTrue(map.red[128]>80);
    }

    @Test public void brighteningMasterCurveMatchesMasterTable(){
        Curves curves=new Curves();
        curves.set(Curves.RGB,BRIGHTEN);
        Curves.Map map=new Curves.Map(curves);
        int[] master=Curves.table(BRIGHTEN);
        for(int i=0;i<256;i++){
            assertEquals(master[i],map.red[i]);
            assertEquals(master[i],map.green[i]);
            assertEquals(master[i],map.blue[i]);
        }
        assertTrue(map.red[128]>128);
    }

    @Test public void channelCurvesComposeAfterMasterCurve(){
        Curves curves=new Curves();
        curves.set(Curves.RGB,DARKEN);
        curves.set(Curves.RED,RED_LIFT);
        Curves.Map map=new Curves.Map(curves);
        int[] master=Curves.table(DARKEN);
        int[] redCurve=Curves.table(RED_LIFT);
        for(int i=0;i<256;i++){
            assertEquals(redCurve[master[i]],map.red[i]);
            assertEquals(master[i],map.green[i]);
            assertEquals(master[i],map.blue[i]);
        }
        assertEquals(255,map.red[255]);
        assertEquals(0,map.green[0]);
    }

    @Test public void tonePipelineKeepsGreyWithDarkeningRgbCurve(){
        Recipe p=new Recipe();
        p.curves.set(Curves.RGB,DARKEN);
        Bitmap bitmap=Bitmap.createBitmap(3,1,Bitmap.Config.ARGB_8888);
        bitmap.setPixel(0,0,0xff808080);
        bitmap.setPixel(1,0,0xff000000);
        bitmap.setPixel(2,0,0xffffffff);
        new Imaging.Tone(p,null).apply(bitmap,()->false);
        int expected=Curves.table(DARKEN)[128];
        assertTrue(expected>80);
        assertEquals(expected,r(bitmap.getPixel(0,0)));
        assertEquals(expected,g(bitmap.getPixel(0,0)));
        assertEquals(expected,b(bitmap.getPixel(0,0)));
        assertEquals(0,bitmap.getPixel(1,0)&0xffffff);
        assertEquals(0xffffff,bitmap.getPixel(2,0)&0xffffff);
    }
}

package app.photoshare;

import android.graphics.Bitmap;
import android.graphics.Color;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CancellationException;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PortraitSkinTest {
    private static final int SKIN=0xffc99478;

    // Fixed contours let us put exactly the same skin colour on the cheeks, features and background.
    private static void ring(float[] x,float[] y,int cx,int cy,int rx,int ry,int... indices){
        for(int i=0;i<indices.length;i++){
            double angle=i*2*Math.PI/indices.length;
            x[indices[i]]=cx+rx*(float)Math.sin(angle);
            y[indices[i]]=cy-ry*(float)Math.cos(angle);
        }
    }

    private static Faces.Face face(int left,int width){
        float[] x=new float[478],y=new float[478];
        Arrays.fill(x,120);Arrays.fill(y,120);
        ring(x,y,120,120,95,108,10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,
                378,400,377,152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109);
        ring(x,y,82,96,17,9,159,158,157,173,133,155,154,153,145,144,163,7,33,246,161,160);
        for(int i=468;i<=472;i++){x[i]=82;y[i]=96;}
        ring(x,y,82,70,22,5,105,66,107,55,65,52,53,46,70,63);
        ring(x,y,120,169,32,11,0,37,39,40,185,61,146,91,181,84,17,314,405,321,375,291,409,270,269,267);
        x[50]=72;x[280]=168;y[50]=y[280]=130;
        for(int i=0;i<x.length;i++){
            x[i]=(left+x[i])/width;
            y[i]/=240;
        }
        return new Faces.Face(x,y,x.length);
    }

    private static Bitmap image(){
        Bitmap b=Bitmap.createBitmap(240,240,Bitmap.Config.ARGB_8888);
        b.eraseColor(SKIN);
        return b;
    }

    @Test public void noFaceAndZeroStrengthPreserveAllPixels(){
        Bitmap src=image(),out=image();
        Recipe style=new Recipe();
        Portrait.apply(out,style,Collections.singletonList(face(0,240)),()->false);
        Arrays.fill(style.face,100);
        Portrait.apply(out,style,Collections.emptyList(),()->false);
        Portrait.apply(out,style,null,()->false);
        assertTrue(src.sameAs(out));
    }

    @Test public void skinProtectsMeshFeaturesAndBackground(){
        Bitmap b=image();
        Recipe p=new Recipe();
        p.face[Recipe.WHITEN]=p.face[Recipe.ROSY]=100;
        b.setPixel(83,141,0xff1133ee);
        b.setPixel(168,130,0x80c99478);
        Portrait.apply(b,p,Collections.singletonList(face(0,240)),()->false);
        assertTrue(Color.green(b.getPixel(72,130))>Color.green(SKIN));
        assertEquals(128,Color.alpha(b.getPixel(168,130)));
        assertEquals(0xff1133ee,b.getPixel(83,141));
        assertEquals(SKIN,b.getPixel(82,96));   // eye
        assertEquals(SKIN,b.getPixel(82,70));   // brow
        assertEquals(SKIN,b.getPixel(120,169)); // lips
        assertEquals(SKIN,b.getPixel(45,40));   // inside bounds but outside the mesh
    }

    @Test public void differentSkinTonesInGroupAtDoubleResolution(){
        Bitmap b=Bitmap.createBitmap(960,480,Bitmap.Config.ARGB_8888);
        int shadow=0xff2c211d,light=0xffd78e60;
        int[] row=new int[b.getWidth()];
        Arrays.fill(row,0,480,shadow);
        Arrays.fill(row,480,960,light);
        for(int y=0;y<b.getHeight();y++)b.setPixels(row,0,row.length,0,y,row.length,1);
        Recipe p=new Recipe();
        p.face[Recipe.WHITEN]=75;
        Portrait.apply(b,p,Arrays.asList(face(0,480),face(240,480)),()->false);
        assertTrue(Color.green(b.getPixel(144,260))>Color.green(shadow));
        assertTrue(Color.green(b.getPixel(624,260))>Color.green(light));
        assertEquals(shadow,b.getPixel(164,192));
        assertEquals(light,b.getPixel(644,192));
        assertEquals(light,b.getPixel(480,260));
    }

    @Test public void smoothingAndClarityHaveOppositeEffectsOnSkinTexture(){
        Bitmap soft=image(),sharp=image();
        int noise=0xffcf9a7e;
        soft.setPixel(72,130,noise);sharp.setPixel(72,130,noise);
        Recipe p=new Recipe();
        p.face[Recipe.SMOOTH]=100;
        Portrait.apply(soft,p,Collections.singletonList(face(0,240)),()->false);
        p.face[Recipe.SMOOTH]=0;
        p.face[Recipe.CLARITY]=100;
        Portrait.apply(sharp,p,Collections.singletonList(face(0,240)),()->false);
        assertTrue(Color.green(soft.getPixel(72,130))<Color.green(noise));
        assertTrue(Color.green(sharp.getPixel(72,130))>Color.green(noise));
    }

    @Test public void missingTargetSkipsFeaturesAndWarpPreservesOtherRows(){
        Bitmap b=image();
        b.setPixel(90,190,Color.BLUE);
        Recipe p=new Recipe();
        p.face[Recipe.BRIGHT]=p.face[Recipe.EYES]=100;
        p.faceIndex=1;
        Portrait.apply(b,p,Collections.singletonList(face(0,240)),()->false);
        assertEquals(SKIN,b.getPixel(82,96));
        p.faceIndex=0;
        Portrait.apply(b,p,Collections.singletonList(face(0,240)),()->false);
        assertTrue(Color.green(b.getPixel(82,96))>Color.green(SKIN));
        assertEquals(Color.BLUE,b.getPixel(90,190));
    }

    @Test(expected=CancellationException.class) public void cancelledRenderStops(){
        Recipe p=new Recipe();
        p.face[Recipe.SMOOTH]=100;
        Portrait.apply(image(),p,Collections.singletonList(face(0,240)),()->true);
    }
}

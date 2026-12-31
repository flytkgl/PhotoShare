package app.photoshare;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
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
        // Eye ring runs horizontally: 133 on the image right, 33 on the left, so the under-eye pass sits below.
        ring(x,y,82,96,17,9,145,153,154,155,133,173,157,158,159,160,161,246,33,7,163,144);
        for(int i=468;i<=472;i++){x[i]=82;y[i]=96;}
        ring(x,y,82,70,22,5,105,66,107,55,65,52,53,46,70,63);
        ring(x,y,120,169,32,11,0,37,39,40,185,61,146,91,181,84,17,314,405,321,375,291,409,270,269,267);
        ring(x,y,120,169,26,5,78,95,88,178,87,14,317,402,318,324,308,415,310,311,312,13,82,81,80,191);
        x[168]=120;y[168]=128;
        x[4]=120;y[4]=158;
        x[98]=110;y[98]=157;
        x[327]=130;y[327]=157;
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
        b.setPixel(82,70,0xff2e2018);  // dark brow hair
        Portrait.apply(b,p,Collections.singletonList(face(0,240)),()->false);
        assertTrue(Color.green(b.getPixel(72,130))>Color.green(SKIN));
        assertEquals(128,Color.alpha(b.getPixel(168,130)));
        assertEquals(0xff1133ee,b.getPixel(83,141));
        assertEquals(SKIN,b.getPixel(82,96));   // eye
        assertEquals(0xff2e2018,b.getPixel(82,70)); // brow hair stays dark
        // Skin next to the brow is still whitened: no blocked-out brow patch.
        assertTrue(Color.green(b.getPixel(82,64))>Color.green(SKIN));
        // Lips are no longer cut out of the whitening core: on this uniform-skin fixture the
        // lip polygon is indistinguishable from skin, so it lightens with it. On real photos
        // the per-pixel brightness gate keeps dark lip colour while highlights lighten.
        assertTrue(Color.green(b.getPixel(120,169))>Color.green(SKIN));
        // The whitening core deliberately extends past the mesh top (hairline band, the
        // forehead-streak fix); on this uniform-skin fixture every gate passes, so the band
        // lightens with the face. On real photos the colour/brightness gates keep hair dark.
        assertTrue(Color.green(b.getPixel(45,40))>=Color.green(SKIN));
        assertEquals(SKIN,b.getPixel(4,4));     // far background stays untouched
    }

    @Test public void bodyWhiteningMatchesFaceWithoutDoubleLift(){
        Bitmap b=Bitmap.createBitmap(240,240,Bitmap.Config.ARGB_8888);
        b.eraseColor(0xff405060); // cool background, not skin
        Canvas canvas=new Canvas(b);
        Paint paint=new Paint();
        paint.setColor(SKIN);
        canvas.drawRect(25,12,215,228,paint); // mesh area
        canvas.drawRect(220,90,240,210,paint); // arm outside the face oval
        // Synthetic body-skin mask covering the arm and overlapping the face centre.
        float[] body=new float[24*24];
        for(int gy=0;gy<24;gy++)for(int gx=0;gx<24;gx++){
            boolean arm=gx>=22 && gy>=9 && gy<=20;
            boolean face=gx>=5 && gx<=18 && gy>=4 && gy<=19;
            body[gy*24+gx]=arm||face?1f:0f;
        }
        Recipe p=new Recipe();
        p.face[Recipe.WHITEN]=100;
        Portrait.apply(b,p,Collections.singletonList(face(0,240)),new BodySkin.Mask(24,24,body,new float[24*24]),()->false);
        int armPixel=b.getPixel(230,150), facePixel=b.getPixel(72,130);
        assertTrue(Color.green(armPixel)>Color.green(SKIN));
        assertTrue("body and face whitening should match",Math.abs(Color.green(armPixel)-Color.green(facePixel))<=2);
        assertEquals(0xff405060,b.getPixel(5,5));    // background outside the body mask
        assertEquals(0xff405060,b.getPixel(230,20)); // skin-coloured but outside both masks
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

    private static double variance(Bitmap b,int x0,int y0,int n){
        double sum=0,sum2=0;
        for(int y=y0;y<y0+n;y++)for(int x=x0;x<x0+n;x++){
            int g=Color.green(b.getPixel(x,y));sum+=g;sum2+=g*g;
        }
        double m=sum/(n*n);
        return sum2/(n*n)-m*m;
    }

    @Test public void smoothingAndClarityHaveOppositeEffectsOnSkinTexture(){
        Bitmap soft=image(),sharp=image();
        int[] texture=new int[17*17];
        for(int y=0;y<17;y++)for(int x=0;x<17;x++){
            int d=(((x*7+y*13)%11)-5)*3;
            texture[y*17+x]=Color.rgb(0xc9+d,0x94+d,0x78+d);
        }
        soft.setPixels(texture,0,17,64,122,17,17);
        sharp.setPixels(texture,0,17,64,122,17,17);
        double before=variance(soft,66,124,13);
        Recipe p=new Recipe();
        p.face[Recipe.SMOOTH]=100;
        Portrait.apply(soft,p,Collections.singletonList(face(0,240)),()->false);
        p.face[Recipe.SMOOTH]=0;
        p.face[Recipe.CLARITY]=100;
        Portrait.apply(sharp,p,Collections.singletonList(face(0,240)),()->false);
        assertTrue(variance(soft,66,124,13)<before*.97);
        assertTrue(variance(sharp,66,124,13)>before*1.03);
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

    @Test public void blemishFadesDarkSpotsOnlyOnSkin(){
        Bitmap plain=image(),treated=image();
        int spot=0xff9c6a50;
        plain.setPixel(72,130,spot);treated.setPixel(72,130,spot);
        Portrait.apply(plain,new Recipe(),Collections.singletonList(face(0,240)),()->false);
        assertEquals(spot,plain.getPixel(72,130));
        Recipe p=new Recipe();
        p.face[Recipe.BLEMISH]=100;
        Portrait.apply(treated,p,Collections.singletonList(face(0,240)),()->false);
        assertTrue(Color.green(treated.getPixel(72,130))>Color.green(spot)+10);
        assertTrue(Math.abs(Color.green(treated.getPixel(72,130))-Color.green(SKIN))
                <Math.abs(Color.green(spot)-Color.green(SKIN)));
        assertEquals(SKIN,treated.getPixel(45,40));
    }

    @Test public void underEyeBrightensOnlyBelowTheEye(){
        Bitmap b=image();
        int dull=0xff8a5f52;
        b.setPixel(82,110,dull);
        Recipe p=new Recipe();
        p.face[Recipe.UNDEREYE]=100;
        Portrait.apply(b,p,Collections.singletonList(face(0,240)),()->false);
        assertTrue(Color.green(b.getPixel(82,110))>Color.green(dull)+3);
        assertEquals(SKIN,b.getPixel(82,96));
        assertEquals(SKIN,b.getPixel(45,40));
    }

    @Test public void lipTintTintsLipsButSkipsMouthLine(){
        Bitmap b=image();
        Recipe p=new Recipe();
        p.face[Recipe.LIP]=100;
        Portrait.apply(b,p,Collections.singletonList(face(0,240)),()->false);
        int lip=b.getPixel(120,161);
        assertTrue(Color.red(lip)>Color.red(SKIN));
        assertTrue(Color.red(lip)-Color.green(lip)>Color.red(SKIN)-Color.green(SKIN));
        assertEquals(SKIN,b.getPixel(120,169));
        assertEquals(SKIN,b.getPixel(72,130));
    }

    @Test public void noseShadeLiftsBridgeAndDarkensSides(){
        Bitmap b=image();
        Recipe p=new Recipe();
        p.face[Recipe.NOSE_HL]=100;
        Portrait.apply(b,p,Collections.singletonList(face(0,240)),()->false);
        assertTrue(Color.green(b.getPixel(120,145))>Color.green(SKIN));
        assertTrue(Color.green(b.getPixel(128,145))<Color.green(SKIN));
        assertEquals(SKIN,b.getPixel(72,130));
        assertEquals(SKIN,b.getPixel(45,40));
    }

    @Test public void chinSlimsLowerFaceWithoutTouchingForehead(){
        Bitmap src=image();
        for(int y=198;y<=212;y++)for(int x=60;x<=72;x++)src.setPixel(x,y,0xff2060ff);
        src.setPixel(120,60,0xff2060ff);
        Bitmap moved=src.copy(Bitmap.Config.ARGB_8888,true);
        Recipe p=new Recipe();
        p.face[Recipe.CHIN]=100;
        Portrait.apply(moved,p,Collections.singletonList(face(0,240)),()->false);
        assertFalse(src.sameAs(moved));
        assertEquals(0xff2060ff,moved.getPixel(120,60));
        int changed=0;
        for(int y=198;y<=212;y++)for(int x=60;x<=72;x++)if(moved.getPixel(x,y)!=src.getPixel(x,y))changed++;
        assertTrue(changed>0);
        assertEquals(src.getPixel(120,40),moved.getPixel(120,40));
        assertEquals(src.getPixel(45,40),moved.getPixel(45,40));
    }

    @Test public void rosyStaysStrongestOnTheCheeks(){
        Bitmap b=image();
        Recipe p=new Recipe();
        p.face[Recipe.ROSY]=100;
        Portrait.apply(b,p,Collections.singletonList(face(0,240)),()->false);
        int cheekGain=Color.red(b.getPixel(72,130))-Color.red(SKIN);
        int foreheadGain=Color.red(b.getPixel(72,35))-Color.red(SKIN);
        assertTrue(cheekGain>foreheadGain);
        assertTrue(foreheadGain>0);
    }

    @Test(expected=CancellationException.class) public void cancelledRenderStops(){
        Recipe p=new Recipe();
        p.face[Recipe.SMOOTH]=100;
        Portrait.apply(image(),p,Collections.singletonList(face(0,240)),()->true);
    }
}

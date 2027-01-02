package app.photoshare;

import android.graphics.Bitmap;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.Collections;
import java.util.Random;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class SideSkinTest {
    private static final int W=160,H=120,GW=40,GH=30;

    private static BodySkin.Mask mask(){
        float[] face=new float[GW*GH];
        for(int gy=6;gy<24;gy++)for(int gx=8;gx<32;gx++)face[gy*GW+gx]=1f;
        return new BodySkin.Mask(GW,GH,new float[GW*GH],face);
    }
    private static int luma(int c){return ((c>>16&255)*54+(c>>8&255)*183+(c&255)*19)>>8;}

    @Test public void sideFaceWhitensOnlyWhereSegmentationFindsSkin(){
        Bitmap bmp=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888);
        bmp.eraseColor(0xffb98868);
        Recipe p=new Recipe();
        p.face[Recipe.WHITEN]=100;
        Portrait.apply(bmp,p,Collections.emptyList(),mask(),()->false);
        // Inside the masked rectangle: visibly brighter.
        assertTrue(luma(bmp.getPixel(80,60))-luma(0xffb98868)>12);
        // Outside the mask (hair/background): untouched.
        assertEquals(0xffb98868,bmp.getPixel(4,4));
        assertEquals(0xffb98868,bmp.getPixel(154,114));
    }

    @Test public void sideFaceSmoothingLowersTextureButKeepsDarkEye(){
        Bitmap bmp=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888);
        int[] px=new int[W*H];
        Random random=new Random(11);
        for(int y=0;y<H;y++)for(int x=0;x<W;x++){
            int v=178+random.nextInt(17)-8;
            px[y*W+x]=0xff000000|(v<<16)|((v-22)<<8)|(v-34);
        }
        // A dark feature inside the skin (an eye or brow) must stay sharp.
        for(int y=54;y<64;y++)for(int x=74;x<86;x++)px[y*W+x]=0xff20140e;
        bmp.setPixels(px,0,W,0,0,W,H);
        float hfBefore=texture(px);
        Recipe p=new Recipe();
        p.face[Recipe.SMOOTH]=100;
        Portrait.apply(bmp,p,Collections.emptyList(),mask(),()->false);
        int[] out=new int[W*H];
        bmp.getPixels(out,0,W,0,0,W,H);
        float hfAfter=texture(out);
        assertTrue("texture "+hfBefore+" -> "+hfAfter,hfAfter<hfBefore*.85f);
        // Dark feature is protected by the luma gate.
        assertTrue(Math.abs(luma(out[59*W+80])-luma(0xff20140e))<=2);
        // Outside the mask the noisy background is untouched.
        for(int i=0;i<W*3;i++)assertEquals(px[i],out[i]);
    }

    @Test public void sideFaceRosyWarmsOnlySegmentedSkin(){
        Bitmap bmp=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888);
        bmp.eraseColor(0xffb98868);
        Recipe p=new Recipe();
        p.face[Recipe.ROSY]=100;
        Portrait.apply(bmp,p,Collections.emptyList(),mask(),()->false);
        int c=bmp.getPixel(80,60);
        int r=c>>16&255,g=c>>8&255;
        // Red rises while green drops slightly: warmer, rosier skin.
        assertTrue("r "+(r-0xb9),r-0xb9>=15);
        assertTrue("r-g "+(r-g),r-g>=(0xb9-0x88)+15);
        // Hair/background outside the mask is untouched.
        assertEquals(0xffb98868,bmp.getPixel(4,4));
        assertEquals(0xffb98868,bmp.getPixel(154,114));
    }

    @Test public void sideFaceClarityRaisesMicroContrastButKeepsEye(){
        Bitmap bmp=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888);
        int[] px=new int[W*H];
        Random random=new Random(23);
        for(int y=0;y<H;y++)for(int x=0;x<W;x++){
            int v=178+random.nextInt(17)-8;
            px[y*W+x]=0xff000000|(v<<16)|((v-22)<<8)|(v-34);
        }
        for(int y=54;y<64;y++)for(int x=74;x<86;x++)px[y*W+x]=0xff20140e;
        bmp.setPixels(px,0,W,0,0,W,H);
        float hfBefore=texture(px);
        Recipe p=new Recipe();
        p.face[Recipe.CLARITY]=100;
        Portrait.apply(bmp,p,Collections.emptyList(),mask(),()->false);
        int[] out=new int[W*H];
        bmp.getPixels(out,0,W,0,0,W,H);
        float hfAfter=texture(out);
        assertTrue("clarity texture "+hfBefore+" -> "+hfAfter,hfAfter>hfBefore*1.03f);
        // The luma gate keeps the dark eye from being pushed as micro-contrast.
        assertTrue(Math.abs(luma(out[59*W+80])-luma(0xff20140e))<=2);
        for(int i=0;i<W*3;i++)assertEquals(px[i],out[i]);
    }

    @Test public void sideFaceBlemishFadesSpecksAndSparesLashes(){
        Bitmap bmp=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888);
        int[] px=new int[W*H];
        java.util.Arrays.fill(px,0xffb98868);
        // A small dark speck on the cheek.
        for(int y=50;y<53;y++)for(int x=60;x<63;x++)px[y*W+x]=0xff8a5a3a;
        // A thin dark lash line: not a blemish, must stay crisp.
        for(int y=70;y<72;y++)for(int x=50;x<100;x++)px[y*W+x]=0xff20140e;
        bmp.setPixels(px,0,W,0,0,W,H);
        Recipe p=new Recipe();
        p.face[Recipe.BLEMISH]=100;
        Portrait.apply(bmp,p,Collections.emptyList(),mask(),()->false);
        int[] out=new int[W*H];
        bmp.getPixels(out,0,W,0,0,W,H);
        int before=luma(0xff8a5a3a),after=luma(out[51*W+61]);
        assertTrue("speck luma "+before+" -> "+after,after-before>=8);
        // Clean skin nearby is untouched; a two-pixel lash line is protected by the gate.
        assertEquals(px[40*W+80],out[40*W+80]);
        for(int x=52;x<98;x+=5)assertTrue(Math.abs(luma(out[70*W+x])-luma(0xff20140e))<=2);
        // Outside the mask the base skin is untouched.
        assertEquals(0xffb98868,out[4*W+4]);
        assertEquals(0xffb98868,out[114*W+154]);
    }

    private static float texture(int[] px){
        float sum=0;int n=0;
        for(int y=20;y<100;y+=2)for(int x=35;x<125;x+=2){
            if(x>=70&&x<=90&&y>=50&&y<=68)continue;
            int i=y*W+x;
            if(luma(px[i])<120)continue;
            float mean=(luma(px[i-1])+luma(px[i+1])+luma(px[i-W])+luma(px[i+W]))*.25f;
            sum+=Math.abs(luma(px[i])-mean);n++;
        }
        return sum/Math.max(1,n);
    }
}

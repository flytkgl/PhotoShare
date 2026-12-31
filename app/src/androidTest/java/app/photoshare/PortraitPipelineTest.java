package app.photoshare;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PortraitPipelineTest {
    private final Context app=InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final Imaging imaging=new Imaging(app);
    @Rule public final TemporaryFolder files=new TemporaryFolder(app.getCacheDir());

    private Bitmap astronaut() throws IOException {
        try(InputStream in=InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("astronaut.png")){
            return BitmapFactory.decodeStream(in);
        }
    }

    @Test public void detectsBothDistantFacesWithoutDuplicates() throws IOException {
        Bitmap person=astronaut();
        assertEquals(1,Faces.get().detect(app,person).size());
        Bitmap pair=Bitmap.createBitmap(1280,640,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(pair);
        for(int x=0;x<1280;x+=640)
            canvas.drawBitmap(person,null,new Rect(x,0,x+640,640),new Paint(Paint.FILTER_BITMAP_FLAG));
        List<Faces.Face> faces=Faces.get().detect(app,pair);
        assertEquals(2,faces.size());
        assertNotEquals(faces.get(0).centerX()<.5f,faces.get(1).centerX()<.5f);
    }

    @Test public void unrecognisedSkinColourBackgroundKeepsOnlyTheColourGrade() throws IOException {
        Bitmap background=Bitmap.createBitmap(480,360,Bitmap.Config.ARGB_8888);
        background.eraseColor(0xffc99478);
        File source=files.newFile("background.png");
        try(FileOutputStream out=new FileOutputStream(source)){
            assertTrue(background.compress(Bitmap.CompressFormat.PNG,100,out));
        }
        Uri uri=Uri.fromFile(source);
        Recipe style=new Recipe();
        Arrays.fill(style.face,100);
        List<Faces.Face> faces=imaging.detectFaces(uri);
        assertTrue(faces.isEmpty());
        Bitmap preview=background.copy(Bitmap.Config.ARGB_8888,true);
        imaging.adjust(preview,style,faces,()->false);
        assertTrue(background.sameAs(preview));
        style.tune[Recipe.EXPOSURE]=30;
        Recipe control=new Recipe(style);
        Arrays.fill(control.face,0);
        Bitmap actual=export(uri,style);
        assertTrue(export(uri,control).sameAs(actual));
        assertNotEquals(background.getPixel(0,0),actual.getPixel(0,0));
    }

    @Test public void colourGradingDoesNotDisableSkinAdjustments() throws IOException {
        Bitmap source=astronaut();
        List<Faces.Face> faces=Faces.get().detect(app,source);
        Recipe style=new Recipe();
        style.tune[Recipe.SATURATION]=-100;
        Bitmap mono=source.copy(Bitmap.Config.ARGB_8888,true);
        imaging.adjust(mono,style,faces,()->false);
        style.face[Recipe.WHITEN]=55;
        Bitmap adjusted=source.copy(Bitmap.Config.ARGB_8888,true);
        imaging.adjust(adjusted,style,faces,()->false);
        assertFalse(mono.sameAs(adjusted));
        assertEquals(mono.getPixel(0,0),adjusted.getPixel(0,0));
    }

    @Test public void selectedPersonSurvivesReorderingAndCropInPreviewAndJpeg() throws Exception {
        // Three different face sizes. Cropping the largest face out changes the remaining ranks.
        Bitmap person=astronaut();
        Bitmap trio=Bitmap.createBitmap(900,420,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(trio);
        for(int i=0;i<3;i++){
            int side=1100-i*170,x=150+300*i;
            int dx=x-(int)(side*.44f),dy=170-(int)(side*.20f);
            canvas.save();
            canvas.clipRect(x-150,0,x+150,420);
            canvas.drawBitmap(person,null,new Rect(dx,dy,dx+side,dy+side),new Paint(Paint.FILTER_BITMAP_FLAG));
            canvas.restore();
        }
        File source=files.newFile("trio.png");
        try(FileOutputStream out=new FileOutputStream(source)){
            assertTrue(trio.compress(Bitmap.CompressFormat.PNG,100,out));
        }
        Uri uri=Uri.fromFile(source);
        List<Faces.Face> faces=imaging.detectFaces(uri);
        assertEquals(3,faces.size());
        Faces.Face middle=faces.get(1);
        assertEquals(.5f,middle.centerX(),.08f);
        Recipe selected=new Recipe();
        selected.selectFace(1,middle);
        selected.face[Recipe.EYES]=85;
        selected.crop.left=1f/3;
        Recipe saved=Recipe.parse(selected.json());
        List<Faces.Face> reordered=new ArrayList<>(faces);
        Collections.rotate(reordered,1);
        assertSame(middle,saved.targetFace(reordered));
        reordered.remove(middle);
        assertNull(saved.targetFace(reordered));

        Bitmap preview=trio.copy(Bitmap.Config.ARGB_8888,true);
        Portrait.apply(preview,selected,faces,()->false);
        assertOnlyLeftChanged(Bitmap.createBitmap(trio,300,0,600,420),
                Bitmap.createBitmap(preview,300,0,600,420));

        // Compare two JPEGs with the same crop and encoding to exclude compression artifacts.
        Recipe control=new Recipe(saved);
        control.face[Recipe.EYES]=0;
        assertOnlyLeftChanged(export(uri,control),export(uri,saved));
    }

    private Bitmap export(Uri source,Recipe recipe) throws IOException {
        File jpg=files.newFile();
        imaging.export(source,recipe,null,Uri.fromFile(jpg));
        return BitmapFactory.decodeFile(jpg.getPath());
    }

    private static void assertOnlyLeftChanged(Bitmap before,Bitmap after){
        assertEquals(600,before.getWidth());
        assertEquals(420,before.getHeight());
        assertEquals(before.getWidth(),after.getWidth());
        assertEquals(before.getHeight(),after.getHeight());
        int[] a=new int[600],b=new int[600],changed=new int[2];
        for(int y=0;y<420;y++){
            before.getPixels(a,0,600,0,y,600,1);
            after.getPixels(b,0,600,0,y,600,1);
            for(int x=0;x<600;x++)if(a[x]!=b[x])changed[x/300]++;
        }
        assertTrue("Selected face was unchanged",changed[0]>100);
        assertEquals("Bystander changed",0,changed[1]);
    }
}

package app.photoshare;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

@RunWith(AndroidJUnit4.class)
public class DumpSegTest {
    @Test
    public void dumpSegMasks() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File dir = new File(ctx.getExternalFilesDir(null), "seg_debug");
        dir.mkdirs();
        String[] names={"side1.jpg","dark1.jpg","smile1.jpg","smile2.jpg"};
        for(String nm:names){
          File src0=new File(ctx.getExternalFilesDir(null),nm);
          if(!src0.exists())continue;
          Bitmap bb=BitmapFactory.decodeFile(src0.getAbsolutePath());
          if(bb==null)continue;
          BodySkin.Mask mm=BodySkin.get().mask(ctx,bb,()->false);
          if(mm==null)continue;
          dump(mm.body,mm.w,mm.h,new File(dir,nm+"_body.png"));
          dump(mm.face,mm.w,mm.h,new File(dir,nm+"_face.png"));
          bb.recycle();
        }
        File src = new File(ctx.getExternalFilesDir(null), "side1.jpg");
        if (!src.exists()) throw new AssertionError("missing input " + src);
        Bitmap b = BitmapFactory.decodeFile(src.getAbsolutePath());
        if (b == null) throw new AssertionError("decode failed");
        BodySkin.Mask m = BodySkin.get().mask(ctx, b, () -> false);
        if (m == null) throw new AssertionError("mask null");
        dump(m.body, m.w, m.h, new File(dir, "side1_body.png"));
        dump(m.face, m.w, m.h, new File(dir, "side1_face.png"));
        b.recycle();
    }

    private static void dump(float[] data, int w, int h, File out) throws IOException {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        int[] px = new int[w * h];
        for (int i = 0; i < w * h; i++) {
            int v = Math.max(0, Math.min(255, Math.round(data[i] * 255f)));
            px[i] = 0xff000000 | (v << 16) | (v << 8) | v;
        }
        b.setPixels(px, 0, w, 0, 0, w, h);
        FileOutputStream f = new FileOutputStream(out);
        b.compress(Bitmap.CompressFormat.PNG, 100, f);
        f.close();
        b.recycle();
    }
}

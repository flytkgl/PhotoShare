package app.photoshare;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class EditStoreTest {
    @Test public void enqueueIsPerPhotoWhileKeepingSamePhotoGuard() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String id="test-"+UUID.randomUUID();
        Uri folder=DocumentsContract.buildTreeDocumentUri("app.photoshare.test","primary:test/"+id);
        AlbumStore.Album album=new AlbumStore.Album(id,"测试",folder,"");
        EditStore store=EditStore.get(context);
        try{
            String recipe=new Recipe().json();
            store.enqueue(album,Collections.singletonMap("A",recipe));
            assertTrue(store.pending(album,"A"));
            assertFalse(store.pending(album,"B"));
            // Another photo can be queued while A is still rendering...
            store.enqueue(album,Collections.singletonMap("B",recipe));
            assertTrue(store.pending(album,"B"));
            // ...but the same photo cannot be queued twice.
            try{
                store.enqueue(album,Collections.singletonMap("A",recipe));
                fail("duplicate pending photo must be rejected");
            }catch(IllegalStateException expected){}
            Map<String,String> both=new LinkedHashMap<>();
            both.put("B",recipe);
            both.put("A",recipe);
            try{
                store.enqueue(album,both);
                fail("a conflicting photo must reject the whole batch");
            }catch(IllegalStateException expected){}
            assertFalse(store.read(album).get("A").failed());
        }finally{
            store.forget(id);
        }
    }
}

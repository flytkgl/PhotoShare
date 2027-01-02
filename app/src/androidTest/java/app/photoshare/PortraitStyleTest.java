package app.photoshare;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PortraitStyleTest {
    @Test public void batchOnlyCopiesCheckedValuesAndKeepsTargetFace(){
        Recipe reference=new Recipe();
        reference.faceIndex=3;
        reference.face[Recipe.SMOOTH]=65;
        reference.face[Recipe.BRIGHT]=50;
        StyleSelection fields=new StyleSelection(reference);
        assertEquals(Recipe.FACE_COUNT-1,StyleSelection.parameters(StyleSelection.PORTRAIT).length);
        assertEquals(2,fields.count(StyleSelection.PORTRAIT));
        assertTrue(fields.portrait[Recipe.SMOOTH]);
        assertTrue(fields.portrait[Recipe.BRIGHT]);
        assertFalse(fields.empty());

        Recipe target=new Recipe();
        target.faceIndex=1;
        target.face[Recipe.BRIGHT]=12;
        target.face[Recipe.ROSY]=23;
        target.face[Recipe.TEETH]=36;
        fields.portrait[Recipe.BRIGHT]=false;
        fields.portrait[Recipe.ROSY]=true;
        fields.copy(reference,target);
        assertEquals(65,target.face[Recipe.SMOOTH]);
        assertEquals(12,target.face[Recipe.BRIGHT]);
        assertEquals(0,target.face[Recipe.ROSY]);
        assertEquals(36,target.face[Recipe.TEETH]);
        assertEquals(1,target.faceIndex);
    }

    @Test public void undoBatchRestoresZeroesButKeepsLaterManualAdjustment(){
        Shot shot=new Shot(Uri.EMPTY,new Photo("test","test.jpg",1,1,null,null));
        Recipe before=shot.committed;
        Recipe reference=new Recipe();
        reference.face[Recipe.SMOOTH]=58;
        reference.face[Recipe.EYES]=33;
        StyleSelection fields=new StyleSelection(reference);
        fields.copy(reference,shot.settings);
        EditHistory.commit(shot);
        Recipe applied=new Recipe(shot.committed);
        shot.settings.face[Recipe.EYES]=19;
        shot.settings.faceIndex=1;
        EditHistory.commit(shot);
        EditHistory.undoBatch(shot,before,applied,fields);
        assertEquals(0,shot.settings.face[Recipe.SMOOTH]);
        assertEquals(19,shot.settings.face[Recipe.EYES]);
        assertEquals(1,shot.settings.faceIndex);
        assertEquals(1,shot.past.size());
        assertFalse(shot.past.getLast().faceEdited());
    }

    @Test public void undoBatchKeepsManualAdjustmentAfterSingleUndo(){
        Shot shot=new Shot(Uri.EMPTY,new Photo("test","test.jpg",1,1,null,null));
        Recipe before=shot.committed;
        Recipe reference=new Recipe();
        reference.face[Recipe.SMOOTH]=58;
        StyleSelection fields=new StyleSelection(reference);
        fields.copy(reference,shot.settings);
        EditHistory.commit(shot);
        Recipe applied=new Recipe(shot.committed);
        EditHistory.step(shot,false); // undo the batch on this photo only
        shot.settings.tune[Recipe.CONTRAST]=25;
        EditHistory.commit(shot);
        EditHistory.undoBatch(shot,before,applied,fields);
        assertEquals(25,shot.settings.tune[Recipe.CONTRAST]);
        assertEquals(0,shot.settings.face[Recipe.SMOOTH]);
    }

    @Test public void legacyBrightEyesMigratesToTheEyeSlot() throws JSONException {
        JSONObject old=new JSONObject(new Recipe().json());
        old.remove("face");
        old.remove("faceIndex");
        assertFalse(Recipe.parse(old.toString()).faceEdited());
        old.put("portrait",new JSONArray(new int[]{100,40,23,15}));
        int[] expected={100,40,23,0,0,0,0,15,0,0,0,0,0,0};
        assertArrayEquals(expected,ColorPresets.decode(old.toString()).face);
        Recipe migrated=Recipe.parse(old.toString());
        assertArrayEquals(expected,Recipe.parse(migrated.json()).face);
    }

    @Test public void legacyNineSlotPresetAndBundlePadNewSlots() throws JSONException {
        JSONObject old=ColorPresets.encode(new Recipe());
        old.put("face",new JSONArray(new int[]{10,20,30,40,50,60,70,80,90}));
        int[] expected={10,20,30,40,50,60,70,80,90,0,0,0,0,0};
        assertArrayEquals(expected,ColorPresets.decode(old.toString()).face);

        android.os.Bundle state=new Recipe().save();
        state.putIntArray("face",new int[]{10,20,30,40,50,60,70,80,90});
        assertArrayEquals(expected,new Recipe(state).face);
    }

    @Test public void newSlotsSurviveRecipeRoundTrip() throws JSONException {
        Recipe p=new Recipe();
        p.face[Recipe.BLEMISH]=31;p.face[Recipe.UNDEREYE]=42;p.face[Recipe.NOSE_HL]=53;
        p.face[Recipe.CHIN]=64;p.face[Recipe.LIP]=75;
        Recipe restored=Recipe.parse(p.json());
        assertArrayEquals(p.face,restored.face);
        assertArrayEquals(p.face,new Recipe(p.save()).face);
    }

    @Test public void legacyPortraitRequiresFourValidIntensities() throws JSONException {
        JSONObject old=ColorPresets.encode(new Recipe());
        old.remove("face");
        for(String bad:new String[]{"[1,2,3]","[1,2,3,4,5]","[1,2,3,-1]","[101,2,3,4]","[1,2.5,3,4]"}){
            old.put("portrait",new JSONArray(bad));
            try{
                ColorPresets.decode(old.toString());
                fail("Invalid portrait accepted: "+bad);
            }catch(JSONException expected){}
        }
    }

    @Test public void onlyPhotoRecipesCarryTheFaceSelection() throws JSONException {
        Recipe source=new Recipe();
        Faces.Face selected=new Faces.Face(new float[]{.7f,.8f},new float[]{.3f,.5f},2);
        Faces.Face other=new Faces.Face(new float[]{.1f,.4f},new float[]{.2f,.6f},2);
        source.selectFace(1,selected);
        source.face[Recipe.SLIM]=35;
        Recipe restored=Recipe.parse(source.json());
        assertEquals(1,restored.faceIndex);
        assertSame(selected,restored.targetFace(Arrays.asList(selected,other)));
        assertNull(restored.targetFace(Collections.singletonList(other)));

        // Use a separate preferences file so no real presets are changed.
        Context app=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String file="portrait-test-"+UUID.randomUUID();
        SharedPreferences prefs=app.getSharedPreferences(file,Context.MODE_PRIVATE);
        Context isolated=new ContextWrapper(app){
            @Override public SharedPreferences getSharedPreferences(String name,int mode){return prefs;}
        };
        try{
            JSONObject old=ColorPresets.encode(source).put("faceIndex",2);
            prefs.edit().putString("old",old.toString()).apply();
            ColorPresets presets=new ColorPresets(isolated);
            assertEquals(0,presets.custom.get("old").faceIndex);
            presets.save("new",source);
            assertEquals(0,presets.custom.get("new").faceIndex);
            JSONObject stored=new JSONObject(prefs.getString("new",""));
            assertFalse(stored.has("faceIndex") || stored.has("faceX") || stored.has("faceY"));
            Recipe reloaded=new ColorPresets(isolated).custom.get("new");
            assertArrayEquals(source.face,reloaded.face);
            assertSame(other,Recipe.parse(reloaded.json()).targetFace(Arrays.asList(other,selected)));
        }finally{
            app.deleteSharedPreferences(file);
        }
    }
}

package app.photoshare;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class FacePoseTest {
    // Pose matrices reported by the landmarker for a 3/4 portrait and a near-profile portrait.
    private static final float[] THREE_QUARTER={
            0.75f,0.06f,-0.66f,0f,
            -0.09f,1f,-0.02f,0f,
            0.65f,0.07f,0.76f,0f,
            0f,0f,0f,1f};
    private static final float[] PROFILE={
            0.59f,0.08f,-0.81f,0f,
            -0.08f,1f,0.04f,0f,
            0.81f,0.04f,0.59f,0f,
            0f,0f,0f,1f};
    private static final float[] FRONTAL={
            1f,0f,0.02f,0f,
            0f,1f,-0.03f,0f,
            -0.02f,0.03f,1f,0f,
            0f,0f,0f,1f};

    @Test public void poseMatrixYawSeparatesThreeQuarterFromProfile(){
        float front=Faces.yawOf(FRONTAL);
        float turn=Faces.yawOf(THREE_QUARTER);
        float side=Faces.yawOf(PROFILE);
        assertTrue("frontal "+front,front<3f);
        assertEquals(41f,turn,2f);
        assertTrue("profile "+side,side>50f && side<60f);
        assertTrue(front<Faces.MAX_MESH_YAW);
        assertTrue(turn<Faces.MAX_MESH_YAW);
        assertTrue(side>Faces.MAX_MESH_YAW);
        // Sign of the rotation does not matter; either turned side counts the same.
        float flipped=Faces.yawOf(new float[]{
                0.59f,-0.08f,0.81f,0f,
                0.08f,1f,0.04f,0f,
                -0.81f,0.04f,0.59f,0f,
                0f,0f,0f,1f});
        assertEquals(side,flipped,.5f);
    }
}

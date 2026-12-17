package com.example.carwithin;

import android.graphics.*;
import android.view.Surface;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class MirrorGpuPathDecisionTest {
    @Test public void gpuInitializationFailureAnnouncesCompatibility() { checkDecision(true); }
    @Test public void runtimeGpuFailureAnnouncesCompatibilityAfterGpu() { checkDecision(false); }

    private void checkDecision(boolean failAtAttach) {
        StreamProfile profile = new StreamProfile(64,64,20,500000,0,StreamProfile.Scale.FIT);
        List<Boolean> paths = new ArrayList<>();
        List<String> logs = new ArrayList<>();
        int[] attached = {0}, detached = {0};
        MirrorSession[] active = {null};
        MirrorSession.FrameSource.Gpu gpu = new MirrorSession.FrameSource.Gpu() {
            public void attach(Surface surface) {
                attached[0]++;
                if (failAtAttach) throw new IllegalStateException("controlled attach failure");
            }
            public void detach(Surface surface) { detached[0]++; }
            public String takeDecoderFailure() { return "controlled runtime failure"; }
            public int[] layout(int width,int height) { return new int[]{64,64,0,0,0,0}; }
            public long cardVersion() { return 0; }
            public Bitmap card(int width,int height) { return null; }
            public StreamProfile profile() { return profile; }
        };
        MirrorSession.FrameSource source = new MirrorSession.FrameSource() {
            public boolean draw(Canvas canvas,Paint paint,int frame) { canvas.drawColor(Color.RED);return true; }
            public Gpu gpu() { return gpu; }
        };
        active[0] = new MirrorSession(InstrumentationRegistry.getInstrumentation().getTargetContext(),null,null,false,profile,source,
            new MirrorSession.Listener() {
                public void log(String text) { logs.add(text); }
                public void stats(String text) {}
                public void finished() {}
                public void decodePath(boolean gpu) { paths.add(gpu);if (!gpu) active[0].stop(); }
            });
        active[0].run();
        assertEquals(logs.toString(), failAtAttach ? List.of(false) : List.of(true,false), paths);
        assertEquals("GPU attachment path did not run: " + logs, 1, attached[0]);
        assertEquals("GPU resources were not detached: " + logs, 1, detached[0]);
    }
}

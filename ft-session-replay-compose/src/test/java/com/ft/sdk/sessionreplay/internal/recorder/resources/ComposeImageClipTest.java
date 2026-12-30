package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.graphics.Bitmap;

import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.compose.internal.mappers.semantics.ComposeViewportKt;
import com.ft.sdk.sessionreplay.internal.async.NoopDataQueueHandler;
import com.ft.sdk.sessionreplay.model.ImageWireframe;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.model.WireframeClip;
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback;
import com.ft.sdk.sessionreplay.utils.GlobalBounds;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class ComposeImageClipTest {
    // Keep completion deterministic, including on a warm cache hit.
    static final class HeldExecutor extends ThreadPoolExecutor {
        HeldExecutor() {
            super(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
        }

        @Override public void execute(Runnable task) { getQueue().add(task); }

        void drain() {
            Runnable job;
            while ((job = getQueue().poll()) != null) job.run();
        }
    }

    private final HeldExecutor worker = new HeldExecutor();
    private final NoOpInternalLogger logger = new NoOpInternalLogger();
    private int pending;
    private int encodes;
    private final AsyncJobStatusCallback jobs = new AsyncJobStatusCallback() {
        @Override public void jobStarted() { pending++; }
        @Override public void jobFinished() { pending--; }
    };

    @Test public void completionSurvivesScrollingCropAndNestedViewports() {
        ResourceResolver resolver = new ResourceResolver(
                new BitmapCachesManager(new ResourcesLRUCache(), null, logger), worker, null, null,
                bitmap -> { encodes++; return new byte[]{1}; }, logger,
                new MD5HashGenerator(logger), new NoopDataQueueHandler());
        DefaultImageWireframeHelper helper = new DefaultImageWireframeHelper(logger, resolver, null, null, null);
        GlobalBounds bounds = new GlobalBounds(10, 10, 8, 8);
        for (boolean early : new boolean[]{false, true}) {
            for (String mode : new String[]{"edge", "crop", "nested", "outside"}) {
                Bitmap bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
                int before = encodes;
                for (int pass = 0; pass < 2; pass++) {
                    WireframeClip crop = "crop".equals(mode) ? new WireframeClip(0L, 0L, 1L, 1L) : null;
                    ImageWireframe image = (ImageWireframe) helper.createImageWireframeByBitmap(
                            1L, bounds, bitmap, 1f, false, ImagePrivacy.MASK_NONE, jobs, crop, null, null);
                    image.setPermanentId("heat");
                    List<Wireframe> frames = new ArrayList<>();
                    frames.add(image);
                    if (early) worker.drain();
                    else assertEquals(1, pending);
                    long left = "crop".equals(mode) ? 0 : "outside".equals(mode) ? 18 : 12;
                    ComposeViewportKt.clipFrames(frames, 0, new GlobalBounds(left, 0, 50, 50));
                    if ("nested".equals(mode)) {
                        ComposeViewportKt.clipFrames(frames, 0, new GlobalBounds(0, 12, 50, 50));
                    }
                    worker.drain();
                    assertEquals(0, pending);
                    assertEquals(before + 1, encodes);
                    if ("outside".equals(mode)) {
                        assertTrue(frames.isEmpty());
                        continue;
                    }
                    ImageWireframe result = (ImageWireframe) frames.get(0);
                    assertNotNull(mode, result.getResourceId());
                    assertFalse(result.getEmpty());
                    assertEquals("heat", result.getPermanentId());
                    assertEquals(8L, result.getWidth().longValue());
                    assertEquals("crop".equals(mode) ? 1 : 2, result.getClip().getLeft());
                    assertEquals("nested".equals(mode) ? 2 : 0, result.getClip().getTop());
                    if (crop != null) assertSame(image, result);
                }
            }
        }
    }
}

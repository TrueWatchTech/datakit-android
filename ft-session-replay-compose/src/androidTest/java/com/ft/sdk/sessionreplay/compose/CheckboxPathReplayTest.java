package com.ft.sdk.sessionreplay.compose;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.RectF;

import androidx.test.platform.app.InstrumentationRegistry;

import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.internal.async.RecordedDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext;
import com.ft.sdk.sessionreplay.internal.recorder.resources.BitmapCachesManager;
import com.ft.sdk.sessionreplay.internal.recorder.resources.BitmapPool;
import com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper;
import com.ft.sdk.sessionreplay.internal.recorder.resources.MD5HashGenerator;
import com.ft.sdk.sessionreplay.internal.recorder.resources.ResourceResolver;
import com.ft.sdk.sessionreplay.internal.recorder.resources.ResourcesLRUCache;
import com.ft.sdk.sessionreplay.internal.recorder.resources.WebPImageCompression;
import com.ft.sdk.sessionreplay.model.ImageWireframe;
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback;
import com.ft.sdk.sessionreplay.utils.GlobalBounds;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.PathUtils;

import org.junit.Test;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;

public class CheckboxPathReplayTest {
    private int encodes;
    private int deliveries;
    private int started;
    private int finished;
    private byte[] payload;

    // Defer execution until after the UI has reused its Path for the next frame.
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()) {
        @Override
        public void execute(Runnable task) {
            getQueue().add(task);
        }
    };

    @Test
    public void capturesIndependentCheckmarkPixelsAndReusesOnlyMatchingResources() {
        NoOpInternalLogger logger = new NoOpInternalLogger();
        BitmapCachesManager caches = new BitmapCachesManager(new ResourcesLRUCache(), new BitmapPool(), logger);
        WebPImageCompression webp = new WebPImageCompression(logger);
        ResourceResolver resolver = new ResourceResolver(
                caches, worker, new PathUtils(logger, caches, null, null, null), null,
                bitmap -> {
                    encodes++;
                    return webp.compressBitmap(bitmap);
                }, logger, new MD5HashGenerator(logger),
                new RecordedDataQueueHandler(null, null, null, null, null) {
                    @Override
                    public ResourceRecordedDataQueueItem addResourceItem(
                            String id, byte[] data, RecordedQueuedItemContext context) {
                        deliveries++;
                        payload = data;
                        return null;
                    }
                }
        );
        DefaultImageWireframeHelper helper = new DefaultImageWireframeHelper(logger, resolver, null, null, null);
        String original = capture(helper, Color.WHITE, 2, false);
        assertNotEquals(original, capture(helper, Color.RED, 2, false));
        assertNotEquals(original, capture(helper, Color.WHITE, 4, false));
        assertNotEquals(original, capture(helper, Color.WHITE, 2, true));
        assertEquals(original, capture(helper, Color.WHITE, 2, false));
        assertEquals(4, encodes);
        assertEquals(5, deliveries);
        assertEquals(5, started);
        assertEquals(5, finished);

        Bitmap restored = BitmapFactory.decodeByteArray(payload, 0, payload.length);
        assertNotNull(restored);
        assertEquals(20, restored.getWidth());
        assertEquals(20, restored.getHeight());
        assertEquals(0, Color.alpha(restored.getPixel(1, 18)));
    }

    private String capture(DefaultImageWireframeHelper helper, int color, int stroke, boolean alternate) {
        Path path = new Path();
        path.moveTo(0, alternate ? 10 : 0);
        path.lineTo(10, alternate ? 0 : 10);
        ImageWireframe[] frame = new ImageWireframe[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            frame[0] = (ImageWireframe) helper.createImageWireframeByPath(
                    42L, new GlobalBounds(0, 0, 20, 20), path, color, stroke, 20, 20,
                    1f, false, ImagePrivacy.MASK_NONE, new AsyncJobStatusCallback() {
                        @Override public void jobStarted() { started++; }
                        @Override public void jobFinished() { finished++; }
                    }, null, null, null, null);
            path.reset();
            path.addRect(5, 6, 10, 11, Path.Direction.CW);
        });
        worker.getQueue().remove().run();
        RectF current = new RectF();
        path.computeBounds(current, true);
        assertEquals(new RectF(5, 6, 10, 11), current);
        assertNotNull(frame[0].getResourceId());
        return frame[0].getResourceId();
    }
}

package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.app.Instrumentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.test.platform.app.InstrumentationRegistry;

import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.internal.async.NoopDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.recorder.ViewUtilsInternal;
import com.ft.sdk.sessionreplay.model.ImageWireframe;
import com.ft.sdk.sessionreplay.model.PlaceholderWireframe;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.recorder.MappingContext;
import com.ft.sdk.sessionreplay.recorder.SystemInformation;
import com.ft.sdk.sessionreplay.resources.DefaultDrawableCopier;
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback;
import com.ft.sdk.sessionreplay.utils.DrawableUtils;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.ft.sdk.sessionreplay.utils.ViewIdentifierResolver;

import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Android views, real WebP codec, and an in-memory receiver. No SDK initialization or upload. */
public class DrawableReplayTest {
    private final Instrumentation test = InstrumentationRegistry.getInstrumentation();
    private final Context context = test.getTargetContext();
    private final NoOpInternalLogger logger = new NoOpInternalLogger();
    private final WebPImageCompression webp = new WebPImageCompression(logger);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService raster = Executors.newSingleThreadExecutor();
    private final BitmapCachesManager cache = new BitmapCachesManager(new ResourcesLRUCache(), new BitmapPool(), logger);
    private final AtomicInteger encodes = new AtomicInteger();
    private final AtomicInteger deliveries = new AtomicInteger();
    private final AtomicInteger starts = new AtomicInteger();
    private final AtomicInteger finishes = new AtomicInteger();
    private volatile byte[] payload;
    private final ResourceResolver resolver = new ResourceResolver(cache, worker, null,
            new DrawableUtils(logger, cache, raster), bitmap -> {
                encodes.incrementAndGet();
                return webp.compressBitmap(bitmap);
            }, logger, new MD5HashGenerator(logger), new NoopDataQueueHandler() {
                @Override public ResourceRecordedDataQueueItem addResourceItem(String id, byte[] bytes) {
                    payload = bytes;
                    deliveries.incrementAndGet();
                    return null;
                }
            });
    private final DefaultImageWireframeHelper helper = new DefaultImageWireframeHelper(
            logger, resolver, new ViewIdentifierResolver() {
                @Override public long resolveViewId(View view) { return 123L; }
                @Override public Long resolveChildUniqueIdentifier(View view, String child) { return 456L; }
            }, new ViewUtilsInternal(), new ImageTypeResolver());
    private final AsyncJobStatusCallback jobs = new AsyncJobStatusCallback() {
        @Override public void jobStarted() { starts.incrementAndGet(); }
        @Override public void jobFinished() { finishes.incrementAndGet(); }
    };
    private ImageView view;
    private long submitNs;

    @After public void close() {
        worker.shutdownNow();
        raster.shutdownNow();
    }

    private Wireframe capture(ImagePrivacy privacy) {
        return helper.createImageWireframeByDrawable(view, privacy, 0, 12, 34, 256, 128, true,
                view.getDrawable(), new DefaultDrawableCopier(), jobs, null, null, null, "image", null);
    }

    private void drain() throws Exception {
        worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
        raster.submit(() -> {}).get(10, TimeUnit.SECONDS);
        assertEquals(starts.get(), finishes.get());
    }

    @Test public void nativePrivacyCompoundDrawableAndPixelChanges() throws Exception {
        Bitmap source = Bitmap.createBitmap(512, 256, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.BLUE);
        List<Wireframe> frames = new ArrayList<>();
        test.runOnMainSync(() -> {
            view = new ImageView(context);
            view.setImageBitmap(source);
            assertTrue(capture(ImagePrivacy.MASK_ALL) instanceof PlaceholderWireframe);
            assertTrue(capture(ImagePrivacy.MASK_LARGE_ONLY) instanceof PlaceholderWireframe);
            assertEquals(0, starts.get());
            frames.add(capture(ImagePrivacy.MASK_NONE));
        });
        drain();
        String original = ((ImageWireframe) frames.get(0)).getResourceId();
        assertNotNull(original);
        test.runOnMainSync(() -> {
            source.eraseColor(Color.RED);
            frames.add(capture(ImagePrivacy.MASK_NONE));
        });
        drain();
        assertNotEquals(original, ((ImageWireframe) frames.get(1)).getResourceId());
        test.runOnMainSync(() -> {
            TextView text = new TextView(context);
            text.setCompoundDrawablesWithIntrinsicBounds(new BitmapDrawable(context.getResources(), source),
                    null, null, null);
            float density = context.getResources().getDisplayMetrics().density;
            MappingContext mapping = new MappingContext(new SystemInformation(null, 0, density, null),
                    helper, false, null, ImagePrivacy.MASK_NONE, null, null);
            frames.addAll(helper.createCompoundDrawableWireframes(text, mapping, 0, null, jobs));
        });
        drain();
        assertEquals(3, frames.size());
        assertNotNull(((ImageWireframe) frames.get(2)).getResourceId());
        assertEquals(3, deliveries.get());
        assertFalse(source.isRecycled());
        source.recycle();
    }

    @Test public void nativeCaptureBatches() throws Exception {
        boolean measure = "drawable".equals(InstrumentationRegistry.getArguments().getString("replayMode"));
        boolean baseline = measure && "true".equals(InstrumentationRegistry.getArguments().getString("baseline"));
        File output = new File(context.getFilesDir(), "drawable.csv");
        try (FileWriter csv = new FileWriter(output)) {
            csv.write("scene,round,requests,encodes,deliveries,distinct_ids,main_ns,elapsed_ns,width,height,webp_bytes,resource_id\n");
            for (String scene : new String[]{"bitmap","color","warm","software4k","hardware"}) {
                boolean hardware = scene.equals("hardware");
                if (hardware && Build.VERSION.SDK_INT < 28) continue;
                int w = hardware ? 2048 : scene.equals("software4k") ? 3840 : 256;
                int h = hardware ? 1536 : scene.equals("software4k") ? 2160 : 128;
                Bitmap source = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                source.eraseColor(Color.BLUE);
                Paint paint = new Paint();
                paint.setColor(Color.RED);
                new Canvas(source).drawRect(0, 0, w / 2f, h, paint);
                Bitmap input = hardware ? source.copy(Bitmap.Config.HARDWARE, false) : source;
                try {
                    for (int round = measure ? 0 : 1; round <= (measure ? 5 : 1); round++) {
                        String row = batch(scene, input, round, baseline);
                        if (round > 0) csv.write(row);
                    }
                    assertFalse(input.isRecycled());
                } finally {
                    if (input != source) input.recycle();
                    source.recycle();
                }
            }
        }
    }

    private String batch(String scene, Bitmap source, int round, boolean baseline) throws Exception {
        boolean color = scene.equals("color");
        boolean warm = scene.equals("warm");
        int total = source.getWidth() == 256 ? 100 : 1;
        test.runOnMainSync(() -> {
            view = new ImageView(context);
            view.setImageDrawable(color ? new ColorDrawable(Color.RED)
                    : new BitmapDrawable(context.getResources(), source));
            if (warm) capture(ImagePrivacy.MASK_NONE);
        });
        drain();
        int before = encodes.get();
        int received = deliveries.get();
        CountDownLatch gate = new CountDownLatch(1);
        // Force the same join window in all variants. Measure a cold burst separately from warm hits.
        worker.execute(() -> {
            try { gate.await(10, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        List<ImageWireframe> frames = new ArrayList<>(total);
        long start = System.nanoTime();
        try {
            test.runOnMainSync(() -> {
                long uiStart = System.nanoTime();
                for (int i = 0; i < total; i++) frames.add((ImageWireframe) capture(ImagePrivacy.MASK_NONE));
                submitNs = System.nanoTime() - uiStart;
            });
        } finally {
            gate.countDown();
        }
        drain();
        long elapsed = System.nanoTime() - start;
        HashSet<String> ids = new HashSet<>();
        for (ImageWireframe frame : frames) {
            if (!baseline) assertNotNull(scene, frame.getResourceId());
            if (frame.getResourceId() != null) ids.add(frame.getResourceId());
        }
        int compressed = encodes.get() - before;
        int delivered = deliveries.get() - received;
        // An old pool could recycle a borrowed raster. Keep that failure visible in
        // the measurements rather than treating an incomplete batch as a speedup.
        if (!baseline) assertEquals(total, delivered);
        assertTrue(delivered > 0);
        assertEquals(1, ids.size());
        if (!baseline) assertEquals(warm ? 0 : 1, compressed);
        Bitmap decoded = BitmapFactory.decodeByteArray(payload, 0, payload.length);
        assertNotNull(decoded);
        int w = decoded.getWidth();
        int h = decoded.getHeight();
        assertTrue(Color.red(decoded.getPixel(w / 4, h / 2)) > 200);
        if (!color) assertTrue(Color.blue(decoded.getPixel(3 * w / 4, h / 2)) > 200);
        decoded.recycle();
        return scene + "," + round + "," + total + "," + compressed + "," + delivered + "," + ids.size()
                + "," + submitNs + "," + elapsed + "," + w + "," + h + "," + payload.length
                + "," + ids.iterator().next() + "\n";
    }
}

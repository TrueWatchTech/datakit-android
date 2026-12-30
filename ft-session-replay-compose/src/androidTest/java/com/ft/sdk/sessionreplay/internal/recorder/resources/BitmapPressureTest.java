package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Debug;

import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ft.sdk.sessionreplay.internal.async.NoopDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;

import org.junit.Test;

import java.io.File;
import java.io.FileWriter;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.junit.Assert.*;

public class BitmapPressureTest {
    private final NoOpInternalLogger logger = new NoOpInternalLogger();
    private final WebPImageCompression webp = new WebPImageCompression(logger);

    @Test public void externalRgbaAndBudgetedWebPKeepTheirOutputContract() {
        Bitmap source = Bitmap.createBitmap(256, 128, Bitmap.Config.ARGB_8888);
        try {
            ByteBuffer rgba = ByteBuffer.allocate(source.getByteCount());
            while (rgba.hasRemaining()) rgba.putInt(0xff0000ff);
            rgba.rewind();
            source.copyPixelsFromBuffer(rgba);
            byte[] encoded = webp.compressBitmap(source);
            Bitmap decoded = BitmapFactory.decodeByteArray(encoded, 0, encoded.length);
            assertNotNull(decoded);
            assertTrue(Color.red(decoded.getPixel(0, 0)) > 220);
            decoded.recycle();
            WebPImageCompression.BudgetedResult fit = webp.compressBitmapWithBudget(source, .75f, encoded.length);
            assertArrayEquals(encoded, fit.getBytes());
            assertEquals(256, fit.getWidth());
            WebPImageCompression.BudgetedResult tooSmall = webp.compressBitmapWithBudget(source, .75f, 1);
            assertEquals(0, tooSmall.getBytes().length);
            assertEquals(192, tooSmall.getWidth());
            assertEquals(96, tooSmall.getHeight());
            assertFalse(source.isRecycled());
        } finally {
            source.recycle();
        }
    }

    @Test @SdkSuppress(minSdkVersion = 26)
    public void boundedCapturesRetainVersionsAndRetryRejectedPixels() throws Exception {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        List<String> delivered = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        ResourceItemCreationHandler queue = new ResourceItemCreationHandler(new NoopDataQueueHandler() {
            @Override public ResourceRecordedDataQueueItem addResourceItem(String id, byte[] bytes) {
                delivered.add(id);
                return null;
            }
        });
        PendingImageRequests requests = new PendingImageRequests(
                new BitmapCachesManager(new ResourcesLRUCache(), new BitmapPool(), logger),
                tasks::add, queue, bitmap -> {
                    colors.add(bitmap.getPixel(1, 1));
                    return webp.compressBitmap(bitmap);
                }, new MD5HashGenerator(logger), logger, PendingImageRequests.defaultBudget());
        Bitmap source = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888);
        List<String> results = new ArrayList<>();
        ResourceResolverCallback callback = new ResourceResolverCallback() {
            @Override public void onSuccess(String id) { results.add(id); }
            @Override public void onFailure() { results.add(null); }
        };
        try {
            long before = Debug.getPss();
            // Hold the executor while the UI submits one version 100 times, then eight new versions.
            long start = System.nanoTime();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                source.eraseColor(Color.RED);
                for (int i = 0; i < 100; i++) requests.resolve(source, null, callback);
                for (int i = 1; i <= 8; i++) {
                    source.eraseColor(Color.rgb(0, 25 * i, 0));
                    requests.resolve(source, null, callback);
                }
            });
            long queued = Debug.getPss();
            long reserved = requests.reservedBytes();
            assertEquals(8L * 1080 * 1920 * 4, reserved);
            assertEquals(8, tasks.size());
            assertEquals(1, results.size());
            assertNull(results.remove(0));
            while (!tasks.isEmpty()) tasks.remove().run();
            long drainNs = System.nanoTime() - start;
            assertEquals(107, results.size());
            assertEquals(8, colors.size());
            assertEquals(Color.RED, colors.get(0).intValue());
            assertEquals(0, requests.reservedBytes());
            assertEquals(1, new HashSet<>(results.subList(0, 100)).size());
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> requests.resolve(source, null, callback));
            tasks.remove().run();
            assertEquals(108, delivered.size());
            assertEquals(results, delivered);
            assertEquals(9, new HashSet<>(delivered).size());
            assertEquals(9, colors.size());
            assertEquals(0, requests.reservedBytes());
            File file = new File(InstrumentationRegistry.getInstrumentation().getTargetContext().getFilesDir(), "pressure.csv");
            try (FileWriter out = new FileWriter(file)) {
                out.write("reserved_B,before_pss_KiB,queued_pss_KiB,drain_ns,encodes,deliveries,rejected,retried\n");
                out.write(reserved + "," + before + "," + queued + "," + drainNs + "," + colors.size()
                        + "," + delivered.size() + ",1,1\n");
            }
        } finally {
            requests.reset(true);
            source.recycle();
        }
    }
}

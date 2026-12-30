package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.widget.ImageView;

import com.ft.sdk.sessionreplay.internal.async.NoopDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.async.ResourceRecordedDataQueueItem;
import com.ft.sdk.sessionreplay.internal.processor.RecordedQueuedItemContext;
import com.ft.sdk.sessionreplay.resources.DefaultDrawableCopier;
import com.ft.sdk.sessionreplay.resources.DrawableCopier;
import com.ft.sdk.sessionreplay.utils.DrawableUtils;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class PendingDrawableRequestsTest {
    private final Resources resources = RuntimeEnvironment.getApplication().getResources();
    private final NoOpInternalLogger logger = new NoOpInternalLogger();
    private final ManualExecutor worker = new ManualExecutor();
    private final ManualExecutor raster = new ManualExecutor();
    private final ResourcesLRUCache bytes = new ResourcesLRUCache();
    private final BitmapCachesManager cache = new BitmapCachesManager(new ResourcesLRUCache(), bytes, new BitmapPool(), logger);
    private final DrawableUtils utils = new DrawableUtils(logger, cache, raster);
    private final Bitmap pixels = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
    private final BitmapDrawable image = new BitmapDrawable(resources, pixels);
    private final List<RecordedQueuedItemContext> deliveries = new ArrayList<>();
    private final Result result = new Result();
    private int encodes;
    private boolean failEncode;
    private final PendingImageRequests requests = new PendingImageRequests(cache, worker,
            new ResourceItemCreationHandler(new NoopDataQueueHandler() {
                @Override public ResourceRecordedDataQueueItem addResourceItem(
                        String id, byte[] bytes, RecordedQueuedItemContext context) {
                    deliveries.add(context);
                    return null;
                }
            }), bitmap -> {
                if (failEncode) throw new IllegalArgumentException();
                return new byte[]{(byte) ++encodes};
            }, new MD5HashGenerator(logger), logger, 512);

    private DrawableCapture capture(Drawable source) {
        return capture(source, new DefaultDrawableCopier(), 8, null);
    }

    private DrawableCapture capture(Drawable source, DrawableCopier copier, int width, String key) {
        return new DrawableCapture(source, resources, resources.getDisplayMetrics(), copier, width, 8, key, utils);
    }

    private void submit(Drawable source) {
        requests.resolve(capture(source), null, result);
    }

    @Test public void coalescesWhileQueuedAndDeliversEveryContextEvenAfterAnotherCallbackThrows() {
        RecordedQueuedItemContext one = new RecordedQueuedItemContext(1L, null);
        RecordedQueuedItemContext two = new RecordedQueuedItemContext(2L, null);
        requests.resolve(capture(image), one, new Result() {
            @Override public void onSuccess(String id) { throw new IllegalStateException(); }
        });
        requests.resolve(capture(image), two, result);
        assertEquals(1, worker.getQueue().size());
        assertEquals(256L, requests.reservedBytes());
        worker.next();
        assertEquals(Arrays.asList(one, two), deliveries);
        assertEquals(0L, requests.reservedBytes());
        submit(image);
        assertTrue(worker.getQueue().isEmpty());
        assertEquals(2, result.success);
        assertEquals(1, encodes);
        bytes.clear();
        submit(image);
        worker.next();
        assertEquals(2, encodes);
        assertFalse(pixels.isRecycled());
    }

    @Test public void cannotJoinAfterCopyStartsAndOlderCompletionCannotRemoveNewerWork() {
        ColorDrawable color = new ColorDrawable(Color.BLUE);
        submit(color);
        worker.next();
        submit(color);
        assertEquals(1, worker.getQueue().size());
        raster.next();
        worker.next();
        raster.next();
        assertEquals(2, result.success);
        assertEquals(2, encodes);
        assertEquals(0, requests.reservedBytes());
    }

    @Test public void settingsStateAndCopierIdentityDoNotAliasAndExplicitKeysRemainReusable() {
        DrawableCopier first = (d, res) -> image;
        DrawableCopier other = (d, res) -> new BitmapDrawable(resources, pixels);
        requests.resolve(capture(image, first, 8, null), null, result);
        requests.resolve(capture(image, other, 8, null), null, result);
        requests.resolve(capture(image, first, 9, null), null, result);
        image.setLevel(10);
        requests.resolve(capture(image, first, 8, null), null, result);
        requests.resolve(capture(image, first, 8, "explicit"), null, result);
        assertEquals(5, worker.getQueue().size());
        while (!worker.getQueue().isEmpty()) worker.next();
        requests.resolve(capture(new BitmapDrawable(resources, pixels), other, 8, "explicit"), null, result);
        assertEquals(5, encodes);
        assertEquals(6, result.success);
        assertTrue(worker.getQueue().isEmpty());
    }

    @Test public void controlCopyPreservesCapturedStateBoundsAndTintIdentity() {
        ColorDrawable color = new ColorDrawable(Color.BLUE);
        int[] state = {android.R.attr.state_checked};
        Rect bounds = new Rect(1, 2, 3, 4);
        ColorStateList tint = ColorStateList.valueOf(Color.RED);
        ControlDrawableCopier copier = new ControlDrawableCopier(null, state, tint, bounds);
        ControlDrawableCopier identical = new ControlDrawableCopier(null, state, tint, bounds);
        assertEquals(capture(color, copier, 8, null).key, capture(color, identical, 8, null).key);
        state[0] = android.R.attr.state_pressed;
        bounds.setEmpty();
        Drawable copy = copier.copy(color, resources);
        assertNotSame(color, copy);
        assertEquals(new Rect(1, 2, 3, 4), copy.getBounds());
        assertArrayEquals(new int[]{android.R.attr.state_checked}, copy.getState());
        assertFalse(copier.matches(new ControlDrawableCopier(null, state, tint, bounds)));
        assertFalse(copier.matches(new ControlDrawableCopier(null, copy.getState(), null, copy.getBounds())));
    }

    @Test public void layerAndStateChangesInvalidateKeys() {
        ColorDrawable color = new ColorDrawable(Color.RED);
        LayerDrawable layer = new LayerDrawable(new Drawable[]{color});
        DrawableCapture.Key key = capture(layer).key;
        layer.setDrawable(0, new ColorDrawable(Color.GREEN));
        assertNotEquals(key, capture(layer).key);
        DrawableCapture.Key changed = capture(layer).key;
        layer.setState(new int[]{android.R.attr.state_checked});
        assertNotEquals(changed, capture(layer).key);
    }

    @Test public void wrapperChainIsWeakAndCollectedInputCompletesAsFailure() {
        ImageView view = new ImageView(RuntimeEnvironment.getApplication());
        view.setImageDrawable(new InsetDrawable(image, 1));
        DrawableCapture input = capture(image);
        assertFalse(input.key.detached);
        requests.resolve(input, null, result);
        assertEquals(0, requests.reservedBytes());
        input.key.clear(); // deterministic weak reference loss
        worker.next();
        assertEquals(1, result.failure);
        assertTrue(deliveries.isEmpty());
        assertEquals(0, requests.reservedBytes());
    }

    @Test public void detachedLayerAndBitmapSnapshotShareTheSameBudget() {
        LayerDrawable layers = new LayerDrawable(new Drawable[]{
                image, new InsetDrawable(new BitmapDrawable(resources, pixels), 0)
        });
        DrawableCapture input = capture(layers);
        assertTrue(input.key.detached);
        assertEquals(1, input.heldBitmaps().size());
        requests.resolve(input, null, result);
        submit(image);
        assertEquals(256, requests.reservedBytes());
        requests.resolve(pixels, null, result);
        assertEquals(512, requests.reservedBytes());
        submit(new BitmapDrawable(resources, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)));
        assertEquals(1, result.failure);
        requests.reset(true);
        assertEquals(4, result.failure);
        assertEquals(0, requests.reservedBytes());
        while (!worker.getQueue().isEmpty()) worker.next();
        assertEquals(4, result.failure);
        assertTrue(deliveries.isEmpty());
        assertFalse(pixels.isRecycled());
    }

    @Test public void oversizedFirstRequestAndPartialRetentionRollback() {
        Bitmap huge = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        ImageCaptureBudget budget = new ImageCaptureBudget(512);
        assertFalse(budget.retain(Arrays.asList(pixels, huge)));
        assertEquals(0, budget.reservedBytes());
        submit(new BitmapDrawable(resources, huge));
        assertTrue(worker.getQueue().isEmpty());
        assertEquals(1, result.failure);
        assertEquals(0, requests.reservedBytes());
    }

    @Test public void waiterLimitIsPerCaptureAndFailureCannotBlockAnotherDestination() {
        for (int i = 0; i < 130; i++) submit(image);
        assertEquals(2, result.failure);
        worker.next();
        assertEquals(128, result.success);
        assertEquals(128, deliveries.size());
        assertEquals(1, encodes);
    }

    @Test public void rasterBudgetFailureDoesNotPostDrawingOrStrandWaiters() {
        ColorDrawable color = new ColorDrawable(Color.RED);
        requests.resolve(capture(color, new DefaultDrawableCopier(), 17, null), null, result);
        worker.next();
        assertEquals(1, result.failure);
        assertTrue(raster.getQueue().isEmpty());
        assertEquals(0, requests.reservedBytes());
        submit(color);
        worker.next();
        raster.next();
        assertEquals(1, result.success);
    }

    @Test public void limitsDetachedObjectsWithoutRejectingJoins() {
        ColorDrawable first = new ColorDrawable(Color.RED);
        submit(first);
        for (int i = 1; i <= 64; i++) submit(new ColorDrawable(i));
        submit(first);
        assertEquals(64, worker.getQueue().size());
        assertEquals(1, result.failure);
        requests.reset(false);
        assertEquals(66, result.failure);
        submit(image);
        assertEquals(256, requests.reservedBytes());
        while (!worker.getQueue().isEmpty()) worker.next();
        assertEquals(1, result.success);
    }

    @Test public void rejectionOfEitherExecutorAndCopyOrCompressionFailureCompleteOnce() {
        worker.reject = true;
        submit(image);
        worker.reject = false;
        raster.reject = true;
        submit(new ColorDrawable(Color.RED));
        worker.next();
        raster.reject = false;
        requests.resolve(capture(image, (d, r) -> { throw new IllegalStateException(); }, 8, null), null, result);
        worker.next();
        failEncode = true;
        submit(image);
        worker.next();
        assertEquals(4, result.failure);
        assertEquals(0, requests.reservedBytes());
        failEncode = false;
        submit(image);
        worker.next();
        assertEquals(1, result.success);
        assertEquals(0, requests.reservedBytes());
    }

    @Test public void clearingWhileRasterIsQueuedCannotPublishIntoTheNewSession() {
        ColorDrawable color = new ColorDrawable(Color.BLUE);
        submit(color);
        worker.next();
        requests.reset(false);
        assertEquals(1, result.failure);
        raster.next();
        assertTrue(deliveries.isEmpty());
        assertEquals(0, requests.reservedBytes());
        submit(color);
        worker.next();
        raster.next();
        assertEquals(1, result.success);
        assertEquals(1, result.failure);
        color.setColor(Color.RED);
        submit(color);
        worker.next();
        raster.next();
        assertEquals(2, encodes);
    }

    private static class Result implements ResourceResolverCallback {
        int success;
        int failure;
        @Override public void onSuccess(String id) { success++; }
        @Override public void onFailure() { failure++; }
    }

    private static final class ManualExecutor extends ThreadPoolExecutor {
        boolean reject;

        ManualExecutor() {
            super(1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
        }

        @Override public void execute(Runnable task) {
            if (reject) throw new RejectedExecutionException();
            getQueue().add(task);
        }

        void next() { getQueue().remove().run(); }
    }
}

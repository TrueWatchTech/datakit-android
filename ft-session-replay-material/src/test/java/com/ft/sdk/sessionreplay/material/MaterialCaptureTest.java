package com.ft.sdk.sessionreplay.material;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.view.ContextThemeWrapper;
import android.view.View;

import androidx.test.core.app.ApplicationProvider;

import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.MapperTypeWrapper;
import com.ft.sdk.sessionreplay.TextAndInputPrivacy;
import com.ft.sdk.sessionreplay.internal.async.NoopDataQueueHandler;
import com.ft.sdk.sessionreplay.internal.recorder.ViewUtilsInternal;
import com.ft.sdk.sessionreplay.internal.recorder.resources.BitmapCachesManager;
import com.ft.sdk.sessionreplay.internal.recorder.resources.BitmapPool;
import com.ft.sdk.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper;
import com.ft.sdk.sessionreplay.internal.recorder.resources.ImageTypeResolver;
import com.ft.sdk.sessionreplay.internal.recorder.resources.MD5HashGenerator;
import com.ft.sdk.sessionreplay.internal.recorder.resources.ResourceResolver;
import com.ft.sdk.sessionreplay.internal.recorder.resources.ResourcesLRUCache;
import com.ft.sdk.sessionreplay.model.ImageWireframe;
import com.ft.sdk.sessionreplay.model.PlaceholderWireframe;
import com.ft.sdk.sessionreplay.model.ShapeWireframe;
import com.ft.sdk.sessionreplay.model.TextWireframe;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.recorder.MappingContext;
import com.ft.sdk.sessionreplay.recorder.SystemInformation;
import com.ft.sdk.sessionreplay.recorder.mapper.WireframeMapper;
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback;
import com.ft.sdk.sessionreplay.utils.DefaultViewIdentifierResolver;
import com.ft.sdk.sessionreplay.utils.DrawableUtils;
import com.ft.sdk.sessionreplay.utils.GlobalBounds;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.google.android.material.chip.Chip;
import com.google.android.material.floatingactionbutton.FloatingActionButton;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, qualifiers = "mdpi")
public class MaterialCaptureTest {
    private final NoOpInternalLogger logger = new NoOpInternalLogger();
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()) {
        @Override public void execute(Runnable task) { getQueue().add(task); }
    };
    private int encodes;
    private int started;
    private int finished;
    private final List<MapperTypeWrapper<?>> mappers = new MaterialExtensionSupport().getCustomViewMappers();
    private final AsyncJobStatusCallback jobs = new AsyncJobStatusCallback() {
        @Override public void jobStarted() { started++; }
        @Override public void jobFinished() { finished++; }
    };

    private Context theme() {
        return new ContextThemeWrapper(ApplicationProvider.getApplicationContext(),
                com.google.android.material.R.style.Theme_MaterialComponents_Light);
    }

    private MappingContext context(ImagePrivacy privacy) {
        BitmapCachesManager cache = new BitmapCachesManager(new ResourcesLRUCache(), new BitmapPool(), logger);
        ResourceResolver resolver = new ResourceResolver(cache, executor, null, new DrawableUtils(logger, cache, executor),
                bitmap -> { encodes++; return new byte[]{1}; }, logger, new MD5HashGenerator(logger),
                new NoopDataQueueHandler());
        DefaultImageWireframeHelper helper = new DefaultImageWireframeHelper(logger, resolver,
                DefaultViewIdentifierResolver.get(), new ViewUtilsInternal(), new ImageTypeResolver());
        return new MappingContext(new SystemInformation(new GlobalBounds(0, 0, 400, 300), 1, 1f, null),
                helper, false, TextAndInputPrivacy.MASK_ALL, privacy, null, null);
    }

    private void layout(View view, int width, int height) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
    }

    @SuppressWarnings("unchecked")
    private <T extends View> List<Wireframe> capture(T view, MappingContext context) {
        for (MapperTypeWrapper<?> entry : mappers) {
            if (entry.supportsView(view)) {
                WireframeMapper<T> mapper = (WireframeMapper<T>) entry.getMapper();
                List<Wireframe> frames = mapper.map(view, context, jobs, logger);
                Runnable task;
                while ((task = executor.getQueue().poll()) != null) task.run();
                assertEquals(started, finished);
                return frames;
            }
        }
        throw new AssertionError("Missing Material mapper for " + view.getClass());
    }

    @Test public void largeChipKeepsBackgroundAndMasksTextForEveryImagePrivacy() {
        Chip chip = new Chip(theme());
        chip.setText("Private account information");
        chip.setChipMinHeight(120f);
        layout(chip, 240, 120);
        assertTrue(chip.getChipDrawable().getIntrinsicHeight() >= 100);
        for (ImagePrivacy privacy : ImagePrivacy.values()) {
            List<Wireframe> frames = capture(chip, context(privacy));
            assertEquals(2, frames.size());
            assertTrue(frames.get(0) instanceof ImageWireframe);
            assertNotNull(((ImageWireframe) frames.get(0)).getResourceId());
            assertTrue(frames.get(1) instanceof TextWireframe);
            assertFalse(((TextWireframe) frames.get(1)).getText().contains("Private account"));
        }
    }

    @Test public void checkedChipWithIconsKeepsBackgroundAndOneLabelWhenImagePrivacyChanges() {
        Chip chip = new Chip(theme());
        chip.setText("Lakeside");
        chip.setChipIcon(new ColorDrawable(0xff123456));
        chip.setChipIconVisible(true);
        chip.setCloseIcon(new ColorDrawable(0xff654321));
        chip.setCloseIconVisible(true);
        chip.setCheckedIcon(new ColorDrawable(0xffabcdef));
        chip.setCheckedIconVisible(true);
        chip.setCheckable(true);
        chip.setChecked(true);
        layout(chip, 185, 60);
        assertTrue(chip.isChecked());
        MappingContext context = context(ImagePrivacy.MASK_NONE);
        for (ImagePrivacy privacy : ImagePrivacy.values()) {
            List<Wireframe> frames = capture(chip, context.copy(privacy, TextAndInputPrivacy.MASK_SENSITIVE_INPUTS));
            assertEquals(2, frames.size());
            assertTrue(frames.get(0) instanceof ImageWireframe);
            ImageWireframe background = (ImageWireframe) frames.get(0);
            assertNotNull(background.getResourceId());
            assertEquals("Lakeside", ((TextWireframe) frames.get(1)).getText());
        }
        assertEquals(1, encodes);
    }

    @Test public void fabUsesContentBoundsAndStateColorWithoutBackgroundEncoding() {
        FloatingActionButton fab = new FloatingActionButton(theme());
        fab.setUseCompatPadding(true);
        fab.setAlpha(0.75f);
        fab.setBackgroundTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_pressed}, new int[]{}},
                new int[]{0xff123456, 0xff987654}));
        layout(fab, 72, 72);
        Rect content = new Rect();
        fab.getMeasuredContentRect(content);
        MappingContext context = context(ImagePrivacy.MASK_NONE);
        Long id = null;
        for (int i = 0; i < 10; i++) {
            fab.setPressed(i % 2 == 0);
            List<Wireframe> frames = capture(fab, context);
            assertEquals(1, frames.size());
            ShapeWireframe shape = (ShapeWireframe) frames.get(0);
            if (id != null) assertEquals(id, shape.getId());
            id = shape.getId();
            assertEquals(content.left, shape.getX());
            assertEquals(content.top, shape.getY());
            assertEquals(content.width(), shape.getWidth());
            assertEquals(content.height(), shape.getHeight());
            assertEquals(content.width() / 2, shape.getShapeStyle().getCornerRadius().intValue());
            assertEquals(0.75f, shape.getShapeStyle().getOpacity().floatValue(), 0f);
            assertEquals(i % 2 == 0 ? "#123456ff" : "#987654ff", shape.getShapeStyle().getBackgroundColor());
        }
        assertEquals(0, started);
        assertEquals(0, encodes);
    }

    @Test public void fabRetainsForegroundAndMasksBothLayersWhenRequested() {
        FloatingActionButton fab = new FloatingActionButton(theme());
        fab.setImageBitmap(Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888));
        layout(fab, 64, 64);
        List<Wireframe> masked = capture(fab, context(ImagePrivacy.MASK_ALL));
        assertEquals(2, masked.size());
        assertTrue(masked.get(0) instanceof PlaceholderWireframe);
        assertTrue(masked.get(1) instanceof PlaceholderWireframe);
        assertEquals(0, started);
        assertEquals(0, encodes);

        List<Wireframe> visible = capture(fab, context(ImagePrivacy.MASK_NONE));
        assertEquals(2, visible.size());
        assertTrue(visible.get(0) instanceof ShapeWireframe);
        assertNotNull(((ImageWireframe) visible.get(1)).getResourceId());
        assertEquals(masked.get(0).getId(), visible.get(0).getId());
        assertEquals(masked.get(1).getId(), visible.get(1).getId());
        assertEquals(1, encodes);
    }
}

package com.ft.sdk.sessionreplay.internal.recorder.mapper;

import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LevelListDrawable;
import android.view.ContextThemeWrapper;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.Switch;

import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.TextAndInputPrivacy;
import com.ft.sdk.sessionreplay.model.ImageWireframe;
import com.ft.sdk.sessionreplay.model.ShapeWireframe;
import com.ft.sdk.sessionreplay.model.TextWireframe;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.recorder.MappingContext;
import com.ft.sdk.sessionreplay.recorder.SystemInformation;
import com.ft.sdk.sessionreplay.recorder.mapper.TextViewMapper;
import com.ft.sdk.sessionreplay.utils.DefaultColorStringFormatter;
import com.ft.sdk.sessionreplay.utils.DefaultViewBoundsResolver;
import com.ft.sdk.sessionreplay.utils.DefaultViewIdentifierResolver;
import com.ft.sdk.sessionreplay.utils.DrawableToColorMapper;
import com.ft.sdk.sessionreplay.utils.DrawableToColorMapperFactory;
import com.ft.sdk.sessionreplay.utils.GlobalBounds;
import com.ft.sdk.sessionreplay.utils.ImageWireframeHelper;
import com.ft.sdk.sessionreplay.utils.NoOpAsyncJobStatusCallback;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 28)
public class CheckableWireframeMapperTest {
    private final DefaultViewIdentifierResolver ids = DefaultViewIdentifierResolver.get();
    private final DefaultColorStringFormatter colors = DefaultColorStringFormatter.get();
    private final DefaultViewBoundsResolver bounds = DefaultViewBoundsResolver.get();
    private final DrawableToColorMapper backgrounds = DrawableToColorMapperFactory.getDefault();
    private final NoOpInternalLogger logger = new NoOpInternalLogger();
    private final NoOpAsyncJobStatusCallback callback = new NoOpAsyncJobStatusCallback();
    private final CheckBoxMapper mapper = new CheckBoxMapper(
            new TextViewMapper<>(ids, colors, bounds, backgrounds), ids, colors, bounds, backgrounds, logger);
    private int captures;
    private boolean reject;

    private ContextThemeWrapper viewContext() {
        return new ContextThemeWrapper(RuntimeEnvironment.application,
                RuntimeEnvironment.application.getResources().newTheme());
    }

    private MappingContext context(TextAndInputPrivacy inputs, ImagePrivacy images) {
        ImageWireframeHelper helper = (ImageWireframeHelper) Proxy.newProxyInstance(
                ImageWireframeHelper.class.getClassLoader(), new Class<?>[]{ImageWireframeHelper.class},
                (proxy, method, args) -> {
                    if ("createCompoundDrawableWireframes".equals(method.getName())) return Collections.emptyList();
                    assertEquals("createImageWireframeByDrawable", method.getName());
                    assertEquals(images, args[1]);
                    captures++;
                    return reject ? null : new ImageWireframe(7L, 0L, 0L, 24L, 24L, null,
                            null, null, null, "icon", null, false);
                });
        return new MappingContext(new SystemInformation(new GlobalBounds(0, 0, 360, 720), 1, 1f, null),
                helper, false, inputs, images, null, null);
    }

    private CheckBox checkBox() {
        CheckBox view = new CheckBox(viewContext(), null, 0);
        // Use a real DrawableContainer with two children even under Robolectric's StateListDrawable shadow.
        LevelListDrawable states = new LevelListDrawable();
        for (int state = 0; state < 2; state++) {
            GradientDrawable icon = new GradientDrawable();
            icon.setSize(24, 24);
            states.addLevel(state, state, icon);
        }
        view.setButtonDrawable(states);
        view.setBackground(null);
        view.layout(0, 0, 120, 48);
        return view;
    }

    private Wireframe indicator(CheckBox box, TextAndInputPrivacy inputs, ImagePrivacy images) {
        List<Wireframe> frames = mapper.map(box, context(inputs, images), callback, logger);
        assertEquals(2, frames.size());
        assertTrue(frames.get(0) instanceof TextWireframe);
        return frames.get(1);
    }

    @Test public void capturesBothCheckStatesWhenAllowed() {
        CheckBox box = checkBox();
        for (boolean checked : new boolean[]{true, false}) {
            box.setChecked(checked);
            assertTrue(indicator(box, TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
                    ImagePrivacy.MASK_NONE) instanceof ImageWireframe);
        }
        assertEquals(2, captures);
    }

    @Test public void maskedInputsNeverCaptureStateAndMaskedImagesKeepTheShape() {
        CheckBox box = checkBox();
        box.setChecked(true);
        for (TextAndInputPrivacy privacy : new TextAndInputPrivacy[]{
                TextAndInputPrivacy.MASK_ALL_INPUTS, TextAndInputPrivacy.MASK_ALL}) {
            ShapeWireframe masked = (ShapeWireframe) indicator(box, privacy, ImagePrivacy.MASK_NONE);
            assertNull(masked.getShapeStyle());
        }
        assertTrue(indicator(box, TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
                ImagePrivacy.MASK_ALL) instanceof ShapeWireframe);
        assertEquals(0, captures);
    }

    @Test public void unusableDrawableOrRejectedImageKeepsTheShape() {
        CheckBox box = checkBox();
        reject = true;
        assertTrue(indicator(box, TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
                ImagePrivacy.MASK_LARGE_ONLY) instanceof ShapeWireframe);
        assertEquals(1, captures);
        reject = false;
        LevelListDrawable oneState = new LevelListDrawable();
        oneState.addLevel(0, 0, new ColorDrawable(0xff000000));
        box.setButtonDrawable(oneState);
        assertTrue(indicator(box, TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
                ImagePrivacy.MASK_NONE) instanceof ShapeWireframe);
        box.setButtonDrawable(null);
        assertTrue(indicator(box, TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
                ImagePrivacy.MASK_NONE) instanceof ShapeWireframe);
        assertEquals(1, captures);
    }

    @Test public void onlyOrdinaryButtonsKeepTheSyntheticBorder() {
        ButtonMapper buttons = new ButtonMapper(ids, colors, bounds, backgrounds);
        for (Button button : new Button[]{new Button(viewContext(), null, 0),
                new Switch(viewContext(), null, 0)}) {
            button.setBackground(null);
            button.layout(0, 0, 120, 48);
            TextWireframe text = (TextWireframe) buttons.map(button,
                    context(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS, ImagePrivacy.MASK_NONE),
                    callback, logger).get(0);
            assertEquals(button instanceof Switch, text.getBorder() == null);
        }
    }
}

package com.ft.sdk.sessionreplay.material;

import android.view.ContextThemeWrapper;
import android.view.View;

import androidx.test.core.app.ApplicationProvider;

import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.TextAndInputPrivacy;
import com.ft.sdk.sessionreplay.material.internal.SliderWireframeMapper;
import com.ft.sdk.sessionreplay.model.ShapeWireframe;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.recorder.MappingContext;
import com.ft.sdk.sessionreplay.recorder.SystemInformation;
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter;
import com.ft.sdk.sessionreplay.utils.DefaultViewBoundsResolver;
import com.ft.sdk.sessionreplay.utils.GlobalBounds;
import com.ft.sdk.sessionreplay.utils.ViewIdentifierResolver;
import com.google.android.material.slider.Slider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.List;

import static com.ft.sdk.sessionreplay.TextAndInputPrivacy.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, qualifiers = "mdpi")
public class SliderWireframeMapperTest {
    private int lookups;
    private int formats;
    private String conflictingKey;
    private Slider slider;
    private final ViewIdentifierResolver ids = new ViewIdentifierResolver() {
        @Override public long resolveViewId(View view) { return 1L; }

        @Override public Long resolveChildUniqueIdentifier(View view, String key) {
            lookups++;
            return key.equals(conflictingKey) ? null : (long) key.hashCode();
        }
    };
    private final ColorStringFormatter colors = new ColorStringFormatter() {
        @Override public String formatColorAsHexString(int color) {
            throw new AssertionError("Expected an explicit alpha");
        }

        @Override public String formatColorAndAlphaAsHexString(int color, int alpha) {
            formats++;
            return color + "/" + alpha;
        }
    };
    private final SliderWireframeMapper mapper =
            new SliderWireframeMapper(ids, colors, DefaultViewBoundsResolver.get());

    @Before public void setUp() {
        slider = new Slider(new ContextThemeWrapper(ApplicationProvider.getApplicationContext(),
                com.google.android.material.R.style.Theme_MaterialComponents_Light));
        slider.measure(View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(60, View.MeasureSpec.EXACTLY));
        slider.layout(0, 0, 240, 60);
        slider.setValue(0.5f);
    }

    private List<Wireframe> capture(TextAndInputPrivacy privacy) {
        MappingContext context = new MappingContext(new SystemInformation(
                new GlobalBounds(0, 0, 240, 60), 1, 1f, null), null, false, privacy,
                ImagePrivacy.MASK_ALL, null, null);
        return mapper.map(slider, context, null, null);
    }

    @Test public void onlyComputeVisibleLayersAndRetainTrackAcrossPrivacyChanges() {
        List<Wireframe> visible = capture(MASK_SENSITIVE_INPUTS);
        assertEquals(3, visible.size());
        assertEquals(slider.getTrackWidth() / 2, ((ShapeWireframe) visible.get(1)).getWidth());
        for (TextAndInputPrivacy privacy : TextAndInputPrivacy.values()) {
            lookups = formats = 0;
            int count = privacy == MASK_SENSITIVE_INPUTS ? 3 : 1;
            for (int i = 0; i < 100; i++) {
                slider.setValue(i / 100f);
                List<Wireframe> frames = capture(privacy);
                assertEquals(count, frames.size());
                assertEquals(visible.get(0), frames.get(0));
            }
            assertEquals(100 * count, lookups);
            assertEquals(100 * count, formats);
        }
        slider.setValue(0.5f);
        assertEquals(visible, capture(MASK_SENSITIVE_INPUTS));
    }

    @Test public void onlyRequiredIdentifiersCanPreventMapping() {
        conflictingKey = "slider_thumb";
        assertEquals(1, capture(MASK_ALL).size());
        assertTrue(capture(MASK_SENSITIVE_INPUTS).isEmpty());
        conflictingKey = "slider_non_active_track";
        assertTrue(capture(MASK_ALL_INPUTS).isEmpty());
        assertTrue(capture(MASK_SENSITIVE_INPUTS).isEmpty());
    }
}

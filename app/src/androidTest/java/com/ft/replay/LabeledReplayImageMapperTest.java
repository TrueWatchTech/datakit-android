package com.ft.replay;

import android.content.Context;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ft.R;
import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.TextAndInputPrivacy;
import com.ft.sdk.sessionreplay.model.PlaceholderWireframe;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.recorder.MappingContext;
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class LabeledReplayImageMapperTest {
    private final LabeledReplayImageMapper mapper = new LabeledReplayImageMapper();
    // No image helper: placeholder mapping must not request any image resources.
    private final MappingContext mappingContext = new MappingContext(null, null, false,
            TextAndInputPrivacy.MASK_SENSITIVE_INPUTS, ImagePrivacy.MASK_NONE, null, null);
    private final AsyncJobStatusCallback noResourceJobs = new AsyncJobStatusCallback() {
        @Override
        public void jobStarted() {
            fail("Labeled images must not start resource collection");
        }

        @Override
        public void jobFinished() {
            fail("Labeled images must not have resource jobs");
        }
    };

    @Test
    public void sampleImagesProduceDistinctLabelsWithoutImageResources() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = themedContext();
            View sample = LayoutInflater.from(context).inflate(R.layout.activity_session_replay, null);
            int[] ids = {R.id.replay_image_a, R.id.replay_image_b, R.id.replay_image_c};
            String[] labels = {"A", "B", "C"};
            Long previousId = null;
            for (int i = 0; i < ids.length; i++) {
                LabeledReplayImageView view = sample.findViewById(ids[i]);
                assertNotNull(view.getDrawable());
                view.setReplayPlaceholderLabel(labels[i]);
                int sizePx = Math.round(80 * context.getResources().getDisplayMetrics().density);
                view.layout(0, 0, sizePx, sizePx);

                PlaceholderWireframe frame = map(view);
                assertEquals(labels[i], frame.getLabel());
                assertEquals("placeholder", frame.getType());
                assertTrue(frame.getWidth() > 58);
                assertEquals(sizePx / context.getResources().getDisplayMetrics().density,
                        frame.getWidth(), 1.0);
                assertEquals(frame.getWidth(), frame.getHeight());
                assertNotEquals(previousId, frame.getId());
                previousId = frame.getId();
            }
        });
    }

    @Test
    public void labelChangesKeepIdentityAndBlankLabelsUseDefault() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            LabeledReplayImageView view = new LabeledReplayImageView(themedContext());
            assertTrue(mapper.map(view, mappingContext, noResourceJobs, null).isEmpty());
            view.layout(0, 0, 240, 240);
            view.setReplayPlaceholderLabel("A");
            PlaceholderWireframe first = map(view);
            view.setReplayPlaceholderLabel("B");
            PlaceholderWireframe updated = map(view);
            assertEquals(first.getId(), updated.getId());
            assertEquals("B", updated.getLabel());
            view.setReplayPlaceholderLabel(null);
            assertEquals("Content Image", map(view).getLabel());
            view.setReplayPlaceholderLabel("  ");
            assertEquals("Content Image", map(view).getLabel());
        });
    }

    private PlaceholderWireframe map(LabeledReplayImageView view) {
        List<Wireframe> frames = mapper.map(view, mappingContext, noResourceJobs, null);
        assertEquals(1, frames.size());
        assertTrue(frames.get(0) instanceof PlaceholderWireframe);
        return (PlaceholderWireframe) frames.get(0);
    }

    private Context themedContext() {
        return new ContextThemeWrapper(
                InstrumentationRegistry.getInstrumentation().getTargetContext(), R.style.AppTheme);
    }
}

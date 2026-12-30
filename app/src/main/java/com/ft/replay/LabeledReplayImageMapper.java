package com.ft.replay;

import com.ft.sdk.sessionreplay.model.PlaceholderWireframe;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.recorder.MappingContext;
import com.ft.sdk.sessionreplay.recorder.mapper.WireframeMapper;
import com.ft.sdk.sessionreplay.utils.AsyncJobStatusCallback;
import com.ft.sdk.sessionreplay.utils.DefaultViewBoundsResolver;
import com.ft.sdk.sessionreplay.utils.DefaultViewIdentifierResolver;
import com.ft.sdk.sessionreplay.utils.GlobalBounds;
import com.ft.sdk.sessionreplay.utils.InternalLogger;

import java.util.Collections;
import java.util.List;

/** Maps the entire sample image view to a placeholder, including its background and padding. */
public class LabeledReplayImageMapper implements WireframeMapper<LabeledReplayImageView> {
    @Override
    public List<Wireframe> map(LabeledReplayImageView view, MappingContext mappingContext,
                               AsyncJobStatusCallback asyncJobStatusCallback,
                               InternalLogger internalLogger) {
        float density = view.getResources().getDisplayMetrics().density;
        GlobalBounds bounds = DefaultViewBoundsResolver.get().resolveViewGlobalBounds(view, density);
        if (bounds.getWidth() <= 0 || bounds.getHeight() <= 0) {
            return Collections.emptyList();
        }

        // This view explicitly opts into masking even when the global setting is MASK_NONE.
        // Do not resolve its drawable or start resource jobs: only geometry and label are recorded.
        return Collections.<Wireframe>singletonList(new PlaceholderWireframe(
                DefaultViewIdentifierResolver.get().resolveViewId(view),
                bounds.getX(), bounds.getY(), bounds.getWidth(), bounds.getHeight(),
                null, view.getReplayPlaceholderLabel()));
    }
}

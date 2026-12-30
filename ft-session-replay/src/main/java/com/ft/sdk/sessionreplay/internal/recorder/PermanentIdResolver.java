package com.ft.sdk.sessionreplay.internal.recorder;

import android.view.View;

import com.ft.sdk.feature.FeatureSdkCore;

import java.util.IdentityHashMap;
import java.util.Map;

/** Synchronous Heatmap lookup scoped to one tree, including AndroidView interop. */
final class PermanentIdResolver {
    private final FeatureSdkCore sdk;
    private final Map<View, Integer> siblingIndices = new IdentityHashMap<>();

    PermanentIdResolver(FeatureSdkCore sdk) {
        this.sdk = sdk;
    }

    String resolve(View view) {
        try {
            return sdk.resolvePermanentId(view, siblingIndices);
        } catch (RuntimeException | LinkageError ignored) {
            // A failed optional binding must not abort the rest of the snapshot.
            return null;
        }
    }

    void clear() {
        siblingIndices.clear();
    }

    // Standalone callers of TreeViewTraversal.traverse do not supply a FeatureSdkCore.
    static String standalone(View view) {
        if (Legacy.sdk == null) return null;
        try {
            return Legacy.sdk.resolvePermanentId(view);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static final class Legacy {
        static final FeatureSdkCore sdk = findAgent();

        private static FeatureSdkCore findAgent() {
            try {
                return (FeatureSdkCore) Class.forName("com.ft.sdk.SessionReplayManager")
                        .getMethod("get").invoke(null);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return null;
            }
        }
    }
}

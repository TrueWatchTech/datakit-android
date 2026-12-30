package com.ft.sdk.sessionreplay.internal.utils;

import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;

import com.ft.sdk.sessionreplay.Supplier;
import com.ft.sdk.sessionreplay.utils.InternalLogger;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;

import java.util.concurrent.Callable;

public class InvocationUtils {

    // Resolve compileOnly class literals inside the guard, once at each caller's initialization.
    @Nullable
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public static <T> Class<T> resolveOptionalClass(Supplier<Class<T>> reference) {
        try {
            return reference.get();
        } catch (NoClassDefFoundError missingDependency) {
            return null;
        }
    }

    public <R> R safeCallWithErrorLogging(
            InternalLogger logger,
            Callable<R> call,
            String failureMessage
    ) {
        try {
            return call.call();
        } catch (Exception e) {
            logger.e("InvocationUtils", failureMessage);
        }
        return null;
    }

    public <R> R safeCallWithErrorLogging(
            Callable<R> call,
            String failureMessage
    ) {
        return safeCallWithErrorLogging(
                new NoOpInternalLogger(),
                call,
                failureMessage
        );
    }
}

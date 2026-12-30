package com.ft.plugin.garble.asm;

import com.android.build.api.instrumentation.AsmClassVisitorFactory;
import com.android.build.api.instrumentation.ClassContext;
import com.android.build.api.instrumentation.ClassData;
import com.android.build.api.instrumentation.InstrumentationParameters;
import com.ft.plugin.garble.bytecode.FTComposeVisitor;

import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.objectweb.asm.ClassVisitor;

/** A single pass over project bytecode for both optional Compose Replay hooks. */
public abstract class FTComposeTransform implements AsmClassVisitorFactory<FTComposeTransform.Parameters> {
    public interface Parameters extends InstrumentationParameters {
        @Input ListProperty<String> getIgnorePackages();
        @Input Property<String> getAsmVersion();
        @Input Property<Boolean> getInstrumentImages();
        @Input Property<Boolean> getInstrumentSemantics();
    }

    @Override public boolean isInstrumentable(ClassData data) {
        return FTComposeVisitor.accepts(data.getClassName(), getParameters().get().getIgnorePackages().get());
    }

    @Override public ClassVisitor createClassVisitor(ClassContext context, ClassVisitor next) {
        Parameters options = getParameters().get();
        int api = FTTransform.asmApi(options.getAsmVersion().get());
        // A variant may include Replay with neither hook or only the older image hook.
        return new FTComposeVisitor(api, next, options.getInstrumentImages().get(),
                options.getInstrumentSemantics().get(), owner -> context.loadClassData(owner.replace('/', '.')) != null);
    }
}

package com.ft.sdk.sessionreplay.material;

import androidx.cardview.widget.CardView;

import com.ft.sdk.sessionreplay.ExtensionSupport;
import com.ft.sdk.sessionreplay.MapperTypeWrapper;
import com.ft.sdk.sessionreplay.material.internal.CardWireframeMapper;
import com.ft.sdk.sessionreplay.material.internal.ChipWireframeMapper;
import com.ft.sdk.sessionreplay.material.internal.FloatingActionButtonWireframeMapper;
import com.ft.sdk.sessionreplay.material.internal.MaterialDrawableToColorMapper;
import com.ft.sdk.sessionreplay.material.internal.MaterialOptionSelectorDetector;
import com.ft.sdk.sessionreplay.material.internal.SliderWireframeMapper;
import com.ft.sdk.sessionreplay.material.internal.TabWireframeMapper;
import com.ft.sdk.sessionreplay.recorder.OptionSelectorDetector;
import com.ft.sdk.sessionreplay.recorder.mapper.TextViewMapper;
import com.ft.sdk.sessionreplay.utils.ColorStringFormatter;
import com.ft.sdk.sessionreplay.utils.DefaultColorStringFormatter;
import com.ft.sdk.sessionreplay.utils.DefaultViewBoundsResolver;
import com.ft.sdk.sessionreplay.utils.DefaultViewIdentifierResolver;
import com.ft.sdk.sessionreplay.utils.DrawableToColorMapper;
import com.ft.sdk.sessionreplay.utils.DrawableToColorMapperFactory;
import com.ft.sdk.sessionreplay.utils.ViewBoundsResolver;
import com.ft.sdk.sessionreplay.utils.ViewIdentifierResolver;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.slider.Slider;
import com.google.android.material.tabs.TabLayout;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Adds Session Replay support for Material components such as chips, sliders and buttons.
 * Call {@code config.addExtensionSupport(new MaterialExtensionSupport())} on the
 * {@code FTSessionReplayConfig} before initializing Replay.
 *
 * <p>Chip backgrounds are recorded even when image privacy is {@code MASK_ALL}.
 * Chip labels follow the configured text privacy policy.</p>
 */
public class MaterialExtensionSupport implements ExtensionSupport {

    private final ViewIdentifierResolver viewIdentifierResolver = DefaultViewIdentifierResolver.get();
    private final ColorStringFormatter colorStringFormatter = DefaultColorStringFormatter.get();
    private final ViewBoundsResolver viewBoundsResolver = DefaultViewBoundsResolver.get();
    private final MaterialDrawableToColorMapper materialDrawableToColorMapper = new MaterialDrawableToColorMapper();
    private final DrawableToColorMapper drawableToColorMapper = DrawableToColorMapperFactory.getDefault(Collections.singletonList(materialDrawableToColorMapper));

    @Override
    public List<MapperTypeWrapper<?>> getCustomViewMappers() {
        SliderWireframeMapper sliderWireframeMapper = new SliderWireframeMapper(
                viewIdentifierResolver,
                colorStringFormatter,
                viewBoundsResolver
        );

        TabWireframeMapper tabWireframeMapper = new TabWireframeMapper(
                viewIdentifierResolver,
                viewBoundsResolver,
                new TextViewMapper(
                        viewIdentifierResolver,
                        colorStringFormatter,
                        viewBoundsResolver,
                        drawableToColorMapper
                )
        );


        CardWireframeMapper cardWireframeMapper = new CardWireframeMapper(
                viewIdentifierResolver,
                colorStringFormatter,
                viewBoundsResolver,
                drawableToColorMapper
        );
        ChipWireframeMapper chipWireframeMapper = new ChipWireframeMapper(
                viewIdentifierResolver,
                colorStringFormatter,
                viewBoundsResolver,
                drawableToColorMapper
        );
        // Keep the built-in ButtonMapper's background and icon handling, without its fallback border.
        TextViewMapper<MaterialButton> materialButtonMapper = new TextViewMapper<>(
                viewIdentifierResolver,
                colorStringFormatter,
                viewBoundsResolver,
                DrawableToColorMapperFactory.getDefault()
        );

        FloatingActionButtonWireframeMapper fabMapper = new FloatingActionButtonWireframeMapper(
                viewIdentifierResolver, colorStringFormatter, viewBoundsResolver
        );

        return new ArrayList<>(Arrays.asList(
                new MapperTypeWrapper<>(Slider.class, sliderWireframeMapper),
                new MapperTypeWrapper<>(TabLayout.TabView.class, tabWireframeMapper),
                new MapperTypeWrapper<>(CardView.class, cardWireframeMapper),
                new MapperTypeWrapper<>(Chip.class, chipWireframeMapper),
                new MapperTypeWrapper<>(MaterialButton.class, materialButtonMapper),
                new MapperTypeWrapper<>(FloatingActionButton.class, fabMapper::map)
        )
        );
    }

    @Override
    public List<OptionSelectorDetector> getOptionSelectorDetectors() {
        return new ArrayList<>(Collections.singletonList(new MaterialOptionSelectorDetector()));
    }

    @Override
    public List<DrawableToColorMapper> getCustomDrawableMapper() {
        return new ArrayList<>(Collections.singletonList(materialDrawableToColorMapper));
    }
}

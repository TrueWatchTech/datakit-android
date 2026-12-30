# Keep the Compose internals class name. We need this in the SR recorder.
-keepnames class androidx.compose.runtime.Composition
-keepnames class androidx.compose.ui.platform.ComposeView
-keepnames class androidx.compose.material.DefaultButtonColors
-keep class androidx.compose.ui.platform.WrappedComposition {
    <fields>;
}
-keepclassmembers class androidx.compose.ui.platform.AbstractComposeView {
    <fields>;
}
-keepclassmembers class androidx.compose.ui.platform.AndroidComposeView {
     <fields>;
}
# BasicText can use different elements for plain, styled and selectable text.
-keep,allowoptimization class androidx.compose.foundation.text.modifiers.TextStringSimpleElement {
    *** color;
    java.lang.String text;
    *** style;
}
-keep,allowoptimization class androidx.compose.foundation.text.modifiers.TextAnnotatedStringElement {
    *** color;
}
-keep,allowoptimization class androidx.compose.foundation.text.modifiers.SelectableTextAnnotatedStringElement {
    *** color;
}
-keep interface androidx.compose.ui.graphics.ColorProducer {
    public abstract long *();
}
-keepclassmembers class androidx.compose.ui.text.style.TextOverflow {
    int value;
}
-keep class androidx.compose.material.CheckDrawingCache {
     <fields>;
}
-keep class androidx.compose.material.CheckboxKt$CheckboxImpl$1$1 {
     <fields>;
}
-keep class androidx.compose.material.RadioButtonKt$RadioButton$2$1 {
     <fields>;
}
-keep class androidx.compose.ui.draw.DrawBehindElement {
     <fields>;
}
-keep class androidx.compose.foundation.BackgroundElement {
     <fields>;
}
# Compose 1.4 uses the pre-Modifier.Node implementations read by ComposeReflection.
-keep,allowoptimization class androidx.compose.foundation.Background {
    *** color;
    *** shape;
}
-keep,allowoptimization class androidx.compose.foundation.layout.PaddingModifier {
    float start;
    float top;
    float end;
    float bottom;
}
-keep class androidx.compose.ui.node.LayoutNode {
     *;
}
-keep class androidx.compose.ui.node.NodeChain {
    <fields>;
}
-keep class androidx.compose.ui.Modifier$Node{
    <fields>;
}
-keep,allowoptimization class coil3.compose.internal.ContentPainterNode {
    *** painter;
}
# Coil 3 exposes StateFlow<State>. Replay reads the flow directly and reflects only these getters.
-keep,allowoptimization class coil3.compose.AsyncImagePainter {
    public *** getState();
}
-keep,allowoptimization interface coil3.compose.AsyncImagePainter$State {
    public *** getPainter();
}

-keep class androidx.compose.ui.semantics.SemanticsNode {
     <fields>;
}
-keep class androidx.compose.ui.draw.PainterElement {
     <fields>;
}
-keep class androidx.compose.ui.draw.PainterModifierNodeElement {
     <fields>;
}
-keep class androidx.compose.ui.graphics.vector.VectorPainter {
     <fields>;
}
-keep class androidx.compose.ui.graphics.painter.BitmapPainter {
     <fields>;
}
-keep class androidx.compose.ui.graphics.vector.VectorComponent {
     <fields>;
}
-keep class androidx.compose.ui.graphics.vector.DrawCache {
     <fields>;
}
-keep class androidx.compose.ui.graphics.AndroidImageBitmap {
     <fields>;
}
-keep,allowoptimization class coil.compose.ContentPainterElement {
    *** painter;
}
-keep,allowoptimization class coil.compose.ContentPainterModifier {
    *** painter;
}
# Coil 2 exposes State directly. The state painter stays available during a crossfade.
-keep,allowoptimization class coil.compose.AsyncImagePainter {
    public *** getState();
}
-keep,allowoptimization class coil.compose.AsyncImagePainter$State {
    public *** getPainter();
}
-keep class androidx.compose.foundation.layout.PaddingElement{
    <fields>;
}
-keep class androidx.compose.ui.graphics.GraphicsLayerElement{
    <fields>;
}
-keep class androidx.compose.ui.text.ParagraphInfo{
    <fields>;
}
-keep class androidx.compose.ui.text.AndroidParagraph{
    <fields>;
}
-keep class androidx.compose.ui.text.android.TextLayout{
    <fields>;
}

# Older Replay Core implementations may only expose the field.
-keepclassmembers class com.ft.sdk.sessionreplay.recorder.MappingContext {
    public com.ft.sdk.sessionreplay.recorder.InteropViewCallback getInteropViewCallback();
    com.ft.sdk.sessionreplay.recorder.InteropViewCallback interopViewCallback;
}

# Only the Material 2 draw lambdas used to read control colors.
-keep class androidx.compose.material.RadioButtonKt$RadioButton$1$1 {
    *** $radioColor;
}
-keep class androidx.compose.material.SwitchKt$SwitchImpl$2$1 {
    *** $trackColor$delegate;
}
-keep class androidx.compose.material.SliderKt$Track$1** {
    *** $activeTrackColor;
    *** $inactiveTrackColor;
}
-keep class androidx.compose.material.ProgressIndicatorKt$*ProgressIndicator$1** {
    long $color;
    long $backgroundColor;
    *** $stroke;
}
-keep class androidx.compose.foundation.BorderModifierNodeElement {
    float width;
    *** brush;
    *** shape;
}
-keep class androidx.compose.foundation.BorderKt$border$2$1 {
    float $width;
    *** $brush;
}
-keep class androidx.compose.ui.draw.DrawContentCacheModifier {
    *** onBuildDrawCache;
}
-keep class androidx.compose.ui.draw.DrawWithContentElement {
    *** onDraw;
}
-keep class androidx.compose.material.TextFieldKt$drawIndicatorLine$1 {
    *** $indicatorBorder;
}
-keepnames class androidx.compose.material.OutlinedTextFieldKt$outlineCutout$1

# Optional Material 3 decorations and D8 capture layouts. Unknown signatures fall back.
-keepnames class androidx.compose.material3.MinimumInteractiveModifier
-keepnames class androidx.compose.material3.ThumbElement
-keepnames interface androidx.compose.ui.graphics.Shape
-keepnames class androidx.compose.foundation.text.TextFieldSizeElement
-keep class androidx.compose.ui.layout.LayoutIdElement { *** layoutId; }
-keep class androidx.compose.ui.draw.DrawWithCacheElement { *** onBuildDrawCache; }
-keepclassmembers class androidx.compose.ui.semantics.SemanticsNode { boolean isTransparent$ui(); }
-keep class androidx.compose.material3.CheckDrawingCache { *** checkPath; }
-keep class androidx.compose.material3.IndicatorLineElement {
    *** colors;
    boolean enabled;
    boolean isError;
    float *IndicatorLineThickness;
}
-keep class androidx.compose.material3.TextFieldColors { long *IndicatorColor; }
-keep,allowshrinking class androidx.compose.material3.CheckboxKt$$ExternalSyntheticLambda*,
    androidx.compose.material3.RadioButtonKt$$ExternalSyntheticLambda*,
    androidx.compose.material3.DatePickerKt$$ExternalSyntheticLambda*,
    androidx.compose.material3.TimePickerKt$$ExternalSyntheticLambda*,
    androidx.compose.material3.carousel.CarouselItemScopeImpl$$ExternalSyntheticLambda*,
    androidx.compose.material3.pulltorefresh.PullToRefreshDefaults$$ExternalSyntheticLambda*,
    androidx.compose.material3.ProgressIndicatorKt$$ExternalSyntheticLambda*,
    androidx.compose.material3.SliderDefaults$$ExternalSyntheticLambda*,
    androidx.compose.material3.DividerKt$$ExternalSyntheticLambda*,
    androidx.compose.material3.ModalBottomSheetKt$$ExternalSyntheticLambda*,
    androidx.compose.material3.internal.TextFieldImplKt$$ExternalSyntheticLambda* {
    *** f$*;
}

# Optional Material 3 picker and carousel draw data. Do not retain unrelated application callbacks.
-keep,allowshrinking class androidx.compose.ui.semantics.AppendedSemanticsElement { *** properties; }
-keep,allowshrinking class androidx.compose.foundation.shape.GenericShape { *** builder; }
-keepnames interface androidx.compose.ui.unit.Density
-keepnames class androidx.compose.material3.AnalogTimePickerState
-keepnames class androidx.compose.material3.ClockDialModifier
-keepnames class androidx.compose.material3.pulltorefresh.PullToRefreshElement
-keep,allowshrinking class androidx.compose.material3.carousel.CarouselItemScopeImpl { *** itemInfo; }
-keep,allowshrinking class androidx.compose.material3.carousel.CarouselItemDrawInfoImpl { *** maskRectState$delegate; }
-keep,allowshrinking class androidx.compose.material3.SelectedRangeInfo {
    long gridStartCoordinates;
    long gridEndCoordinates;
    boolean firstIsSelectionStart;
    boolean lastIsSelectionEnd;
}
-keep,allowshrinking class androidx.compose.material3.DatePickerColors { long dayInSelectionRangeContainerColor; }
-keep,allowshrinking class androidx.compose.material3.TimePickerColors {
    long selectorColor;
    long clockDialSelectedContentColor;
    long clockDialUnselectedContentColor;
}

# Non-semantic Material 3 decoration slots. Keep only the modifier names used to identify them.
-keepnames class androidx.compose.foundation.layout.LayoutWeightElement
-keepnames class androidx.compose.foundation.layout.IntrinsicHeightElement
-keepnames class androidx.compose.foundation.layout.PaddingValuesElement
-keepnames class androidx.compose.foundation.layout.SizeElement
-keepnames class androidx.compose.animation.EnterExitTransitionElement
-keepnames class androidx.compose.material3.ExposedDropdownMenuAnchorElement

# Identify the default Material 3 track decorations without retaining application callbacks.
-keepnames class androidx.compose.material3.DividerKt
-keepnames class androidx.compose.material3.SliderColors
-keepnames class androidx.compose.material3.SliderDefaults$Track$*
-keep,allowshrinking class androidx.compose.material3.SliderState { int steps; }
-keep,allowshrinking class androidx.compose.material3.RangeSliderState { int steps; }

# Named Material slots and theme values still exist when R8 rewrites the draw lambda.
-keepnames class androidx.compose.foundation.layout.FillElement
-keep,allowshrinking enum androidx.compose.material3.SliderComponents { <fields>; }
-keep,allowshrinking enum androidx.compose.material3.RangeSliderComponents { <fields>; }
-keep interface androidx.compose.runtime.CompositionLocalMap {
    public *** get(androidx.compose.runtime.CompositionLocal);
}
-keepnames class androidx.compose.material3.ColorSchemeKt
-keepclassmembers class androidx.compose.material3.ColorSchemeKt {
    static *** LocalColorScheme;
}
-keepnames class androidx.compose.material3.ColorScheme
-keepclassmembers class androidx.compose.material3.ColorScheme {
    long primary;
    long onPrimary;
    long secondaryContainer;
    long outlineVariant;
}

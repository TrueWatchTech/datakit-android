# replay-compose 0.1.11

1. With `ft-plugin` 1.3.10, opt into `FTExt.instrumentComposeImages` for decorative images with a null content description and `FTExt.instrumentComposeSemantics` for missing layout backgrounds and decorations. Both default to `false` and respect privacy overrides.
2. Fixed missing or misplaced images during scrolling, clipping and Coil 2/3 crossfades. Under `MASK_LARGE_ONLY`, Replay masks a source bitmap if either dimension reaches 100 dp. Smaller asynchronously loaded images can now be visible.
3. Improved Material 2 and 3 control colors, states, text positioning and rendering in R8 builds. Input masking hides interactive slider values, switch thumb content and segmented button selection while preserving read-only progress indicators.
4. Reduced repeated traversal and image encoding, and improved cache reuse under memory pressure. Fixed a crash with Core 0.1.8 and earlier. Use matching Core and Compose versions for full image support.

---

# replay-compose 0.1.11-beta03

1. With `ft-plugin` 1.3.10-beta01 or later, set `FTExt.instrumentComposeSemantics = true` to capture missing backgrounds and their decorations on Compose layouts such as `Box` and `Spacer`. The marker preserves explicit semantics and privacy overrides. It skips empty modifiers and common size, fill and padding-only chains. Capturing more controls can increase recording work. Custom Canvas drawings remain unsupported.
2. Fixed missing Compose content in minified apps where R8 renamed `AbstractComposeView` or boxed `Color`. Replay now uses these public types directly and preserves the background and padding fields it reads on Compose 1.4.
3. Fixed missing images when a scrolling viewport clips them before asynchronous image processing finishes. Use Session Replay Core 0.1.11-beta03 with this extension.
4. Reduced repeated drawing and encoding of circular progress indicators when a screen contains more than eight distinct progress values.
5. AndroidView interop now reads the current recording callback directly, removing reflective lookups on each traversal.
6. Improved reuse of Painter snapshots when a sequence of icons exceeds the cache capacity. View changes allow immediate replacement of old entries. The cache now shrinks under memory pressure.
7. Reduced repeated traversal of Compose Material text fields, segmented buttons, sliders and passive controls.
8. Fixed input masking of segmented buttons on Material 3 layouts where Compose UI 1.6 does not expose the layout inspection methods used for icons.
9. Fixed a crash when the Painter snapshot cache queried View information unavailable in Session Replay Core 0.1.8 and earlier. Older versions without View information use time-based cache eviction.

---
# replay-compose 0.1.11-beta02

1. Capture the current image during Coil 2 and 3 crossfades in `AsyncImage` and `Image(rememberAsyncImagePainter(...))`, including in R8 builds. The same image privacy settings apply.
2. With `ft-plugin` 1.3.10-alpha01, set `FTExt.instrumentComposeImages = true` in the application module to recognize Foundation `Image`, Material 2 and 3 `Icon`, and Coil 2 and 3 `AsyncImage` calls with a null content description. This option is off by default. The Replay marker preserves existing accessibility roles, image masking and hidden content. Custom Canvas drawings remain unsupported.

---
# replay-compose 0.1.11-beta01

Runtime behavior matches 0.1.11-alpha05.

**Highlights since 0.1.10**

1. Replay preserves more Material 2 and Material 3 control colors and states, including progress indicators, dividers and text field outlines in R8 builds. Input masking hides interactive slider values and switch thumb content.
2. Replay corrects image clipping and positioning, reuses unchanged images and skips bitmap copies for masked images when using the built-in image helper.
3. The Maven sources JAR includes Kotlin sources.

---
# replay-compose 0.1.11-alpha05

1. Use Compose semantics and measured layout when R8 rewrites Material drawing callbacks. Read-only progress no longer gains a slider thumb. Interactive sliders remain hidden under input masking.
2. Preserve text field outlines, input insets and control states in minified builds. When exact drawing colors are unavailable, Replay uses the thumb color, local Material theme or a contrasting default. Custom styling can differ.
3. Recover custom sRGB colors for supported Material 3 linear progress indicators and 1 dp dividers after R8 renaming. Preserve progress gaps, rounded caps and default stop markers when the drawing parameters can be verified.

---
# replay-compose 0.1.11-alpha04

1. Preserve Compose wide-gamut colors when converting to sRGB and read Replay alpha correctly for checkbox marks and contrasting control colors.
2. Capture Material 2 control colors for switches, sliders, progress indicators, disabled checkboxes and radio buttons. Normalize slider values relative to the start of the range.
3. Restore solid backgrounds behind visible content, tab indicators, outlined button borders and text field decorations, including disabled fields on newer Compose versions.
4. Improve Material 3 Replay colors for checkboxes, radios, switches, sliders, progress indicators, text fields, chips, segmented buttons and navigation. Preserve rounded backgrounds and skip unplaced input fields.
5. Restore dialog dimming and modal bottom sheet scrims over full-screen Compose backgrounds.
6. Hide interactive slider values and switch thumb content when input masking is enabled.
7. Clip lazy list content and Material 3 carousel items to their visible areas and avoid displaying idle pull-to-refresh indicators.
8. Restore Material 3 calendar numbers, date range highlights, analog time picker markings and read-only checkbox and radio states when recording is permitted.
9. Use Compose's resolved default font size and measured input and app bar title bounds to prevent clipped Replay text.
10. Restore Material 3 segmented button checks, end caps and exposed dropdown arrows where privacy settings allow. Approximate standard elevated button shadows.
11. Restore Material 3 slider ticks, track end markers, inner corners and determinate progress stop indicators. Capture horizontal and vertical dividers in lists and tab rows without duplicating tab indicators.
12. Include Compose Kotlin sources in the Maven sources JAR so IDEs can open the original code.

---
# replay-compose 0.1.11-alpha02

1. Reduced repeated Compose semantics and modifier lookups while recording snapshots. Optional reflection metadata is now loaded on first use.
2. Skipped bitmap copies for masked Compose images when using the built-in image helper, preserving placeholder bounds and privacy overrides.
3. Reuse unchanged images with compatible Replay versions. Keep copying images for older or custom image helpers.
4. Capture dynamic BasicText colors for plain, styled and selectable text, and avoid looking up absent text modifiers on older Compose versions.
5. Record images at (0, 0) that fill their Compose root outside Compose scroll containers.
6. Preserve vector colors, image tint and opacity when capturing supported Compose painters. Use the painter's layout size for partially clipped images.
7. Align embedded Compose content and touch privacy regions with the host view's screen position so native headers remain visible in Replay.
8. Apply Compose image clipping to the correct edges so cropped images retain their intended size and alignment in Replay.
9. Classify Compose images by source bitmap size for MASK_LARGE_ONLY. Local and asynchronously loaded images are masked when either dimension reaches 100 dp. Smaller async images are now visible under this policy.

---
# replay-compose 0.1.10
1. No Changed

---
# replay-compose 0.1.10-alpha01
1. Aligned with Session Replay 0.1.10-alpha01 for Window focus forwarding and recorder ownership handoff fixes. No module-specific API or behavior changes.

---
# replay-compose 0.1.9
1. Aligned with Session Replay 0.1.9 for external recorder support, segment compression fixes, percentage sampling configuration and opt-in Heatmap behavior. No module-specific API or behavior changes.

---
# replay-compose 0.1.9-beta01
1. Same as version 0.1.9-alpha07.

---
# replay-compose 0.1.9-alpha07
1. Aligned with Session Replay 0.1.9-alpha07 for runtime sampling visibility and percentage sampling metadata; no module-specific changes.

---
# replay-compose 0.1.9-alpha05
1. Aligned with Session Replay 0.1.9-alpha05 for percentage sampling configuration; no module-specific changes.

---
# replay-compose 0.1.9-alpha04
1. Aligned with Session Replay 0.1.9-alpha04 for the opt-in Heatmap setting; no module-specific changes.

---
# replay 0.1.9-alpha03
1. Aligned with Session Replay 0.1.9-alpha03 for the segment compression format fix.

---
# replay-compose 0.1.9-alpha02
1. No changes.

---
# replay-compose 0.1.9-alpha01
1. No changes.

---
# replay-compose 0.1.8
1. No changes.

---
# replay-compose 0.1.8-alpha01
1. No Changed

---
# replay-compose 0.1.7
1. No Changed

---
# replay-compose 0.1.5
1. No Changed

---
# replay-compose 0.1.4
1. Fixed a crash when recording `AndroidView` interop nodes with Session Replay core implementations that do not expose `MappingContext.getInteropViewCallback()`.
2. Added consumer ProGuard rules to keep the `MappingContext` AndroidView interop callback accessors used by Compose replay.
3. Improved KDoc for Compose Session Replay privacy `Modifier` APIs, Compose extension support, text truncation modes, and image wireframe helpers to make Kotlin and Compose integration clearer in IDEs.

---
# replay-compose 0.1.4-beta01
1. No Changed

---
# replay-compose 0.1.4-alpha03
1. Improved KDoc for Compose Session Replay privacy `Modifier` APIs, Compose extension support, text truncation modes, and image wireframe helpers to make Kotlin and Compose integration clearer in IDEs.

---
# replay-compose 0.1.4-alpha02
1. No Changed

---
# replay-compose 0.1.4-alpha01
1. Fixed a crash when recording `AndroidView` interop nodes with Session Replay core implementations that do not expose `MappingContext.getInteropViewCallback()`.
2. Added consumer ProGuard rules to keep the `MappingContext` AndroidView interop callback accessors used by Compose replay.

---
# replay-compose 0.1.3
1. Added Jetpack Compose Session Replay support for `ComposeView` and `AndroidComposeView`.
2. Added replay support for common Compose components, including text, text fields, buttons, images, sliders, switches, checkboxes, radio buttons, tabs, and container nodes.
3. Added Session Replay privacy overrides for Compose through `Modifier`, including hide, image privacy, text and input privacy, and touch privacy.
4. Compose replay is based on semantics mapping and is not pixel-perfect. Brush-based backgrounds such as linear or radial gradients are not replayed with their original visual effect.

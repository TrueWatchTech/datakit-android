package com.ft.replay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.Checkbox
import androidx.compose.material.CheckboxDefaults
import androidx.compose.material.Icon
import androidx.compose.material.LinearProgressIndicator
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.RadioButton
import androidx.compose.material.Slider
import androidx.compose.material.Switch
import androidx.compose.material.Tab
import androidx.compose.material.TabRow
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.material.TextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.lightColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.TouchPrivacy
import com.ft.sdk.sessionreplay.compose.sessionReplayHide
import com.ft.sdk.sessionreplay.compose.sessionReplayImagePrivacy
import com.ft.sdk.sessionreplay.compose.sessionReplayTextAndInputPrivacy
import com.ft.sdk.sessionreplay.compose.sessionReplayTouchPrivacy

private val Paper = Color(0xFFF3F6FA)
private val Ink = Color(0xFF162B48)
private val Blue = Color(0xFF245BD7)
private val Teal = Color(0xFF008276)
private val Ice = Color(0xFFE6EEFF)
private val Rounded = RoundedCornerShape(12.dp)

fun composeScene(activity: AppCompatActivity, scene: String): View = ComposeView(activity).apply {
    setContent {
        MaterialTheme(colors = lightColors(primary = Blue, secondary = Teal, onSurface = Ink)) {
            when (scene) {
                "compose-images" -> ScenePage { Images() }
                "compose-async" -> ScenePage { AsyncImages() }
                "compose-text" -> ScenePage { Typography() }
                "compose-controls" -> ScenePage { Controls() }
                "compose-layout" -> Layouts()
                // Keep the leaf at (0, 0), outside any Compose scroll semantics.
                "compose-origin" -> Image(
                    remember { landscape(640, 1080) }, "Full-screen mountain view",
                    Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds
                )
                else -> error("Unknown Compose replay scene: $scene")
            }
        }
    }
}

@Composable
private fun ScenePage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Paper).verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

@Composable
private fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(Rounded).background(Color.White).semantics {}.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

// The same local pixels exercise resource reuse, clipping and masking without network timing.
private fun landscape(width: Int, height: Int): ImageBitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val w = width.toFloat()
    val h = height.toFloat()
    canvas.drawColor(Ice.toArgb())
    paint.color = 0xFFFFB54D.toInt()
    canvas.drawCircle(w * .68f, h * .32f, minOf(w, h) * .16f, paint)
    paint.color = Blue.toArgb()
    canvas.drawOval(-w * .48f, h * .41f, w * .88f, h * 1.5f, paint)
    paint.color = Teal.toArgb()
    canvas.drawOval(w * .18f, h * .55f, w * 1.68f, h * 1.6f, paint)
    paint.color = Ink.toArgb()
    canvas.drawOval(-w * .66f, h * .76f, w * .92f, h * 1.44f, paint)
    return bitmap.asImageBitmap()
}

@Composable
private fun Images() {
    var alternate by remember { mutableStateOf(false) }
    val image = remember { landscape(600, 360) }
    Panel("Shared bitmap · Crop and opacity") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Image(image, "Rounded crop", Modifier.weight(1f).height(98.dp).clip(Rounded),
                contentScale = ContentScale.Crop)
            Box(Modifier.weight(1f).height(98.dp).clipToBounds()) {
                Image(image, "Left edge cropped", Modifier.offset(x = (-20).dp).fillMaxSize(),
                    contentScale = ContentScale.Crop, alpha = if (alternate) 1f else 0.5f)
            }
        }
    }
    Panel("Vector reuse · Tint and opacity") {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            val star = rememberVectorPainter(Icons.Filled.Star)
            val tint = if (alternate) Teal else Blue
            Image(star, "Original star", Modifier.size(38.dp))
            Image(star, "Tinted star", Modifier.size(38.dp), colorFilter = ColorFilter.tint(tint))
            Icon(Icons.Filled.Star, "Star icon", Modifier.size(38.dp), tint = Teal)
            Icon(Icons.Filled.Star, "Translucent star icon", Modifier.size(38.dp), tint = tint.copy(alpha = .5f))
            TextButton(onClick = { alternate = !alternate }) { Text("Change tint") }
        }
    }
    Panel("Image privacy · Parent masks all") {
        Row(
            Modifier.fillMaxWidth().sessionReplayImagePrivacy(ImagePrivacy.MASK_ALL),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Inherit" to null, "Show" to ImagePrivacy.MASK_NONE,
                "Mask large" to ImagePrivacy.MASK_LARGE_ONLY).forEach { (label, policy) ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    val mask = if (policy == null) Modifier else Modifier.sessionReplayImagePrivacy(policy)
                    Image(image, label, Modifier.fillMaxWidth().height(70.dp).then(mask),
                        contentScale = ContentScale.Crop)
                    Text(label, Modifier.padding(top = 5.dp), color = Ink, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun AsyncImages() {
    val image = remember { landscape(600, 360) }
    Panel("Coil · Shared bitmap and masking") {
        // A local model avoids network timing and still exercises AsyncImagePainter.
        listOf(
            "Show" to ImagePrivacy.MASK_NONE,
            "Mask content" to ImagePrivacy.MASK_LARGE_ONLY,
            "Mask all" to ImagePrivacy.MASK_ALL
        ).forEach { (name, privacy) ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = image.asAndroidBitmap(),
                    contentDescription = name,
                    modifier = Modifier.size(148.dp, 80.dp).sessionReplayImagePrivacy(privacy),
                    contentScale = ContentScale.Crop
                )
                Text(name, Modifier.padding(start = 18.dp), color = Ink)
            }
        }
    }
    Panel("Opacity · 100% / 50% / 20%") {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
            listOf(1f, .5f, .2f).forEach { alpha ->
                Image(image, "Opacity $alpha", Modifier.size(72.dp, 48.dp), alpha = alpha,
                    contentScale = ContentScale.Fit)
            }
        }
    }
}

@Composable
private fun Typography() {
    var alternate by remember { mutableStateOf(false) }
    var plain by remember { mutableStateOf("Coastal trip plan") }
    var masked by remember { mutableStateOf("DEMO-2048") }
    var hidden by remember { mutableStateOf("SAMPLE-517") }
    val accent = if (alternate) Teal else Blue
    Panel("Text styles · Tap to change color") {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            BasicText("Daily brief 08:30", style = TextStyle(accent, 21.sp, FontWeight.Bold))
            TextButton(onClick = { alternate = !alternate }) { Text("Text color") }
        }
        BasicText(buildAnnotatedString {
            append("This week · ")
            withStyle(SpanStyle(color = Teal, fontWeight = FontWeight.Bold)) { append("12 tasks done") }
            append(", 3 left")
        }, style = TextStyle(color = Ink, fontSize = 15.sp))
        SelectionContainer {
            BasicText("Hold to select · Replay 123", style = TextStyle(accent, 14.sp))
        }
    }
    Panel("Inputs · Three privacy levels") {
        BasicTextField(
            plain, { plain = it }, singleLine = true,
            textStyle = TextStyle(color = Ink, fontSize = 16.sp),
            modifier = Modifier.fillMaxWidth().background(Ice, Rounded).padding(14.dp)
                .sessionReplayTextAndInputPrivacy(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS)
        )
        TextField(
            masked, { masked = it }, singleLine = true, label = { Text("Mask inputs") },
            modifier = Modifier.fillMaxWidth().sessionReplayTextAndInputPrivacy(TextAndInputPrivacy.MASK_ALL_INPUTS)
        )
        OutlinedTextField(
            hidden, { hidden = it }, singleLine = true, label = { Text("Mask all") },
            modifier = Modifier.fillMaxWidth().sessionReplayTextAndInputPrivacy(TextAndInputPrivacy.MASK_ALL)
        )
    }
    Row(
        Modifier.fillMaxWidth().clip(Rounded).background(Ice).sessionReplayHide(true).padding(14.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text("Hidden section", color = Ink)
        Text("HIDE-72", color = Blue, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Controls() {
    var tab by remember { mutableStateOf(0) }
    var checked by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf(0) }
    var enabled by remember { mutableStateOf(true) }
    var level by remember { mutableStateOf(.65f) }
    TabRow(tab, backgroundColor = Color.White, contentColor = Blue) {
        listOf("For you", "Following", "Saved").forEachIndexed { index, label ->
            Tab(selected = tab == index, onClick = { tab = index }, text = { Text(label) })
        }
    }
    Panel("Selection states") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked, { checked = it }, colors = CheckboxDefaults.colors(checkedColor = Blue))
            Text("Blue", color = Ink)
            Checkbox(!checked, { checked = !it }, colors = CheckboxDefaults.colors(checkedColor = Teal))
            Text("Teal", color = Ink)
            Checkbox(true, null, Modifier.padding(horizontal = 10.dp), enabled = false)
            Text("Disabled", color = Ink)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected == 0, { selected = 0 })
            Text("Day", color = Ink)
            RadioButton(selected == 1, { selected = 1 })
            Text("Night", color = Ink)
            Switch(enabled, { enabled = it }, Modifier.padding(start = 12.dp))
        }
    }
    Panel("Progress · ${(level * 100).toInt()}%") {
        Slider(level, { level = it }, Modifier.sessionReplayTouchPrivacy(TouchPrivacy.SHOW))
        LinearProgressIndicator(level, Modifier.fillMaxWidth().height(6.dp), color = Teal)
    }
    Button(
        onClick = {
            checked = !checked
            selected = 1 - selected
            enabled = !enabled
            tab = (tab + 1) % 3
            level = if (level > .5f) .25f else .75f
        },
        modifier = Modifier.fillMaxWidth().height(48.dp).sessionReplayTouchPrivacy(TouchPrivacy.HIDE)
    ) {
        Text("Toggle all")
    }
}

@Composable
private fun Layouts() {
    val image = remember { landscape(320, 200) }
    Column(
        Modifier.fillMaxSize().background(Paper).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Panel("Carousel · Rounded corners and layers") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(8) { index ->
                    Box(Modifier.width(125.dp).height(88.dp).clip(Rounded)) {
                        Image(image, "Landscape ${index + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Text("Stop ${index + 1}", Modifier.align(Alignment.BottomStart)
                            .background(Ink.copy(alpha = .7f)).padding(6.dp), color = Color.White, fontSize = 13.sp)
                    }
                }
            }
        }
        AndroidView(
            factory = { context ->
                TextView(context).apply {
                    text = "AndroidView · Native text"
                    setTextColor(Ink.toArgb())
                    setBackgroundColor(Ice.toArgb())
                    textSize = 16f
                    gravity = Gravity.CENTER
                }
            },
            modifier = Modifier.fillMaxWidth().height(48.dp)
        )
        Text("Vertical list · Row reuse", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(32, key = { it }) { index ->
                val accent = if (index % 2 == 0) Blue else Teal
                Row(
                    Modifier.fillMaxWidth().clip(Rounded).background(Color.White).semantics {}.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(image, "Location ${index + 1}", Modifier.size(42.dp).clip(Rounded), contentScale = ContentScale.Crop)
                    Text("Route ${index + 1}", Modifier.weight(1f).padding(start = 12.dp), color = Ink)
                    Text("${12 + index} km", color = accent, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

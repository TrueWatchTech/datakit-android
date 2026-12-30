package com.ft.replay

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.CheckedTextView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.NumberPicker
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.AppCompatSpinner
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ft.R
import com.ft.sdk.sessionreplay.ImagePrivacy
import com.ft.sdk.sessionreplay.PrivacyOverrideExtensions
import com.ft.sdk.sessionreplay.TextAndInputPrivacy
import com.ft.sdk.sessionreplay.TouchPrivacy
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.slider.Slider
import com.google.android.material.tabs.TabLayout
import kotlin.math.roundToInt

fun nativeScene(activity: AppCompatActivity, scene: String): View = NativeScenes(activity).create(scene)

private class NativeScenes(activity: AppCompatActivity) {
    private val context = ContextThemeWrapper(
        activity, com.google.android.material.R.style.Theme_MaterialComponents_Light_NoActionBar
    )
    private val paper = Color.rgb(243, 246, 250)
    private val ink = Color.rgb(22, 43, 72)
    private val blue = Color.rgb(36, 91, 215)
    private val teal = Color.rgb(0, 130, 118)
    private val mist = Color.rgb(228, 237, 255)
    private val dp get() = context.resources.displayMetrics.density
    private fun px(size: Int) = (size * dp).roundToInt()

    fun create(scene: String): View {
        if (scene == "native-list") return feed()
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), px(6), px(14), px(16))
            isFocusableInTouchMode = true
            when (scene) {
                "native-images" -> images()
                "native-bitmap" -> hardwareImages()
                "native-custom" -> customImages()
                "native-text" -> typography()
                "native-controls" -> controls()
                "native-material" -> material()
                "native-privacy" -> privacy()
                "native-picker" -> picker()
                else -> error("Unknown native scene: $scene")
            }
        }
        return ScrollView(context).apply {
            setBackgroundColor(paper)
            addView(body, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    private fun label(value: String, color: Int = ink, size: Int = 15) = TextView(context).apply {
        text = value
        setTextColor(color)
        textSize = size.toFloat()
        gravity = Gravity.CENTER
    }

    private fun LinearLayout.title(value: String) = addView(label(value, blue, 14).apply {
        gravity = Gravity.CENTER_VERTICAL
        setTypeface(typeface, Typeface.BOLD)
    }, MATCH_PARENT, px(38))

    private fun LinearLayout.row(height: Int, vararg items: View) {
        val strip = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            for ((index, item) in items.withIndex()) {
                addView(item, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                    if (index > 0) marginStart = px(8)
                })
            }
        }
        addView(strip, MATCH_PARENT, px(height))
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        cornerRadius = px(10).toFloat()
        setColor(color)
    }

    private fun icon(resource: Int, tint: Int = blue) =
        requireNotNull(context.getDrawable(resource)).mutate().apply { setTint(tint) }

    // Local, asymmetric content makes cropping and accidental reuse visible even when offline.
    private fun landscape(width: Int, sunset: Boolean = false): Bitmap {
        val image = Bitmap.createBitmap(width, width / 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.scale(width / 400f, width / 400f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(if (sunset) 0xFFFFD4AD.toInt() else 0xFFB8E3F8.toInt())
        paint.color = if (sunset) 0xFFE45F43.toInt() else 0xFFFFBE45.toInt()
        canvas.drawCircle(if (sunset) 90f else 308f, 56f, 28f, paint)
        paint.color = if (sunset) 0xFFBC6E72.toInt() else 0xFF408FA7.toInt()
        canvas.drawPath(Path().apply {
            moveTo(0f, 132f)
            lineTo(133f, 34f)
            lineTo(215f, 117f)
            lineTo(284f, 80f)
            lineTo(400f, 151f)
            lineTo(400f, 200f)
            lineTo(0f, 200f)
            close()
        }, paint)
        paint.color = if (sunset) 0xFF683F68.toInt() else 0xFF194772.toInt()
        canvas.drawPath(Path().apply {
            moveTo(0f, 100f)
            cubicTo(150f, 110f, 181f, 216f, 400f, 108f)
            lineTo(400f, 200f)
            lineTo(0f, 200f)
            close()
        }, paint)
        return image
    }

    private fun photo(bitmap: Bitmap, scale: ImageView.ScaleType = ImageView.ScaleType.CENTER_CROP) =
        ImageView(context).apply {
            scaleType = scale
            setImageBitmap(bitmap)
            setBackgroundColor(Color.WHITE)
        }

    private fun LinearLayout.images() {
        // 11 MiB of ARGB pixels exercises Replay downscaling. The small views share one bitmap.
        val large = landscape(2400)
        val shared = landscape(480, sunset = true)
        title("2400 × 1200  ·  Tap to switch")
        row(150, photo(large).apply {
            contentDescription = "Switch large image"
            setOnClickListener {
                isSelected = !isSelected
                setImageBitmap(if (isSelected) shared else large)
            }
        })
        title("Same image  ·  Scaling and cropping")
        row(88, photo(shared, ImageView.ScaleType.FIT_CENTER), photo(shared),
            photo(shared, ImageView.ScaleType.FIT_XY))
        row(30, label("Fit", ink, 13), label("Crop", ink, 13), label("Fill", ink, 13))
        title("Vectors and image buttons")
        row(60, ImageView(context).apply {
            setImageDrawable(icon(R.drawable.ic_home))
            scaleType = ImageView.ScaleType.CENTER
            background = rounded(Color.WHITE)
        }, ImageView(context).apply {
            setImageDrawable(icon(R.drawable.ic_dashboard, teal))
            scaleType = ImageView.ScaleType.CENTER
            background = rounded(Color.WHITE)
        }, ImageButton(context).apply {
            contentDescription = "Toggle notifications"
            background = rounded(blue)
            setImageDrawable(icon(R.drawable.ic_notifications, Color.WHITE))
            setOnClickListener {
                isSelected = !isSelected
                background = rounded(if (isSelected) teal else blue)
            }
        })
    }

    private fun LinearLayout.customImages() {
        val day = landscape(640)
        val night = landscape(640, sunset = true)
        val ordinary = photo(day)
        val masked = LabeledReplayImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(day)
            setReplayPlaceholderLabel("Route A")
        }
        title("Shared bitmap  ·  Image and placeholder")
        row(96, ordinary, masked)
        row(36, label("ImageView"), label("Route A"))
        title("Switch between 640 × 320 images")
        val preview = photo(day)
        row(166, preview)
        row(58, Button(context).apply {
            isAllCaps = false
            text = "Toggle sunset"
            setOnClickListener {
                isSelected = !isSelected
                val bitmap = if (isSelected) night else day
                ordinary.setImageBitmap(bitmap)
                masked.setImageBitmap(bitmap)
                preview.setImageBitmap(bitmap)
            }
        })
    }

    private fun LinearLayout.hardwareImages() {
        val source = landscape(2400)
        title("Software bitmap  ·  ARGB_8888")
        row(160, photo(source))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val hardware = source.copy(Bitmap.Config.HARDWARE, false)
            if (hardware != null) {
                title("Hardware bitmap  ·  HARDWARE")
                row(160, photo(hardware))
                title("Reused hardware bitmap")
                row(76, photo(hardware), photo(hardware), photo(hardware))
                return
            }
        }
        title("Hardware bitmap unavailable")
    }

    private fun field(value: String) = EditText(context).apply {
        setText(value)
        setSingleLine()
        textSize = 16f
        setTextColor(ink)
        background = rounded(Color.WHITE)
        setPadding(px(12), 0, px(12), 0)
    }

    private fun LinearLayout.typography() {
        title("Text with icons on all four sides")
        row(90, label("Mountain Trail 08").apply {
            background = rounded(Color.WHITE)
            setPadding(px(14), px(6), px(14), px(6))
            setCompoundDrawablesWithIntrinsicBounds(icon(R.drawable.ic_home),
                icon(R.drawable.ic_dashboard, teal), icon(R.drawable.ic_notifications),
                icon(R.drawable.ic_person, teal))
        })
        title("Text field and clear button")
        val query = field("Lake Trail 2026").apply {
            setCompoundDrawablesWithIntrinsicBounds(icon(R.drawable.ic_person), null, null, null)
            compoundDrawablePadding = px(8)
        }
        row(54, query, Button(context).apply {
            isAllCaps = false
            text = "Clear"
            background = rounded(mist)
            setTextColor(blue)
            setOnClickListener { query.text.clear() }
        })
        title("Multiline text and image background")
        row(96, label("Replay snapshot\nNative TextView", ink, 16).apply {
            background = rounded(Color.WHITE)
            setLineSpacing(px(6).toFloat(), 1f)
        }, label("Sunset Camp", Color.WHITE, 17).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, px(5))
            background = BitmapDrawable(resources, landscape(360, sunset = true))
        })
        title("Dynamic text and color")
        row(50, label("Tap to update  01", Color.WHITE).apply {
            background = rounded(blue)
            var count = 1
            setOnClickListener {
                count++
                text = "Tap to update  ${count.toString().padStart(2, '0')}"
                background = rounded(if (count % 2 == 0) teal else blue)
            }
        })
    }

    private fun LinearLayout.controls() {
        title("Checkboxes and checkable text")
        row(46, CheckBox(context).apply { text = "Saved"; isChecked = true },
            CheckBox(context).apply { text = "Alerts" },
            CheckedTextView(context).apply {
                text = "Read"
                gravity = Gravity.CENTER
                checkMarkDrawable = context.obtainStyledAttributes(
                    intArrayOf(android.R.attr.listChoiceIndicatorMultiple)
                ).let { attrs -> try { attrs.getDrawable(0) } finally { attrs.recycle() } }
                isChecked = true
                setOnClickListener { toggle() }
            })
        title("Radio buttons")
        addView(RadioGroup(context).apply {
            orientation = LinearLayout.HORIZONTAL
            listOf("Dawn", "Noon", "Sunset").forEachIndexed { index, name ->
                addView(RadioButton(context).apply {
                    id = View.generateViewId()
                    text = name
                    isChecked = index == 1
                }, RadioGroup.LayoutParams(0, MATCH_PARENT, 1f))
            }
        }, MATCH_PARENT, px(46))
        title("Switches")
        row(46, SwitchCompat(context).apply { text = "Compat"; isChecked = true },
            Switch(context).apply { text = "System" })
        title("Progress bar and seek bar")
        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            progress = 65
            progressTintList = ColorStateList.valueOf(teal)
        }
        row(32, progressBar)
        row(48, SeekBar(context).apply {
            progress = 65
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, user: Boolean) {
                    progressBar.progress = progress
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        })
        title("Disabled controls")
        row(44, CheckBox(context).apply { text = "Locked"; isChecked = true; isEnabled = false },
            SwitchCompat(context).apply { text = "Offline"; isEnabled = false })
    }

    private fun LinearLayout.material() {
        title("TabLayout")
        row(48, TabLayout(context).apply {
            setTabTextColors(ink, blue)
            setSelectedTabIndicatorColor(blue)
            listOf("For you", "Nearby", "Saved").forEach { addTab(newTab().setText(it)) }
        })
        title("ChipGroup")
        row(52, ChipGroup(context).apply {
            isSingleLine = true
            listOf("Lake", "Peak", "Forest").forEachIndexed { index, name ->
                addView(Chip(context).apply {
                    text = name
                    isCheckable = true
                    isChecked = index == 0
                    setTextColor(ink)
                    chipBackgroundColor = ColorStateList.valueOf(mist)
                })
            }
        })
        title("MaterialCardView")
        val distance = label("Lake loop  ·  6 km", teal, 18)
        row(76, MaterialCardView(context).apply {
            radius = px(12).toFloat()
            strokeWidth = px(2)
            strokeColor = teal
            cardElevation = 0f
            setCardBackgroundColor(Color.WHITE)
            addView(distance, MATCH_PARENT, MATCH_PARENT)
        })
        title("Slider and MaterialButton")
        val slider = Slider(context).apply {
            valueTo = 10f
            stepSize = 1f
            value = 6f
            thumbTintList = ColorStateList.valueOf(blue)
            trackActiveTintList = ColorStateList.valueOf(blue)
            addOnChangeListener { _, value, _ -> distance.text = "Lake loop  ·  ${value.toInt()} km" }
        }
        row(48, slider)
        row(56, MaterialButton(context).apply {
            isAllCaps = false
            text = "Reset"
            backgroundTintList = ColorStateList.valueOf(blue)
            setOnClickListener { slider.value = 6f }
        }, MaterialButton(context).apply {
            isAllCaps = false
            text = "Longest route"
            icon = this@NativeScenes.icon(R.drawable.ic_home, Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(teal)
            setOnClickListener { slider.value = 10f }
        })
    }

    private fun LinearLayout.privacy() {
        val image = landscape(640)
        title("Images  ·  Show / Mask large / Mask all")
        row(82, *listOf(ImagePrivacy.MASK_NONE, ImagePrivacy.MASK_LARGE_ONLY,
            ImagePrivacy.MASK_ALL).map { mode ->
            photo(image).also { PrivacyOverrideExtensions.setSessionReplayImagePrivacy(it, mode) }
        }.toTypedArray())
        title("Mask input only  ·  Keep the label")
        row(54, label("Trip ID"), field("DEMO-042").apply {
            PrivacyOverrideExtensions.setSessionReplayTextAndInputPrivacy(
                this, TextAndInputPrivacy.MASK_ALL_INPUTS)
        })
        title("Masked parent  ·  Right label visible")
        val pair = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            PrivacyOverrideExtensions.setSessionReplayTextAndInputPrivacy(this, TextAndInputPrivacy.MASK_ALL)
            row(58, label("Private label A").apply { background = rounded(Color.WHITE) },
                label("Public label B", teal).apply {
                    background = rounded(Color.WHITE)
                    PrivacyOverrideExtensions.setSessionReplayTextAndInputPrivacy(
                        this, TextAndInputPrivacy.MASK_SENSITIVE_INPUTS)
                })
        }
        addView(pair, MATCH_PARENT, WRAP_CONTENT)
        title("Hide this area and its touches")
        addView(LinearLayout(context).apply {
            setBackgroundColor(mist)
            gravity = Gravity.CENTER
            addView(label("Demo area  8821  ·  Tap to switch", blue))
            setOnClickListener {
                isSelected = !isSelected
                setBackgroundColor(if (isSelected) Color.WHITE else mist)
            }
            PrivacyOverrideExtensions.setSessionReplayHidden(this, true)
            PrivacyOverrideExtensions.setSessionReplayTouchPrivacy(this, TouchPrivacy.HIDE)
        }, MATCH_PARENT, px(76))
    }

    private fun LinearLayout.picker() {
        title("Number pickers  ·  Hours and minutes")
        fun wheel(limit: Int, initial: Int) = NumberPicker(context).apply {
            maxValue = limit
            value = initial
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        row(142, wheel(23, 8), wheel(59, 30))
        title("Spinners  ·  System and AppCompat")
        val options = listOf("North gate", "South gate", "East gate")
        row(50, Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, options)
        }, AppCompatSpinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, options)
            setSelection(1)
        })
        title("ListView  ·  Single choice")
        row(160, ListView(context).apply {
            choiceMode = ListView.CHOICE_MODE_SINGLE
            adapter = ArrayAdapter(context, android.R.layout.simple_list_item_single_choice,
                listOf("Walk", "Bike", "Shuttle"))
            setItemChecked(1, true)
        })
    }

    private fun feed(): View {
        val pictures = listOf(landscape(320), landscape(320, sunset = true))
        class TrailRow(val row: LinearLayout) : RecyclerView.ViewHolder(row) {
            val thumbnail = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            val name = label("", ink)
            val number = label("", teal, 14)

            init {
                row.layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, px(86))
                row.setPadding(px(12), px(8), px(12), px(8))
                row.gravity = Gravity.CENTER_VERTICAL
                row.addView(thumbnail, px(104), MATCH_PARENT)
                row.addView(name, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                row.addView(number, px(52), MATCH_PARENT)
            }
        }
        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = object : RecyclerView.Adapter<TrailRow>() {
                override fun getItemCount() = 40
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = TrailRow(LinearLayout(context))
                override fun onBindViewHolder(holder: TrailRow, position: Int) {
                    val morning = position % 2 == 0
                    holder.row.setBackgroundColor(if (morning) Color.WHITE else paper)
                    holder.thumbnail.setImageBitmap(pictures[position % 2])
                    holder.name.text = if (morning) "Dawn Trail" else "Sunset Camp"
                    holder.number.text = "#${(position + 1).toString().padStart(2, '0')}"
                }
            }
        }
        return FrameLayout(context).apply {
            addView(list, MATCH_PARENT, MATCH_PARENT)
            addView(label("40 routes  ·  Swipe up to explore", Color.WHITE).apply {
                setBackgroundColor(0xCA162B48.toInt())
            }, FrameLayout.LayoutParams(MATCH_PARENT, px(42), Gravity.BOTTOM))
        }
    }
}

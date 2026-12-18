package io.github.roostqq.mobile

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import kotlin.math.roundToInt

internal class Ui(val ctx: Context) {
    val dark = ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private fun c(light: String, night: String) = Color.parseColor(if (dark) night else light)
    val bg = c("#F5F7F2", "#111C19")
    val paper = c("#FFFFFF", "#1D2B27")
    val ink = c("#182E28", "#F0F7EF")
    val sub = c("#536961", "#B7CBC2")
    val dim = c("#64776F", "#9DB3AB")
    val edge = c("#DFE8E0", "#344B42")
    val accent = c("#126047", "#9BE0B6")
    val fill = c("#135E48", "#A1E2B6")
    val onFill = c("#FFFFFF", "#12392C")
    val pale = c("#E3F1E7", "#233E34")
    val warm = c("#FFF4D8", "#493C24")
    val amber = c("#87540F", "#FFDB8F")
    val danger = c("#AB392F", "#FFB4A8")
    val errorBg = c("#FFF0EA", "#492C28")
    val entry = c("#F7F9F6", "#15201D")
    val ripple = c("#21136048", "#28A9F4CD")
    val activeTrack = c("#61A887", "#74A68B")
    val pad: Int get() = if (ctx.resources.configuration.screenWidthDp < 354) 15 else 20
    val compact: Boolean get() = ctx.resources.configuration.screenHeightDp < 698
    val bigType: Boolean get() = ctx.resources.configuration.fontScale > 1.26f
    fun dp(value: Int) = (value * ctx.resources.displayMetrics.density).roundToInt()
    fun dim(value: Int) = if (value <= 0) value else dp(value)
    fun rounded(color: Int, radius: Int = 16, border: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (border != null) setStroke(dp(1), border)
        }
    fun View.pad(x: Int, y: Int = x) = setPadding(dp(x), dp(y), dp(x), dp(y))
    fun View.tap(radius: Int = 14, onClick: () -> Unit) {
        background = RippleDrawable(ColorStateList.valueOf(ripple), background, rounded(Color.WHITE, radius))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    fun <T : View> LinearLayout.put(view: T, width: Int = MATCH_PARENT, height: Int = WRAP_CONTENT,
                                  top: Int = 0, start: Int = 0, weight: Float = 0f, end: Int = 0): T {
        addView(view, LinearLayout.LayoutParams(dim(width), dim(height), weight).apply {
            topMargin = dp(top)
            marginStart = dp(start)
            marginEnd = dp(end)
        })
        return view
    }
    fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    fun LinearLayout.col(top: Int = 0, weight: Float = 0f, start: Int = 0, end: Int = 0): LinearLayout =
        put(column(), width = if (weight > 0f) 0 else MATCH_PARENT, top = top, start = start, weight = weight, end = end)
    fun LinearLayout.row(top: Int = 0, height: Int = WRAP_CONTENT): LinearLayout =
        put(LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL },
            top = top, height = height)
    fun LinearLayout.gap(value: Int) { put(Space(ctx), 1, value) }
    fun LinearLayout.push() { put(Space(ctx), 0, 1, weight = 1f) }
    fun LinearLayout.rule(inset: Int = 0, top: Int = 0) {
        val v = View(ctx).apply { setBackgroundColor(edge) }
        addView(v, LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { marginStart = dp(inset); topMargin = dp(top) })
    }
    fun LinearLayout.card(top: Int = 14, padding: Int = 17, color: Int = paper, radius: Int = 20): LinearLayout =
        col(top).apply {
            background = rounded(color, radius, if (color == paper) edge else null)
            pad(padding)
        }

    fun type(value: String, sp: Int, color: Int, bold: Boolean = false): TextView = TextView(ctx).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp.toFloat())
        setTextColor(color)
        setTypeface(Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL))
        includeFontPadding = false
        setLineSpacing(dp(2).toFloat(), 1.04f)
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
    }

    fun LinearLayout.label(value: String, sp: Int = 14, color: Int = ink, bold: Boolean = false,
                           top: Int = 0, weight: Float = 0f, start: Int = 0, lines: Int = 0,
                           center: Boolean = false): TextView =
        put(type(value, sp, color, bold).apply {
            if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
            if (center) gravity = Gravity.CENTER
        }, if (weight > 0f) 0 else if (orientation == LinearLayout.HORIZONTAL) WRAP_CONTENT else MATCH_PARENT,
            top = top, weight = weight, start = start)

    fun LinearLayout.pic(id: Int, size: Int = 22, tint: Int = accent, start: Int = 0, pad: Int = 0): ImageView =
        put(ImageView(ctx).apply {
            setImageResource(id)
            setColorFilter(tint)
            if (pad > 0) pad(pad)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, size, size, start = start)

    fun LinearLayout.iconButton(id: Int, desc: String, color: Int = ink, size: Int = 48, onClick: () -> Unit) =
        pic(id, size, color, pad = (size - 22) / 2).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = desc
            tap(size / 2, onClick)
        }

    fun LinearLayout.chip(text: String, color: Int = accent, backgroundColor: Int = pale, start: Int = 0) =
        put(type(text, 12, color, true).apply {
            pad(11, 6)
            background = rounded(backgroundColor, 16)
        }, WRAP_CONTENT, start = start)

    fun LinearLayout.button(title: String, top: Int = 14, primary: Boolean = true,
                            icon: Int? = null, onClick: () -> Unit): TextView {
        val color = if (primary) onFill else accent
        val control = type(title, 16, color, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(52)
            pad(14, 13)
            background = rounded(if (primary) fill else pale, 16)
            if (icon != null) {
                val d = ctx.getDrawable(icon)!!.mutate()
                d.setTint(color)
                d.setBounds(0, 0, dp(20), dp(20))
                setCompoundDrawablesRelative(d, null, null, null)
                compoundDrawablePadding = dp(6)
            }
            tap(16, onClick)
        }
        put(control, top = top)
        return control
    }

    fun LinearLayout.link(title: String, top: Int = 2, color: Int = accent, onClick: () -> Unit): TextView =
        put(type(title, 14, color, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(46)
            pad(8, 9)
            tap(14, onClick)
        }, if (orientation == LinearLayout.HORIZONTAL) WRAP_CONTENT else MATCH_PARENT, top = top)

    fun LinearLayout.tabs(names: List<String>, selected: Int, top: Int = 12, choose: (Int) -> Unit) {
        val group = row(top).apply { background = rounded(if (dark) paper else 0xffe7eee7.toInt(), 15); pad(4) }
        val labels = mutableListOf<TextView>()
        fun highlight(index: Int) {
            labels.forEachIndexed { i, v ->
                val check = i == index
                v.isSelected = check
                v.background = rounded(if (check) (if (dark) pale else paper) else Color.TRANSPARENT, 12)
                v.setTextColor(if (check) accent else sub)
                v.setTypeface(null, if (check) Typeface.BOLD else Typeface.NORMAL)
                v.elevation = if (check && !dark) dp(1).toFloat() else 0f
                v.tap(12) { if (!v.isSelected) { highlight(i); choose(i) } }
            }
        }
        names.forEach { title ->
            labels += group.put(type(title, if (names.size > 2) 13 else 14, ink).apply {
                gravity = Gravity.CENTER
                minHeight = dp(42)
                pad(4, 10)
            }, width = 0, weight = 1f)
        }
        highlight(selected)
    }

    fun LinearLayout.field(title: String, hint: String, value: String, secret: Boolean = false,
                           numeric: Boolean = false, multi: Boolean = false, top: Int = 14,
                           max: Int = 2048, help: (() -> Unit)? = null, changed: (String) -> Unit): EditText {
        val caption = if (help == null) label(title, 14, ink, true, top) else {
            val header = row(top)
            val name = header.label(title, 14, ink, true, weight = 1f)
            header.link("在哪里找？", 0, onClick = help).apply { minHeight = dp(32); pad(2, 4) }
            name
        }
        val box = row(7).apply {
            background = rounded(entry, 13, edge)
            minimumHeight = dp(51)
        }
        val input = EditText(ctx).apply {
            id = View.generateViewId()
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            setPrivateImeOptionsCompat()
            inputType = when {
                numeric -> InputType.TYPE_CLASS_NUMBER
                secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                multi -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            if (!multi) setSingleLine(true) else { minLines = 3; maxLines = 7 }
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                (if (multi) EditorInfo.IME_ACTION_NONE else if (numeric) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE)
            if (!multi) setOnEditorActionListener { view, action, event ->
                if (action != EditorInfo.IME_ACTION_DONE && action != EditorInfo.IME_ACTION_NEXT &&
                    event?.keyCode != KeyEvent.KEYCODE_ENTER) return@setOnEditorActionListener false
                if (event != null && event.action != KeyEvent.ACTION_UP) return@setOnEditorActionListener true
                val next = if (view.nextFocusForwardId != View.NO_ID) {
                    view.rootView.findViewById<EditText>(view.nextFocusForwardId)
                } else null
                if (next != null) next.requestFocus() else {
                    ctx.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
                    view.clearFocus()
                }
                true
            }
            if (secret) transformationMethod = PasswordTransformationMethod.getInstance()
            setTextColor(ink)
            setHintTextColor(dim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.SANS_SERIF
            setHint(hint)
            minHeight = dp(if (multi) 90 else 51)
            gravity = Gravity.START or if (multi) Gravity.TOP else Gravity.CENTER_VERTICAL
            pad(13, 12)
            background = null
            filters = arrayOf(InputFilter.LengthFilter(max))
            setText(value)
            setOnFocusChangeListener { _, focused ->
                box.background = rounded(entry, 13, if (focused) accent else edge)
                if (focused) postDelayed({
                    if (hasFocus() && isAttachedToWindow) {
                        requestRectangleOnScreen(android.graphics.Rect(0, -dp(26), width, height + dp(14)))
                    }
                }, 320L)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = changed(s?.toString().orEmpty())
            })
        }
        caption.labelFor = input.id
        box.put(input, 0, weight = 1f)
        if (secret) {
            lateinit var eye: ImageView
            eye = box.iconButton(R.drawable.ic_show, "显示$title", sub) {
                val index = input.selectionStart
                val hidden = input.transformationMethod != null
                input.transformationMethod = if (hidden) null else PasswordTransformationMethod.getInstance()
                input.setSelection(index.coerceIn(0, input.length()))
                eye.setImageResource(if (hidden) R.drawable.ic_hide else R.drawable.ic_show)
                eye.contentDescription = (if (hidden) "隐藏" else "显示") + title
            }
        }
        return input
    }

    private fun EditText.setPrivateImeOptionsCompat() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        isLongClickable = true
    }

    fun LinearLayout.switchRow(title: String, note: String, value: Boolean, changed: (Boolean) -> Unit): Switch {
        val box = row().apply { pad(0, 13); minimumHeight = dp(64) }
        val copy = box.col(weight = 1f, end = 10)
        copy.label(title, 15, ink, true)
        if (note.isNotEmpty()) copy.label(note, 13, sub, top = 4)
        val control = box.toggle(title, value, changed)
        box.tap { if (control.isEnabled) control.toggle() }
        return control
    }

    fun LinearLayout.toggle(title: String, value: Boolean, changed: (Boolean) -> Unit): Switch {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        return put(Switch(ctx).apply {
            isChecked = value
            contentDescription = title
            minWidth = dp(48)
            trackTintList = ColorStateList(states, intArrayOf(activeTrack, dim))
            thumbTintList = ColorStateList(states, intArrayOf(fill, paper))
            setOnCheckedChangeListener { _, checked -> changed(checked) }
        }, WRAP_CONTENT, 48)
    }

    fun LinearLayout.notice(message: String, kind: Int = 0, top: Int = 13, icon: Int? = null): TextView {
        val fg = if (kind == 2) danger else if (kind == 1) amber else accent
        val box = row(top).apply {
            background = rounded(if (kind == 2) errorBg else if (kind == 1) warm else pale, 15)
            pad(13, 12)
        }
        box.pic(icon ?: if (kind > 0) R.drawable.ic_alert else R.drawable.ic_info, 18, fg)
        return box.label(message, 13, fg, start = 10, weight = 1f).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
    }

    fun LinearLayout.option(icon: Int, title: String, note: String = "", dangerAction: Boolean = false,
                            onClick: (() -> Unit)? = null) {
        val content = row().apply { minimumHeight = dp(60); pad(2, 12) }
        content.pic(icon, 39, if (dangerAction) danger else accent, pad = 9).apply {
            background = rounded(if (dangerAction) errorBg else pale, 13)
        }
        val copy = content.col(start = 12, weight = 1f, end = 5)
        copy.label(title, 15, if (dangerAction) danger else ink, true)
        if (note.isNotEmpty()) copy.label(note, 13, sub, top = 4, lines = 3)
        if (onClick != null) {
            content.pic(R.drawable.ic_right, 18, dim)
            content.tap(onClick = onClick)
        }
    }

    fun LinearLayout.section(title: String, top: Int = 21, end: String = "", action: (() -> Unit)? = null) {
        val header = row(if (action != null) maxOf(top - 7, 0) else top)
        header.label(title, 17, ink, true, weight = 1f)
        if (action != null) header.link(end, 0, onClick = action)
    }

    fun LinearLayout.hero(title: String, note: String, compact: Boolean = false, top: Int = 0): LinearLayout {
        val frame = GroveView(ctx, dark, compact)
        val copy = column().apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (compact) { if (this@Ui.compact) 100 else 124 } else 164)
            val last = if (ctx.resources.configuration.screenWidthDp < 354) 115 else 137
            setPadding(dp(19), dp(17), dp(last), dp(17))
            label(title, when { bigType -> 21; compact -> 23; else -> 27 },
                if (dark) ink else 0xff103f31.toInt(), true).apply {
                breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
            }
            label(note, 13, if (dark) sub else 0xff345e4c.toInt(), top = 8)
        }
        frame.addView(copy, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        put(frame, top = top)
        return copy
    }
}

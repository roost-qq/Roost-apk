package io.github.roostqq.mobile

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView

/** No views, credentials or Activity references. Restored in memory across rotation. */
internal class PersonaBrowser(val from: Page, val parentY: Int) {
    var shelf: PersonaShelf? = null
    var query = ""
    var offline = false
    var first = 0
    var offset = 0
    var detail: PersonaEntry? = null
    var preview: Preview? = null
    var syncFailed = false
    var saving = false
}

internal fun MainActivity.currentModel(state: PersonaBrowser): Model? = when (state.from) {
    Page.WIZARD -> route.wizard?.model
    Page.PLUGIN_DETAIL -> app.config?.model?.copy(
        persona = app.plugins.state.bindings[route.editor?.target?.thread]?.persona)
    else -> app.config?.model
}

internal fun MainActivity.showPersonas(frame: LinearLayout, scroll: ScrollView, bar: LinearLayout, maxWidth: Int) {
    val state = route.library ?: return
    val entry = state.detail
    if (entry == null) {
        scroll.visibility = View.GONE
        val pane = ui.column()
        frame.addView(pane, LinearLayout.LayoutParams(maxWidth, 0, 1f).apply { gravity = Gravity.CENTER_HORIZONTAL })
        browsePersonas(state, pane, bar)
    } else {
        val preview = state.preview
        if (preview == null) {
            with(ui) {
                body.label(entry.label, 23, ink, true, 12)
                body.notice("正在读取人设并校验内容…")
            }
            val library = app.personas
            async({ library.preview(it, entry) }) { result ->
                result.fold(onSuccess = {
                    state.preview = it
                    state.shelf = state.shelf?.let { shelf ->
                        shelf.copy(offline = if (it.availableOffline) shelf.offline + entry.sha256
                            else shelf.offline - entry.sha256)
                    }
                    draw()
                }, onFailure = { e ->
                    state.shelf = state.shelf?.let { it.copy(offline = it.offline - entry.sha256) }
                    with(ui) {
                        body.removeAllViews()
                        body.label(entry.label, 23, ink, true, 12)
                        body.notice(e.hint("暂时无法读取这份人设。"), 1)
                        body.button("重试") { draw() }
                        body.link("返回人设库") { state.detail = null; draw() }
                    }
                })
            }
        } else showPersonaDetails(state, preview, frame, maxWidth)
    }
}

private fun MainActivity.browsePersonas(state: PersonaBrowser, pane: LinearLayout, bar: LinearLayout) = with(ui) {
    val model = currentModel(state)
    val active = model?.persona
    val available = { state.shelf?.offline.orEmpty() + listOfNotNull(active?.entry?.sha256) }
    val list = ListView(ctx).apply {
        divider = ColorDrawable(Color.TRANSPARENT)
        dividerHeight = dp(8)
        selector = ColorDrawable(Color.TRANSPARENT)
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        setPadding(0, dp(2), 0, dp(24))
        isSaveEnabled = false
    }
    val adapter = PersonaRows(ui, active?.entry)
    pane.setPadding(dp(pad), 0, dp(pad), 0)
    val search = pane.row(4).apply {
        background = rounded(paper, 16, edge)
        minimumHeight = dp(50)
    }
    search.pic(R.drawable.ic_search, 20, dim, start = 15)
    val input = search.put(EditText(ctx).apply {
        hint = "搜索名称、标签或 ID"
        setHintTextColor(dim)
        setTextColor(ink)
        textSize = 15f
        typeface = Typeface.SANS_SERIF
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine(true)
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI
        background = null
        pad(10, 11)
        isSaveEnabled = false
        filters = arrayOf(InputFilter.LengthFilter(80))
        setText(state.query)
        setSelection(length())
        setOnEditorActionListener { _, action, event ->
            if (action == EditorInfo.IME_ACTION_SEARCH || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                hideKeyboard()
                true
            } else false
        }
    }, 0, weight = 1f)
    val clear = search.iconButton(R.drawable.ic_dismiss, "清空搜索", sub) { input.setText("") }
    val current = pane.row(12).apply {
        background = rounded(pale, 16)
        pad(14, 9)
        minimumHeight = dp(58)
    }
    current.pic(R.drawable.ic_personas, 24)
    val copy = current.col(start = 10, weight = 1f)
    val target = if (state.from == Page.PLUGIN_DETAIL) route.editor?.target else null
    val fixed = target == null && model?.provider == Provider.FIXED
    val headline = when {
        target != null -> target.label + " · " + (active?.entry?.label ?: "沿用全局设定")
        model == null -> "为你的机器人挑选人设"
        fixed -> "固定回复未启用人设"
        else -> "当前 · " + model.personaLabel
    }
    copy.label(headline, 15, accent, true, lines = 2)
    if (active != null && !fixed) {
        if (target == null) current.link("切回" + model.manualLabel, 0) { choosePersona(state, null) }
    } else {
        copy.label(when {
            target != null -> "只为这个会话选择人设"
            fixed -> "选好后可继续配置模型"
            else -> "点开预览，选用后对私聊和群 @ 生效"
        }, 12, sub, top = 3)
    }

    val controls = pane.row(2).apply { minimumHeight = dp(51) }
    val count = controls.label("正在读取目录…", 13, sub, true, weight = 1f)
    val offline = controls.link("离线可用", 0) {}
    val empty = pane.label("没有找到匹配的人设", 15, sub, top = 20, center = true).apply {
        visibility = View.GONE
    }
    val retry = pane.link("重新加载目录") { state.shelf = null; draw() }.apply { visibility = View.GONE }
    pane.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    list.adapter = adapter
    fun open(entry: PersonaEntry, saved: Persona? = null) {
        if (app.busy || state.saving) return
        state.first = list.firstVisiblePosition.coerceAtLeast(0)
        state.offset = (list.getChildAt(0)?.top ?: list.paddingTop) - list.paddingTop
        state.detail = entry
        state.preview = saved?.let { Preview(it, "已选版本") }
        hideKeyboard()
        draw()
    }
    if (active != null && !fixed) {
        copy.tap { open(active.entry, active) }
    }
    list.setOnItemClickListener { _, _, position, _ ->
        val item = adapter.getItem(position)
        open(item, active?.takeIf { it.entry.id == item.id && it.entry.sha256 == item.sha256 })
    }
    list.setOnScrollListener(object : AbsListView.OnScrollListener {
        override fun onScrollStateChanged(view: AbsListView, scrollState: Int) {
            if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL && input.hasFocus()) hideKeyboard()
        }
        override fun onScroll(view: AbsListView, firstVisibleItem: Int, visibleItemCount: Int, totalItemCount: Int) {
            if (view.childCount > 0 && state.detail == null) {
                state.first = firstVisibleItem
                state.offset = view.getChildAt(0).top - view.paddingTop
            }
        }
    })

    var refreshing = false
    fun render(reset: Boolean = false) {
        clear.visibility = if (state.query.isEmpty()) View.INVISIBLE else View.VISIBLE
        current.visibility = if (state.query.isBlank() && !input.hasFocus() &&
            resources.configuration.screenHeightDp >= 480) View.VISIBLE else View.GONE
        offline.isSelected = state.offline
        offline.setTextColor(if (state.offline) onFill else accent)
        offline.background = rounded(if (state.offline) fill else pale, 14)
        offline.minHeight = dp(37)
        offline.pad(12, 7)
        val shelf = state.shelf ?: return
        val local = available()
        val entries = shelf.index.search(state.query, if (state.offline) local else null)
        val source = when {
            refreshing -> "同步中…"
            state.syncFailed -> "离线目录"
            else -> shelf.source
        }
        count.text = ctx.getString(R.string.persona_count, entries.size, source)
        if (reset) { state.first = 0; state.offset = 0 }
        val position = state.first.coerceAtMost((entries.size - 1).coerceAtLeast(0))
        val offset = state.offset
        adapter.replace(entries, local)
        list.setSelectionFromTop(position, offset)
        empty.text = if (state.offline) "没有匹配的离线人设，试试关闭筛选" else "没有找到匹配的人设，换个关键词试试"
        empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
    }
    offline.setOnClickListener { state.offline = !state.offline; render(true) }
    input.setOnFocusChangeListener { _, _ ->
        search.background = rounded(paper, 16, if (input.hasFocus()) accent else edge)
        render()
    }
    input.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) { state.query = s?.toString().orEmpty(); render(true) }
    })

    val library = app.personas
    val refresh = bar.iconButton(R.drawable.ic_refresh, "刷新人设库") {}
    fun sync(manual: Boolean) {
        if (working()) return
        refresh.isEnabled = false
        refresh.alpha = .5f
        refreshing = true
        render()
        async({ library.refresh(it) }) { result ->
            refresh.isEnabled = true
            refresh.alpha = 1f
            refreshing = false
            state.syncFailed = result.isFailure
            result.fold(onSuccess = {
                state.shelf = it
                if (manual) toast("人设库已更新，共 ${it.index.entries.size} 份")
            }, onFailure = {
                if (manual) toast(it.hint("暂时无法更新，已保留本机目录。"))
            })
            render()
        }
    }
    refresh.setOnClickListener { sync(true) }
    render()
    if (state.shelf == null) {
        async({ library.local() }) { result ->
            result.fold(onSuccess = {
                state.shelf = it
                render()
                if (it.needsRefresh) sync(false)
            }, onFailure = {
                count.text = "本机目录不可用"
                retry.visibility = View.VISIBLE
            })
        }
    }
}

private class PersonaRows(private val ui: Ui, private val current: PersonaEntry?) : BaseAdapter() {
    private var items: List<PersonaEntry> = emptyList()
    private var cached: Set<String> = emptySet()
    fun replace(next: List<PersonaEntry>, local: Set<String>) {
        items = next
        cached = local
        notifyDataSetChanged()
    }
    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()

    private class Row(val root: LinearLayout, val letter: TextView, val title: TextView, val tag: TextView, val status: TextView)
    private fun makeRow() = with(ui) {
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; pad(13, 14) }
        val letter = root.put(type("", 18, accent, true).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, 43, 43)
        val info = root.col(weight = 1f, start = 12, end = 4)
        val title = info.label("", 16, ink, true, lines = 2)
        val tag = info.label("", 12, sub, top = 5, lines = 2)
        val status = root.label("", 12, dim)
        root.pic(R.drawable.ic_right, 16, dim, start = 4)
        Row(root, letter, title, tag, status).also { root.tag = it }
    }
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = with(ui) {
        val row = convertView?.tag as? Row ?: makeRow()
        val card = getItem(position)
        val active = current?.sha256 == card.sha256 && current.id == card.id
        val update = !active && current?.id == card.id
        val local = card.sha256 in cached
        row.root.background = rounded(paper, 17, if (active) accent else edge)
        row.title.text = card.label
        row.letter.text = card.label.substring(0, card.label.offsetByCodePoints(0, 1))
        val golden = card.id.hashCode() and 1 == 0
        row.letter.background = rounded(if (golden) warm else pale, 15)
        row.letter.setTextColor(if (golden) amber else accent)
        val description = (card.tags + ctx.getString(R.string.persona_length, card.chars)).joinToString(" · ")
        row.tag.text = description
        row.status.setTextColor(if (update) amber else if (active || local) accent else dim)
        row.status.text = when {
            active -> "已选"
            update -> "有更新"
            local -> "可离线"
            else -> "需联网"
        }
        row.root
    }
}

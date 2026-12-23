package io.jadxdroid

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import kotlin.math.min
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import jadx.api.DecompilationMode
import jadx.api.ICodeInfo
import jadx.api.JavaClass
import jadx.api.JavaMethod
import jadx.api.JavaNode
import jadx.api.JavaPackage
import jadx.api.JavaVariable
import jadx.api.ResourceType
import jadx.api.metadata.ICodeAnnotation
import jadx.api.metadata.annotations.NodeDeclareRef
import kotlin.concurrent.read
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Seconds jadx may work on one class before the scan offers to skip it, and until it asks again. */
private const val SLOW_CLASS = 20L
private const val ASK_AGAIN = 60L

class MainActivity : AppCompatActivity() {
    private lateinit var drawer: DrawerLayout
    private lateinit var treePane: FrameLayout
    private lateinit var drawerPane: FrameLayout
    private lateinit var divider: View
    private lateinit var treeAdapter: TreeAdapter
    private lateinit var treeList: RecyclerView
    private lateinit var titleView: BarTitle
    private lateinit var toolbar: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var panes: LinearLayout
    private lateinit var tabStrip: LinearLayout
    private lateinit var tabScroll: HorizontalScrollView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var code: CodeView
    private lateinit var image: ImageView
    private lateinit var floatMenu: FloatMenu
    private lateinit var start: LinearLayout
    private lateinit var status: TextView
    private lateinit var cancel: Button
    private lateinit var modeBar: LinearLayout
    private lateinit var findBar: LinearLayout
    private lateinit var findText: EditText
    private lateinit var findCount: TextView
    private lateinit var nodeBar: LinearLayout
    private lateinit var nodeName: TextView
    private lateinit var nodeActions: LinearLayout

    private var info: ICodeInfo? = null
    private var viewJob: Job? = null
    private var workJob: Job? = null

    private class Place(val tab: Tab, val pos: Int)

    private val history = ArrayList<Place>()
    private var historyPos = -1

    private val openDocs = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) openUris(it) }
    private var exportGradle = false
    private val createZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { it?.let(::export) }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        enableEdgeToEdge()
        buildUi()
        onBackPressedDispatcher.addCallback(this) { onBack() }
        if (Session.decompiler != null) sessionOpened() else showStart()
        if (saved == null) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent) {
        if (i.action == Intent.ACTION_VIEW) i.data?.let { openUris(listOf(it)) }
    }

    // ---------------------------------------------------------------- UI

    private fun iconButton(res: Int, desc: String, click: () -> Unit) = ImageButton(this).apply {
        setImageResource(res)
        contentDescription = desc
        tooltipText = desc
        setBackgroundResource(attrRes(android.R.attr.selectableItemBackgroundBorderless))
        imageTintList = ColorStateList.valueOf(attrColor(com.google.android.material.R.attr.colorOnSurface))
        layoutParams = LinearLayout.LayoutParams(dp(46), dp(48))
        setOnClickListener { click() }
    }

    private fun textButton(label: String, click: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(12), 0, dp(12), 0)
        setTextColor(getColor(R.color.accent))
        setBackgroundResource(attrRes(android.R.attr.selectableItemBackground))
        setOnClickListener { click() }
    }

    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }

    private fun buildUi() {
        val surface = attrColor(com.google.android.material.R.attr.colorSurface)
        drawer = DrawerLayout(this).apply { setBackgroundColor(surface) }
        val main = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        titleView = BarTitle(this).apply {
            textSize = 16f; isSingleLine = true; ellipsize = TextUtils.TruncateAt.MIDDLE; typeface = Typeface.DEFAULT_BOLD
        }
        toolbar = row().apply {
            addView(iconButton(R.drawable.ic_menu, "File tree") { if (Session.decompiler != null) { if (wide) toggleTree() else openTree() } })
            addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
            addView(iconButton(R.drawable.ic_back, "Back") { move(-1) })
            addView(iconButton(R.drawable.ic_forward, "Forward") { move(1) })
            addView(iconButton(R.drawable.ic_search, "Search in all files") { if (Session.decompiler != null) searchDialog() })
            addView(iconButton(R.drawable.ic_more, "Menu") {}.apply { setOnClickListener(::mainMenu) })
        }
        tabStrip = row()
        tabScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabStrip) }
        main.addView(tabScroll, LinearLayout.LayoutParams(-1, dp(42)))

        findText = EditText(this).apply {
            hint = "Find in file"; isSingleLine = true; textSize = 15f; imeOptions = EditorInfo.IME_ACTION_SEARCH
            doAfterTextChanged { if (findBar.isVisible) updateFind() }
            setOnEditorActionListener { _, _, _ -> moveFind(1); true }
        }
        findCount = TextView(this).apply { textSize = 13f; setPadding(dp(6), 0, dp(6), 0) }
        findBar = row().apply {
            isVisible = false
            setPadding(dp(10), 0, 0, 0)
            addView(findText, LinearLayout.LayoutParams(0, -2, 1f))
            addView(findCount)
            addView(textButton("Prev") { moveFind(-1) })
            addView(textButton("Next") { moveFind(1) })
            addView(textButton("Close") { closeFind() })
        }
        main.addView(findBar)
        progress = LinearProgressIndicator(this).apply { isIndeterminate = true; visibility = View.INVISIBLE }
        main.addView(progress, LinearLayout.LayoutParams(-1, dp(4)))

        code = CodeView(this).apply {
            onTap = { showNode(nodeAt(it)) }
            onDoubleTap = { p -> nodeAt(p)?.let(::goTo) }
            selectionActions = selectionActions()
            onFontChanged = { Settings(this@MainActivity).fontSp = it }
        }
        floatMenu = FloatMenu(this, listOf(
            FloatAction(R.drawable.ic_wrap, ::wrapLabel, { code.wrap }, ::toggleWrap),
        ))
        code.onShown = { floatMenu.close(); floatMenu.isVisible = it }
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        start = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(24), 0, dp(24), 0) }
        main.addView(FrameLayout(this).apply {
            addView(code, -1, -1)
            addView(image, -1, -1)
            addView(start, -1, -1)
            addView(floatMenu, -1, -1)
        }, LinearLayout.LayoutParams(-1, 0, 1f))

        nodeName = TextView(this).apply {
            textSize = 12f; typeface = Fonts.mono(context); maxLines = 4; ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), dp(8), dp(12), 0)
        }
        nodeActions = row()
        nodeBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isVisible = false
            setBackgroundColor(attrColor(com.google.android.material.R.attr.colorSurfaceContainerHigh))
            addView(nodeName)
            addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(nodeActions) })
        }
        main.addView(nodeBar)

        modeBar = row()
        Mode.values().forEach { m -> modeBar.addView(textButton(m.label) { setMode(m) }.apply { tag = m }) }
        status = TextView(this).apply { textSize = 12f; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(12), dp(6), dp(12), dp(6)) }
        cancel = Button(this, null, android.R.attr.borderlessButtonStyle).apply { text = "Cancel"; isVisible = false; setOnClickListener { workJob?.cancel() } }
        main.addView(modeBar)
        main.addView(row().apply { addView(status, LinearLayout.LayoutParams(0, -2, 1f)); addView(cancel) })
        treePane = FrameLayout(this)
        divider = splitter()
        panes = LinearLayout(this).apply {
            addView(treePane, LinearLayout.LayoutParams(0, -1))
            addView(divider, LinearLayout.LayoutParams(dp(12), -1))
            addView(main, LinearLayout.LayoutParams(0, -1, 1f))
        }
        content = LinearLayout(this).apply {
            addView(toolbar)
            addView(panes)
        }
        placeToolbar()
        drawer.addView(content, DrawerLayout.LayoutParams(-1, -1))

        treeAdapter = TreeAdapter(::openTreeNode, ::loadTreeNode) { n -> n.node?.let { nodeMenu(it) } ?: copy(n.title) }
        treeList = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = treeAdapter
            itemAnimator = null
            isVerticalScrollBarEnabled = true
            setBackgroundColor(attrColor(com.google.android.material.R.attr.colorSurfaceContainerLow))
            clipToPadding = false
        }
        drawerPane = FrameLayout(this).apply { setBackgroundColor(attrColor(com.google.android.material.R.attr.colorSurfaceContainerLow)) }
        drawer.addView(drawerPane, DrawerLayout.LayoutParams(minOf(dp(420), (resources.displayMetrics.widthPixels * .88f).toInt()), -1, GravityCompat.START))
        setContentView(drawer)
        ViewCompat.setOnApplyWindowInsetsListener(drawer) { _, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            content.setPadding(b.left, b.top, b.right, b.bottom)
            drawerPane.updatePadding(left = b.left, top = b.top, bottom = b.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    // ---- tree placement: a drawer on phones, a fixed resizable pane from 600dp (8" tablets, both orientations)

    private var wide = false
    private var treeHidden = false

    /** On top in portrait, on the left side in landscape, where height is scarce. */
    private fun placeToolbar() {
        val side = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        content.orientation = if (side) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        toolbar.orientation = if (side) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        toolbar.gravity = if (side) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
        toolbar.layoutParams = if (side) LinearLayout.LayoutParams(dp(48), -1) else LinearLayout.LayoutParams(-1, -2)
        panes.layoutParams = if (side) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, 0, 1f)
        titleView.vertical = side
        titleView.layoutParams = if (side) LinearLayout.LayoutParams(-2, 0, 1f) else LinearLayout.LayoutParams(0, -2, 1f)
        titleView.gravity = if (side) Gravity.END else Gravity.START // next to the menu button in both cases
    }

    private fun applyLayout() {
        wide = resources.configuration.screenWidthDp >= 600
        val host = if (wide) treePane else drawerPane
        if (treeList.parent !== host) {
            (treeList.parent as? android.view.ViewGroup)?.removeView(treeList)
            host.addView(treeList, FrameLayout.LayoutParams(-1, -1))
        }
        val open = Session.decompiler != null
        val pane = wide && open && !treeHidden
        treePane.isVisible = pane
        divider.isVisible = pane
        if (pane) setPaneWidth(dp(Settings(this).paneDp))
        if (wide) drawer.closeDrawer(GravityCompat.START, false)
        drawer.setDrawerLockMode(if (open && !wide) DrawerLayout.LOCK_MODE_UNLOCKED else DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
    }

    private fun setPaneWidth(px: Int) {
        val total = dp(resources.configuration.screenWidthDp)
        treePane.layoutParams = treePane.layoutParams.apply { width = px.coerceIn(dp(160), total * 6 / 10) }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun splitter() = FrameLayout(this).apply {
        contentDescription = "Resize tree"
        addView(View(context).apply { setBackgroundColor(attrColor(com.google.android.material.R.attr.colorOutlineVariant)) },
            FrameLayout.LayoutParams(dp(2), -1, Gravity.CENTER))
        var startX = 0f
        var startW = 0
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { startX = e.rawX; startW = treePane.width }
                android.view.MotionEvent.ACTION_MOVE -> setPaneWidth(startW + (e.rawX - startX).toInt())
                android.view.MotionEvent.ACTION_UP -> Settings(context).paneDp = (treePane.layoutParams.width / resources.displayMetrics.density).toInt()
            }
            true
        }
    }

    private fun toggleTree() {
        treeHidden = !treeHidden
        applyLayout()
    }

    private fun openTree() {
        if (wide) { treeHidden = false; applyLayout() } else drawer.openDrawer(GravityCompat.START)
    }

    private fun closeTree() {
        if (!wide) drawer.closeDrawer(GravityCompat.START)
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        drawerPane.layoutParams = drawerPane.layoutParams.apply { width = minOf(dp(420), (dp(c.screenWidthDp) * .88f).toInt()) }
        placeToolbar()
        applyLayout()
    }

    private fun showStart() {
        titleView.text = "JADX Droid"
        applyLayout()
        code.isVisible = false
        image.isVisible = false
        modeBar.isVisible = false
        start.isVisible = true
        start.removeAllViews()
        val buttonW = dp(min(resources.configuration.screenWidthDp - 48, 360))
        start.addView(TextView(this).apply { text = "Open an app to decompile"; textSize = 20f; gravity = Gravity.CENTER })
        start.addView(TextView(this).apply {
            text = "APK, DEX, JAR, AAR, CLASS, APKS or XAPK"; textSize = 14f; gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(20))
        })
        start.addView(com.google.android.material.button.MaterialButton(this).apply { text = "Choose file"; setOnClickListener { pickFile() } }, buttonW, -2)
        start.addView(com.google.android.material.button.MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            .apply { text = "Choose installed app"; setOnClickListener { pickApp() } }, buttonW, -2)
        status.text = "jadx-core ${BuildConfig.JADX_VERSION}"
    }

    private fun wrapLabel() = "Wrap long lines: " + if (code.wrap) "on" else "off"

    private fun toggleWrap() {
        code.wrap = !code.wrap
        Settings(this).wrap = code.wrap
    }

    private fun mainMenu(anchor: View) {
        val open = Session.decompiler != null
        PopupMenu(this, anchor).apply {
            fun item(t: String, enabled: Boolean = true, run: () -> Unit) {
                menu.add(Menu.NONE, Menu.NONE, Menu.NONE, t).apply { isEnabled = enabled }.setOnMenuItemClickListener { run(); true }
            }
            item("Open file…") { pickFile() }
            item("Open installed app…") { pickApp() }
            item("Find in current file", Session.current != null) { openFind() }
            item(wrapLabel()) { toggleWrap() }
            item("Show in tree", Session.current?.cls != null) { reveal() }
            item("Scan for problems…", open) { scanDialog() }
            item("Go to AndroidManifest.xml", open) { openManifest() }
            item("Go to main activity", open) { openMainActivity() }
            item("Deobfuscation: " + if (Settings(this@MainActivity).deobf) "on" else "off", open) {
                Settings(this@MainActivity).run { deobf = !deobf }
                reload()
            }
            item("Export sources (zip)…", open) { startExport(false) }
            item("Export as Gradle project (zip)…", open) { startExport(true) }
            item("Close all tabs", Session.tabs.isNotEmpty() && !LoadLog.active) { Session.tabs.clear(); Session.current = null; showCurrent() }
            item("Settings") { settingsDialog() }
            item("Log mở app", !LoadLog.isEmpty && !LoadLog.active) { start.isVisible = false; openTab(logTab()) }
            item("Log") { showText("Log", LogProvider.dump()) }
            item("Hướng dẫn sử dụng") { guide() }
            item("About") { about() }
            show()
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun copy(s: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("code", s))
        toast("Copied")
    }

    private fun showText(title: String, text: String) {
        val v = TextView(this).apply { this.text = text; textSize = 12f; typeface = Fonts.mono(context); setTextIsSelectable(true); setPadding(dp(20), dp(12), dp(20), dp(12)) }
        MaterialAlertDialogBuilder(this).setTitle(title).setView(ScrollView(this).apply { addView(v) })
            .setPositiveButton("Close", null).setNeutralButton("Copy") { _, _ -> copy(text) }.show()
    }

    private fun explain(t: Throwable): String = when (t) {
        is OutOfMemoryError -> "Not enough memory. This file is too big for the ${Runtime.getRuntime().maxMemory() / (1 shl 20)} MB Android allows. Try fewer threads in Settings."
        else -> t.message ?: t.javaClass.simpleName
    }

    /** Runs a long job off the main thread with a progress bar and a Cancel button. */
    private fun work(label: String, cancellable: Boolean, block: suspend () -> Unit) {
        if (workJob?.isActive == true) {
            toast("Another task is running")
            return
        }
        // lazy: the block may read workJob, so it has to be assigned before the block starts
        val job = lifecycleScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            progress.visibility = View.VISIBLE
            cancel.isVisible = cancellable
            status.text = label
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            try {
                block()
            } catch (e: CancellationException) {
                status.text = "Cancelled"
                throw e
            } catch (t: Throwable) {
                LogProvider.add("ERROR $label\n" + android.util.Log.getStackTraceString(t))
                status.text = "Failed"
                MaterialAlertDialogBuilder(this@MainActivity).setTitle("$label failed").setMessage(explain(t)).setPositiveButton("OK", null).show()
            } finally {
                progress.visibility = View.INVISIBLE
                cancel.isVisible = false
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        workJob = job
        job.start()
    }

    // ---------------------------------------------------------------- open

    private fun pickFile() = openDocs.launch(arrayOf("*/*"))

    private fun openUris(uris: List<Uri>) = load("Opening file") {
        Session.close()
        val files = Session.importUris(this, uris)
        files to (if (files.size == 1) files[0].name else "${files[0].name} +${files.size - 1}")
    }

    private fun reload() {
        val files = Session.files
        val name = Session.title
        if (files.isNotEmpty()) load("Reloading") { files to name }
    }

    private fun load(label: String, input: () -> Pair<List<File>, String>) = work(label, false) {
        viewJob?.cancel()
        history.clear()
        historyPos = -1
        treeAdapter.setRoots(emptyList())
        val t0 = System.currentTimeMillis()
        LoadLog.begin(label.substringAfter(' ').ifBlank { label })
        val live = showLiveLog()
        try {
            withContext(Session.dispatcher) {
                try {
                    LoadLog.step("Dọn file đang mở", "Đóng file cũ, xóa file tạm và code đã dịch của lần trước")
                    val (files, name) = input()
                    LoadLog.rename(name)
                    Session.load(files, name)
                    val rt = Runtime.getRuntime()
                    LoadLog.done("${Session.decompiler!!.classes.size} class, ${Session.decompiler!!.resources.size} resource, " +
                        "đang dùng ${(rt.totalMemory() - rt.freeMemory()) / 1048576} MB RAM")
                } catch (t: Throwable) {
                    LoadLog.fail(t)
                    throw t
                }
            }
            live.cancel()
            sessionOpened {
                code.scrollToEnd()
                status.text = "Loaded ${Session.decompiler?.classes?.size} classes in ${(System.currentTimeMillis() - t0) / 100 / 10f} s"
            }
            if (wide) openTree()
        } catch (t: Throwable) {
            live.cancel()
            if (t !is CancellationException) {
                titleView.text = "JADX Droid"
                applyLayout()
                showCurrent { code.scrollToEnd() }
            }
            throw t
        }
    }

    private fun logTab() = Tab("loadlog", "Log mở app") { TextContent(LoadLog.render(), Lang.LOG) }

    /** Replaces all tabs by the log of the running load and keeps it up to date until the returned job is cancelled. */
    private fun showLiveLog(): Job {
        val tab = logTab()
        Session.tabs.clear()
        Session.tabs += tab
        Session.current = tab
        drawTabs()
        showNode(null)
        closeFind()
        info = null
        start.isVisible = false
        image.isVisible = false
        modeBar.isVisible = false
        code.isVisible = true
        code.setContent("", Tokens())
        return lifecycleScope.launch {
            while (true) {
                val (text, tokens) = withContext(kotlinx.coroutines.Dispatchers.Default) { LoadLog.render().let { it to Highlighter.run(it, Lang.LOG) } }
                code.updateLive(text, tokens, LoadLog::hang)
                kotlinx.coroutines.delay(200)
            }
        }
    }

    private fun sessionOpened(then: (() -> Unit)? = null) {
        titleView.text = Session.title
        start.isVisible = false
        applyLayout()
        treeAdapter.setRoots(TreeBuilder.build(Session.decompiler!!))
        showCurrent(then)
    }

    private fun pickApp() {
        val pm = packageManager
        class Item(val pkg: String, val label: String, val system: Boolean, val files: List<File>)

        val shown = ArrayList<Item>()
        var all = emptyList<Item>()
        val list = ListView(this)
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(p: Int) = shown[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, old: View?, parent: android.view.ViewGroup): View {
                val r = old as? LinearLayout ?: row().apply {
                    setPadding(dp(20), dp(8), dp(20), dp(8))
                    addView(ImageView(context), LinearLayout.LayoutParams(dp(38), dp(38)))
                    addView(TextView(context).apply { setPadding(dp(14), 0, 0, 0) })
                }
                val i = shown[p]
                (r.getChildAt(0) as ImageView).setImageDrawable(runCatching { pm.getApplicationIcon(i.pkg) }.getOrNull())
                (r.getChildAt(1) as TextView).text = "${i.label}\n${i.pkg}" + if (i.files.size > 1) "  (${i.files.size} APKs)" else ""
                return r
            }
        }
        list.adapter = adapter
        val filter = EditText(this).apply { hint = "Filter apps"; isSingleLine = true }
        val system = CheckBox(this).apply { text = "Show system apps" }
        fun update() {
            val q = filter.text.toString()
            shown.clear()
            shown += all.filter { (system.isChecked || !it.system) && (it.label.contains(q, true) || it.pkg.contains(q, true)) }
            adapter.notifyDataSetChanged()
        }
        filter.doAfterTextChanged { update() }
        system.setOnCheckedChangeListener { _, _ -> update() }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(filter, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(20), dp(8), dp(20), 0) })
            addView(system, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(16) })
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        val dlg = MaterialAlertDialogBuilder(this).setTitle("Installed apps").setView(box).setNegativeButton("Cancel", null).show()
        list.setOnItemClickListener { _, _, p, _ ->
            val i = shown[p]
            dlg.dismiss()
            load("Opening ${i.label}") { i.files to i.label }
        }
        lifecycleScope.launch {
            all = withContext(Session.dispatcher) {
                pm.getInstalledApplications(0).map { a ->
                    Item(a.packageName, a.loadLabel(pm).toString(), a.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0,
                        (listOf(a.sourceDir) + (a.splitSourceDirs ?: emptyArray())).filterNotNull().map(::File))
                }.sortedBy { it.label.lowercase() }
            }
            update()
        }
    }

    // ---------------------------------------------------------------- tabs

    private fun openTreeNode(n: TreeNode) {
        closeTree()
        n.tab?.let { openTab(it()) } ?: n.node?.let(::goTo)
    }

    private fun loadTreeNode(n: TreeNode, done: () -> Unit) = work("Decoding ${n.title}", false) {
        withContext(Session.dispatcher) { n.children }
        done()
        status.text = ""
    }

    private fun openTab(t: Tab, pos: Int = -1, node: JavaNode? = null) {
        remember()
        show(t, pos, node)
        // the target is stored too, so Forward works
        history.add(Place(Session.current!!, pos))
        historyPos = history.size - 1
    }

    /** Stores the current position as the place Back returns to. */
    private fun remember() {
        while (history.size > historyPos + 1) history.removeAt(history.size - 1)
        val cur = Session.current ?: return
        val p = Place(cur, if (code.isVisible) code.visibleOffset() else -1)
        if (historyPos >= 0 && history[historyPos].tab === cur) history[historyPos] = p else history.add(p)
        historyPos = history.size - 1
    }

    private fun move(dir: Int) {
        val to = historyPos + dir
        if (to !in history.indices) return
        val cur = Session.current
        if (cur != null && historyPos >= 0 && history[historyPos].tab === cur) history[historyPos] = Place(cur, code.visibleOffset())
        historyPos = to
        history[to].let { show(it.tab, it.pos, null, plain = true) }
    }

    private fun saveScroll() {
        Session.current?.let { it.scrollX = code.scrollPosX; it.scrollY = code.scrollPosY }
    }

    private fun show(t: Tab, pos: Int, node: JavaNode?, plain: Boolean = false) {
        saveScroll()
        val same = Session.tabs.firstOrNull { it.id == t.id } ?: t.also { Session.tabs += it }
        val loaded = Session.current === same && viewJob?.isActive != true
        if (node != null && same.mode == Mode.SMALI) {
            same.mode = Mode.JAVA
        } else if (loaded) {
            jump(pos, node, plain)
            return
        }
        Session.current = same
        showCurrent { if (pos >= 0 || node != null) jump(pos, node, plain) }
    }

    private fun jump(pos: Int, node: JavaNode?, plain: Boolean) {
        val p = if (node != null) defPos(node) else pos
        if (p >= 0) code.jumpTo(p, !plain)
    }

    private fun defPos(n: JavaNode, info: ICodeInfo? = this.info, length: Int = code.text.length): Int {
        if (n is JavaClass && !n.isInner && n.topParentClass == n) {
            info?.codeMetadata?.asMap?.entries?.firstOrNull { (it.value as? NodeDeclareRef)?.node == n.codeNodeRef }?.let { return it.key }
        }
        val ref = n.codeNodeRef
        info?.codeMetadata?.asMap?.forEach { (p, a) -> if (a is NodeDeclareRef && a.node == ref) return p }
        return n.defPos.takeIf { it > 0 && it < length } ?: -1
    }

    private fun closeTab(t: Tab) {
        if (LoadLog.active) return // the only tab is the log of the running load
        val i = Session.tabs.indexOf(t)
        Session.tabs.remove(t)
        if (Session.current === t) {
            Session.current = Session.tabs.getOrNull(i) ?: Session.tabs.lastOrNull()
            showCurrent()
        } else drawTabs()
    }

    private fun drawTabs() {
        tabScroll.isVisible = Session.tabs.isNotEmpty()
        tabStrip.removeAllViews()
        for (t in Session.tabs) {
            val active = t === Session.current
            val v = row().apply {
                if (active) setBackgroundColor(attrColor(com.google.android.material.R.attr.colorSurfaceContainerHighest))
                addView(TextView(context).apply {
                    text = t.title
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setPadding(dp(14), 0, dp(4), 0)
                    if (active) typeface = Typeface.DEFAULT_BOLD
                    setOnClickListener { if (!active) openTab(t) }
                }, LinearLayout.LayoutParams(-2, -1))
                addView(TextView(context).apply {
                    text = "×"
                    textSize = 18f
                    gravity = Gravity.CENTER
                    contentDescription = "Close ${t.title}"
                    setOnClickListener { closeTab(t) }
                }, LinearLayout.LayoutParams(dp(36), -1))
            }
            tabStrip.addView(v, LinearLayout.LayoutParams(-2, dp(42)))
            if (active) tabScroll.post { tabScroll.smoothScrollTo((v.left - dp(60)).coerceAtLeast(0), 0) }
        }
    }

    private class Loaded(val content: Content, val tokens: Tokens, val info: ICodeInfo?)

    private suspend fun loadTab(t: Tab): Loaded = withContext(Session.dispatcher) {
        var ci: ICodeInfo? = null
        val c = if (t.cls != null) Scan.lock.read {
            if (Skip.isHalfDone(t.cls.classNode)) throw IllegalStateException("The running scan skipped this class. Open it again when the scan is over.")
            val s = when (t.mode) {
                Mode.JAVA -> t.cls.codeInfo.also { ci = it }.codeStr
                Mode.SMALI -> t.cls.smali
                Mode.SIMPLE -> t.cls.classNode.decompileWithMode(DecompilationMode.SIMPLE).codeStr
                Mode.FALLBACK -> t.cls.classNode.decompileWithMode(DecompilationMode.FALLBACK).codeStr
            }
            TextContent(s, if (t.mode == Mode.SMALI) Lang.SMALI else Lang.JAVA)
        } else t.load!!()
        Loaded(c, if (c is TextContent) Highlighter.run(c.text, c.lang) else Tokens(), ci)
    }

    private fun showCurrent(then: (() -> Unit)? = null) {
        drawTabs()
        showNode(null)
        closeFind()
        viewJob?.cancel()
        info = null
        val t = Session.current
        modeBar.isVisible = t?.cls != null
        for (i in 0 until modeBar.childCount) (modeBar.getChildAt(i) as TextView).let {
            val on = it.tag == t?.mode
            it.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            it.setTextColor(if (on) getColor(R.color.accent) else attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        image.isVisible = false
        code.isVisible = true
        code.setContent("", Tokens())
        if (t == null) {
            code.isVisible = false
            if (Session.decompiler == null) showStart()
            return
        }
        viewJob = lifecycleScope.launch {
            progress.visibility = View.VISIBLE
            try {
                val t0 = System.currentTimeMillis()
                val l = loadTab(t)
                when (val c = l.content) {
                    is TextContent -> {
                        info = l.info
                        code.setContent(c.text, l.tokens, if (c.lang == Lang.LOG) LoadLog::hang else null)
                        code.restoreScroll(t.scrollX, t.scrollY)
                        status.text = (t.cls?.fullName ?: t.res?.deobfName ?: t.title) + "  ·  ${System.currentTimeMillis() - t0} ms"
                        then?.invoke()
                    }
                    is ImageContent -> {
                        code.isVisible = false
                        image.isVisible = true
                        val bm = BitmapFactory.decodeByteArray(c.bytes, 0, c.bytes.size)
                        image.setImageBitmap(bm)
                        status.text = if (bm == null) "Can't display this image format" else "${t.res?.deobfName ?: t.title}  ·  ${bm.width}×${bm.height}, ${c.bytes.size} bytes"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LogProvider.add("ERROR show ${t.title}\n" + android.util.Log.getStackTraceString(e))
                code.setContent("// Can't show ${t.title}: ${explain(e)}\n// See Menu > Log for details", Highlighter.run("", Lang.PLAIN))
            } finally {
                if (workJob?.isActive != true) progress.visibility = View.INVISIBLE
            }
        }
    }

    private fun setMode(m: Mode) {
        val t = Session.current ?: return
        if (t.mode == m) return
        // keep the position by looking up the enclosing method in the other view
        val enclosing = info?.let { Session.decompiler?.getEnclosingNode(it, code.visibleOffset()) }
        t.mode = m
        t.scrollX = 0f
        t.scrollY = 0f
        showCurrent {
            when {
                m == Mode.JAVA && enclosing != null -> jump(-1, enclosing, true)
                m == Mode.SMALI && enclosing is JavaMethod -> {
                    val from = code.text.indexOf("(${enclosing.declaringClass.classNode.rawName})").coerceAtLeast(0)
                    var i = code.text.indexOf(".method ", from)
                    val id = enclosing.methodNode.methodInfo.shortId
                    while (i >= 0 && !code.lineText(i).endsWith(id)) i = code.text.indexOf(".method ", i + 1)
                    if (i >= 0) code.jumpTo(i)
                }
            }
        }
    }

    private fun reveal() {
        val c = Session.current?.cls ?: return
        val i = treeAdapter.reveal(c)
        openTree()
        if (i >= 0) (treeList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(i, dp(160))
    }

    private fun onBack() {
        when {
            drawer.isDrawerOpen(GravityCompat.START) -> drawer.closeDrawer(GravityCompat.START)
            floatMenu.isOpen -> floatMenu.close()
            code.hasSelection -> code.clearSelection()
            findBar.isVisible -> closeFind()
            nodeBar.isVisible -> showNode(null)
            historyPos > 0 -> move(-1)
            else -> moveTaskToBack(true)
        }
    }

    // ---------------------------------------------------------------- nodes

    private fun nodeAt(pos: Int): JavaNode? {
        val ci = info ?: return null
        val d = Session.decompiler ?: return null
        if (code.wordAt(pos) == null) return null
        val s = code.wordStart(pos)
        d.getJavaNodeAtPosition(ci, s)?.let { return it }
        // full names (com.foo.Bar) have one annotation at the very beginning
        var i = s
        while (i > 0 && (code.text[i - 1].isJavaIdentifierPart() || code.text[i - 1] == '.')) i--
        val a = ci.codeMetadata.getAt(i) ?: return null
        return if (a.annType == ICodeAnnotation.AnnType.CLASS || a.annType == ICodeAnnotation.AnnType.PKG) d.getJavaNodeByCodeAnnotation(ci, a) else null
    }

    private fun describe(n: JavaNode) = when (n) {
        is JavaVariable -> "${n.type} ${n.name}"
        is JavaMethod -> n.methodNode.let { "${n.declaringClass.fullName}.${it.alias}(${n.arguments.joinToString(", ")}) : ${n.returnType}" }
        else -> n.fullName
    }

    private fun actions(n: JavaNode): List<Pair<String, () -> Unit>> = buildList {
        if (n is JavaPackage) {
            add("Rename" to { renameDialog(n) })
            add("Copy name" to { copy(n.fullName) })
            return@buildList
        }
        add("Go to" to { goTo(n) })
        if (n !is JavaVariable) add("Usages" to { usagesDialog(n) })
        add("Rename" to { renameDialog(n) })
        Snippets.frida(n)?.let { s -> add("Frida" to { showText("Frida snippet", s) }) }
        Snippets.xposed(n)?.let { s -> add("Xposed" to { showText("Xposed snippet", s) }) }
        add("Copy name" to { copy(if (n is JavaVariable) n.name ?: "" else n.fullName) })
    }

    private fun showNode(n: JavaNode?) {
        nodeBar.isVisible = n != null
        if (n == null) return
        nodeName.text = describe(n)
        nodeActions.removeAllViews()
        actions(n).forEach { (l, f) -> nodeActions.addView(textButton(l, f)) }
    }

    private fun nodeMenu(n: JavaNode) {
        val a = actions(n)
        MaterialAlertDialogBuilder(this).setTitle(n.name).setItems(a.map { it.first }.toTypedArray()) { _, i -> a[i].second() }.show()
    }

    private fun goTo(n: JavaNode) {
        val top = n.topParentClass ?: return
        closeTree()
        openTab(classTab(top), node = n)
    }

    private fun selectionActions(): List<Pair<String, (String) -> Unit>> = listOf(
        "Copy" to { s -> copy(s) },
        "Find in file" to { s -> openFind(); findText.setText(s.trim()) },
        "Search in all files" to { s -> searchDialog(s.trim()) },
        "Copy all" to { _ -> if (code.text.length > 250_000) toast("File is too big for the clipboard") else copy(code.text) },
    )

    private fun renameDialog(n: JavaNode) {
        val edit = EditText(this).apply { setText(n.name); isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; selectAll() }
        val box = FrameLayout(this).apply { setPadding(dp(22), dp(8), dp(22), 0); addView(edit) }
        MaterialAlertDialogBuilder(this).setTitle("Rename").setMessage("Leave empty to restore the original name").setView(box)
            .setNegativeButton("Cancel", null).setPositiveButton("Rename") { _, _ ->
                val name = edit.text.toString().trim()
                val ok = name.isEmpty() || name.split('.').all { p -> p.isNotEmpty() && p[0].isJavaIdentifierStart() && p.all { it.isJavaIdentifierPart() } }
                if (!ok || (name.contains('.') && n !is JavaPackage)) toast("Not a valid Java name") else if (name != n.name) rename(n, name)
            }.show()
    }

    private fun rename(n: JavaNode, name: String) {
        viewJob?.cancel()
        saveScroll()
        work("Renaming", false) {
            val affected = withContext(Session.dispatcher) { Session.rename(n, name) }
            Session.tabs.forEach { t -> t.cls?.let { t.title = it.name } }
            treeAdapter.setRoots(TreeBuilder.build(Session.decompiler!!))
            showCurrent()
            toast("Renamed, ${affected.size} classes updated")
        }
    }

    // ---------------------------------------------------------------- find and search

    private fun keyboard(v: View, on: Boolean) {
        val imm = getSystemService(InputMethodManager::class.java)
        if (on) { v.requestFocus(); v.postDelayed({ imm.showSoftInput(v, 0) }, 100) } else imm.hideSoftInputFromWindow(v.windowToken, 0)
    }

    private fun openFind() {
        if (!code.isVisible) return
        findBar.isVisible = true
        keyboard(findText, true)
        updateFind()
    }

    private fun closeFind() {
        if (!findBar.isVisible) return
        findBar.isVisible = false
        code.find("")
        keyboard(findText, false)
    }

    private var findTotal = 0
    private fun updateFind() {
        findTotal = code.find(findText.text.toString())
        moveFind(1)
    }

    private fun moveFind(dir: Int) {
        val i = code.findMove(dir)
        findCount.text = if (findText.text.isEmpty()) "" else "${i + 1}/$findTotal"
    }

    private class HitView(ctx: android.content.Context) : LinearLayout(ctx) {
        val title = TextView(ctx).apply { textSize = 12f; isSingleLine = true; ellipsize = TextUtils.TruncateAt.START; compoundDrawablePadding = ctx.dp(6) }
        var hit: Hit? = null
        val top = LinearLayout(ctx)
        val slot = FrameLayout(ctx) // holds the preview while the row is expanded
        val arrow = TextView(ctx).apply { textSize = 12f }
        val line = TextView(ctx).apply { textSize = 13f; typeface = Fonts.mono(context); maxLines = 2; ellipsize = TextUtils.TruncateAt.END }

        init {
            orientation = VERTICAL
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS // otherwise the list does not report clicks on this row
            addView(top)
            addView(slot, LayoutParams(-1, -2))
            top.orientation = VERTICAL
            top.setPadding(ctx.dp(20), ctx.dp(8), ctx.dp(20), ctx.dp(8))
            top.addView(LinearLayout(ctx).apply { addView(title, LayoutParams(0, -2, 1f)); addView(arrow) })
            top.addView(line)
        }
    }

    /** Read-only view of the file of a hit, scrolled to the hit. */
    private inner class HitPreview : LinearLayout(this@MainActivity) {
        private val name = TextView(context).apply { textSize = 12f; isSingleLine = true; ellipsize = TextUtils.TruncateAt.START; setPadding(dp(12), 0, dp(4), 0) }
        private val open = textButton("Open") {}
        private val text = CodeView(context)
        private val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        private val hint = TextView(context).apply { textSize = 13f; gravity = Gravity.CENTER; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        private val header = row().apply { addView(name, LayoutParams(0, -2, 1f)); addView(open) }
        private val note = TextView(context).apply { textSize = 13f; setPadding(dp(12), 0, dp(12), dp(8)) }
        private var job: Job? = null

        init {
            orientation = VERTICAL
            text.selectionActions = listOf("Copy" to { s -> copy(s) })
            addView(header)
            addView(note)
            addView(FrameLayout(context).apply { addView(text, -1, -1); addView(picture, -1, -1); addView(hint, -1, -1) }, LayoutParams(-1, 0, 1f))
            clear()
        }

        private fun only(v: View) = listOf(text, picture, hint).forEach { it.isVisible = it === v }

        fun clear() {
            job?.cancel()
            header.isVisible = false
            note.isVisible = false
            hint.text = "Tap a result to preview the file"
            only(hint)
        }

        fun show(h: Hit, onOpen: () -> Unit) {
            job?.cancel()
            val t = h.node?.topParentClass?.let(::classTab) ?: h.cls?.let(::classTab) ?: h.tab?.invoke() ?: return clear()
            header.isVisible = true
            note.text = h.note
            note.isVisible = h.note != null
            name.text = t.cls?.fullName ?: t.res?.deobfName ?: t.title
            open.setOnClickListener { onOpen() }
            hint.text = "Loading…"
            only(hint)
            job = lifecycleScope.launch {
                try {
                    val l = loadTab(t)
                    when (val c = l.content) {
                        is TextContent -> {
                            only(text)
                            text.setContent(c.text, l.tokens)
                            val p = if (h.node != null) defPos(h.node, l.info, c.text.length) else h.pos
                            text.jumpTo(maxOf(p, 0), p >= 0)
                        }
                        is ImageContent -> {
                            val bm = BitmapFactory.decodeByteArray(c.bytes, 0, c.bytes.size)
                            picture.setImageBitmap(bm)
                            if (bm == null) hint.text = "Can't display this image format"
                            only(if (bm == null) hint else picture)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    LogProvider.add("ERROR preview ${t.title}\n" + android.util.Log.getStackTraceString(e))
                    hint.text = "Can't show ${t.title}: ${explain(e)}"
                    only(hint)
                }
            }
        }
    }

    /** Result list that is filled from worker threads in small batches. */
    private inner class HitList {
        val hits = ArrayList<Hit>()
        private val pending = ArrayList<Hit>()
        private var posted = false
        private var generation = 0
        val preview = HitPreview()
        var selected: Hit? = null
        var inline = false // the preview opens under the selected row instead of next to the list
        var inlineHeight = 0
        var list: ListView? = null
        val adapter = object : BaseAdapter() {
            override fun getCount() = hits.size
            override fun getItem(p: Int) = hits[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, old: View?, parent: android.view.ViewGroup): View = (old as? HitView ?: HitView(this@MainActivity)).also {
                val h = hits[p]
                it.title.text = h.title
                it.title.ellipsize = if (h.rank == 0) TextUtils.TruncateAt.START else TextUtils.TruncateAt.END
                it.title.setCompoundDrawablesRelativeWithIntrinsicBounds(IconDrawable(h.icon, dp(14)), null, null, null)
                it.line.text = h.line
                val on = h === selected
                it.top.setBackgroundColor(if (on) attrColor(com.google.android.material.R.attr.colorSurfaceContainerHighest) else 0)
                it.arrow.text = if (!inline) "" else if (on) "▾" else "▸"
                val expand = inline && on
                it.slot.isVisible = expand
                it.slot.layoutParams = it.slot.layoutParams.apply { height = inlineHeight }
                if (expand) parent.post { attach(parent) } else if (preview.parent === it.slot) it.slot.removeView(preview)
                it.hit = h
            }
        }

        /** The list also asks for rows it only measures, so the preview goes into the row that is really on the screen. */
        private fun attach(list: android.view.ViewGroup) {
            if (!inline || selected == null) return
            val row = (0 until list.childCount).map { list.getChildAt(it) }.firstOrNull { (it as? HitView)?.hit === selected } as? HitView ?: return
            if (preview.parent === row.slot) return
            (preview.parent as? android.view.ViewGroup)?.removeView(preview)
            row.slot.addView(preview, FrameLayout.LayoutParams(-1, -1))
        }

        /** Keeps the rows on the screen where they are, unless the user is still at the top. */
        private fun sort() {
            val l = list
            val rows: List<HitView> = if (l == null) emptyList() else (0 until l.childCount).mapNotNull { l.getChildAt(it) as? HitView }
            val atTop = selected == null && l?.firstVisiblePosition == 0 && ((rows.firstOrNull() as View?)?.top ?: 0) >= 0
            val anchor = if (atTop) null else rows.firstOrNull { it.hit === selected && selected != null } ?: rows.firstOrNull()
            val y = (anchor as View?)?.top ?: 0
            hits.sortWith(compareBy({ it.rank }, { it.title }))
            adapter.notifyDataSetChanged()
            if (anchor != null) l?.setSelectionFromTop(hits.indexOf(anchor.hit), y)
        }

        fun clear(): Int {
            synchronized(pending) { pending.clear(); generation++ }
            hits.clear()
            selected = null
            preview.clear()
            adapter.notifyDataSetChanged()
            return generation
        }

        fun add(gen: Int, h: Hit) = synchronized(pending) {
            if (gen != generation) return@synchronized
            pending += h
            if (!posted) {
                posted = true
                code.postDelayed({
                    synchronized(pending) { posted = false; hits += pending; pending.clear() }
                    if (hits.firstOrNull()?.rank != 0) sort() else adapter.notifyDataSetChanged()
                }, 120)
            }
        }
    }

    private fun openHit(h: Hit) {
        when {
            h.node != null -> goTo(h.node)
            h.cls != null -> openTab(classTab(h.cls).also { n -> Session.tabs.firstOrNull { it.id == n.id }?.let { if (it.mode != Mode.JAVA) { it.mode = Mode.JAVA; if (it === Session.current) Session.current = null } } }, h.pos)
            h.tab != null -> openTab(h.tab.invoke(), h.pos)
        }
    }

    // search text and options survive closing the dialog
    private var lastText = ""
    private val lastFlags = booleanArrayOf(true, true, false, true, false, true, false)

    private fun searchDialog(preset: String? = null) {
        val names = arrayOf("Class", "Method", "Field", "Code", "Resources", "Ignore case", "Regex")
        val text = EditText(this).apply { hint = "Text to search"; isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_SEARCH; setText(preset ?: lastText); selectAll() }
        val pkg = EditText(this).apply { hint = "Limit to package (optional)"; isSingleLine = true; textSize = 14f; imeOptions = EditorInfo.IME_ACTION_SEARCH }
        val boxes = names.mapIndexed { i, n ->
            CheckBox(this).apply { this.text = n; isChecked = lastFlags[i]; setOnCheckedChangeListener { _, v -> lastFlags[i] = v } }
        }
        val results = HitList()
        val stat = TextView(this).apply { textSize = 12f; setPadding(dp(20), dp(4), dp(20), dp(4)); isSingleLine = true; ellipsize = TextUtils.TruncateAt.MIDDLE }
        val bar = LinearProgressIndicator(this).apply { isIndeterminate = true; visibility = View.INVISIBLE }
        val list = ListView(this).apply { adapter = results.adapter; isFastScrollEnabled = true }
        var job: Job? = null
        fun go() {
            val q = try {
                Query(text.text.toString(), lastFlags[5], lastFlags[6], pkg.text.toString().trim(), lastFlags[0], lastFlags[1], lastFlags[2], lastFlags[3], lastFlags[4])
            } catch (e: java.util.regex.PatternSyntaxException) {
                stat.text = "Bad regex: ${e.description}"
                return
            }
            if (q.text.isEmpty()) return
            lastText = q.text
            keyboard(text, false)
            job?.cancel()
            val gen = results.clear()
            job = lifecycleScope.launch {
                bar.visibility = View.VISIBLE
                try {
                    withContext(Session.dispatcher) { Search.run(q, { results.add(gen, it) }) { s -> stat.post { stat.text = s } } }
                    bar.visibility = View.INVISIBLE
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    bar.visibility = View.INVISIBLE
                    stat.text = "Search failed: ${explain(t)}"
                }
            }
        }
        text.setOnEditorActionListener { _, _, _ -> go(); true }
        pkg.setOnEditorActionListener { _, _, _ -> go(); true }
        val head = row().apply {
            setPadding(dp(18), dp(8), dp(8), 0)
            addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            addView(textButton("Search", ::go))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(head)
            addView(HorizontalScrollView(context).apply { addView(row().apply { setPadding(dp(14), 0, dp(14), 0); boxes.forEach(::addView) }) })
            addView(pkg, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(18), 0, dp(18), 0) })
            addView(stat)
            addView(bar)
        }
        resultDialog(head, box, list, results) { job?.cancel() }
        if (preset == null) keyboard(text, true) else go()
    }

    /** head: first row of the box, gets the X in the top right corner. No title or button row, the list needs the space. */
    private fun resultDialog(head: LinearLayout, box: LinearLayout, list: ListView, results: HitList, onClose: () -> Unit): View {
        val dlg = MaterialAlertDialogBuilder(this).setView(box)
            .setBackgroundInsetTop(dp(8)).setBackgroundInsetBottom(dp(8)).setBackgroundInsetStart(dp(12)).setBackgroundInsetEnd(dp(12)).create()
        head.addView(iconButton(R.drawable.ic_close, "Close") { dlg.dismiss() })
        list.clipToPadding = false
        list.setPadding(0, 0, 0, dp(12)) // the last row stays clear of the round corners
        val panes = ResultPanes(list, results)
        box.addView(panes, LinearLayout.LayoutParams(-1, 0, 1f))
        dlg.setOnDismissListener { onClose(); results.preview.clear() }
        list.setOnItemClickListener { _, _, p, _ ->
            val h = results.hits.getOrNull(p) ?: return@setOnItemClickListener
            if (results.selected === h) {
                if (!results.inline) return@setOnItemClickListener
                results.selected = null
                results.preview.clear()
            } else {
                results.selected = h
                results.preview.show(h) { dlg.dismiss(); openHit(h) }
                if (results.inline) list.post { list.smoothScrollToPosition(p) }
            }
            keyboard(list, false)
            results.adapter.notifyDataSetChanged()
        }
        dlg.show()
        dlg.window?.setLayout(-1, -1)
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dlg.window?.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        return panes
    }

    /** Landscape: list on the left, preview on the right. Portrait: list only, the preview opens under the tapped row. */
    private inner class ResultPanes(private val list: ListView, private val results: HitList) : LinearLayout(this@MainActivity) {
        private val line = View(context).apply { setBackgroundColor(attrColor(com.google.android.material.R.attr.colorOutlineVariant)) }
        private val side = FrameLayout(context).apply { setPadding(0, 0, dp(12), dp(16)) }

        init {
            addView(list, LayoutParams(0, -1, 2f))
            addView(line, LayoutParams(dp(1), -1))
            addView(side, LayoutParams(0, -1, 3f))
            arrange(resources.configuration)
        }

        private fun arrange(c: android.content.res.Configuration) {
            val two = c.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            results.inline = !two
            results.inlineHeight = dp(c.screenHeightDp) * 45 / 100
            line.isVisible = two
            side.isVisible = two
            (results.preview.parent as? android.view.ViewGroup)?.removeView(results.preview)
            if (two) side.addView(results.preview, FrameLayout.LayoutParams(-1, -1))
            results.adapter.notifyDataSetChanged()
            results.selected?.let { h -> list.post { results.hits.indexOf(h).let { if (it >= 0) list.setSelection(it) } } }
        }

        override fun onConfigurationChanged(c: android.content.res.Configuration) {
            super.onConfigurationChanged(c)
            arrange(c)
        }
    }

    /** Offers to skip a class that takes very long. The scan goes on meanwhile, and the question goes away when the class or the scan is done. */
    private suspend fun askAboutSlowClasses(watch: Skip.Watch) {
        val askAt = HashMap<Any, Long>() // seconds of work on a class before the next question
        while (true) {
            delay(500)
            val w = watch.slowest() ?: continue
            if (w.seconds < (askAt[w.cls] ?: SLOW_CLASS)) continue
            val text = TextView(this).apply { textSize = 14f; setPadding(dp(24), dp(12), dp(24), 0) }
            var skip = false
            val dlg = MaterialAlertDialogBuilder(this).setTitle("Class này dịch rất lâu").setView(ScrollView(this).apply { addView(text) })
                .setPositiveButton("Đợi tiếp", null)
                .setNegativeButton("Bỏ qua") { _, _ -> skip = true }.create()
            dlg.setCanceledOnTouchOutside(false)
            try {
                while (watch.isRunning(w)) {
                    text.text = "${w.cls.fullName}\n\nĐã dịch ${w.seconds} giây. App vẫn quét tiếp trong lúc chờ bạn chọn, class này xong thì hộp thoại tự đóng.\n\n" +
                        "Đợi tiếp: nếu vẫn chưa xong thì $ASK_AGAIN giây nữa hỏi lại.\nBỏ qua: không kiểm tra class này, có ghi trong Log."
                    if (!dlg.isShowing) dlg.show()
                    delay(300)
                    if (!dlg.isShowing) break
                }
            } finally {
                if (dlg.isShowing) dlg.dismiss()
            }
            if (skip && watch.isRunning(w)) watch.skip(w.cls) else askAt[w.cls] = w.seconds + ASK_AGAIN
        }
    }

    /** What each tick box of a scan does, in the order of [scanFlags]. */
    private val scanHelp = arrayOf(
        "Cấu hình của app: thành phần mở cho app khác, debuggable, backup, HTTP không mã hóa, deep link. Nhanh, không phải dịch code.",
        "Khóa, token, mật khẩu, địa chỉ server viết sẵn trong code và resource. Phải dịch code nên lâu và tốn RAM.",
        "Chỗ dùng hàm dễ gây lỗi: WebView, TLS, mã hóa yếu, SQL, chạy lệnh, nạp code động, PendingIntent. Phải dịch code nên lâu và tốn RAM.",
        "Cách app tự vệ: chống root, debug, Frida, máy ảo, SSL pinning, packer. Phải dịch code nên lâu và tốn RAM.",
        "Bỏ qua code của thư viện phổ biến (androidx, Google, Kotlin, OkHttp…). Nhanh hơn, đỡ tốn RAM, đỡ nhiễu, nhưng không thấy lỗi nằm trong thư viện.",
    )

    /** A tick box with its explanation below. Tapping the explanation ticks the box too. */
    private fun withHelp(box: CheckBox, help: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(box, LinearLayout.LayoutParams(-1, -2))
        addView(TextView(context).apply {
            text = help
            textSize = 13f
            setTextColor(attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(dp(32), 0, 0, dp(10))
            setOnClickListener { if (box.isEnabled) box.toggle() }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    /** Asks what to go on with. Only the checks of this scan are offered: the others would miss the classes that are already done. */
    private fun lowMemoryDialog(o: Scan.Options, state: Scan.State, onStop: () -> Unit, onGo: (Scan.Options) -> Unit) {
        fun mb(b: Long) = b / (1 shl 20)
        val can = state.canResume
        val names = listOf("Manifest" to o.manifest, "Secrets" to o.secrets, "Dangerous code" to o.code, "Protections" to o.protections)
        val boxes = names.map { (n, on) -> CheckBox(this).apply { text = n; isChecked = on } }
        val libs = CheckBox(this).apply { text = "Skip libraries"; isChecked = true }
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(TextView(context).apply {
                textSize = 14f
                text = "Đã dùng tới ${mb(state.usedAtStop)} / ${mb(Scan.maxMemory())} MB RAM Android cho phép, dọn xong còn ${mb(Scan.usedMemory())} MB.\n" +
                    "Đã quét ${state.classesDone}" + (if (state.classCount > 0) " / ${state.classCount}" else "") + " class, thấy ${state.found} kết quả.\n\n" +
                    if (!can) "Dọn xong vẫn không đủ chỗ để quét tiếp: file này quá lớn. Các kết quả đã thấy vẫn giữ trong danh sách." else "Tích loại muốn quét tiếp. App chạy tiếp từ chỗ đang dở, giữ kết quả cũ, và chỉ dùng 1 luồng cho đỡ tốn RAM nên sẽ chậm hơn.\n\nBa loại phải dịch code cùng đọc chung một lượt, nên bỏ bớt một loại không đỡ RAM mấy. Tích Skip libraries mới đỡ nhiều."
                setPadding(0, 0, 0, dp(8))
            })
            if (can) (boxes + libs).forEachIndexed { i, b -> if (i == boxes.size || names[i].second) addView(withHelp(b, scanHelp[i])) }
        }
        var next: Scan.Options? = null
        val dlg = MaterialAlertDialogBuilder(this).setTitle("Sắp hết RAM").setView(ScrollView(this).apply { addView(v) })
            .setPositiveButton("Quét tiếp") { _, _ -> next = Scan.Options(boxes[0].isChecked, boxes[1].isChecked, boxes[2].isChecked, boxes[3].isChecked, libs.isChecked) }
            .setNegativeButton("Dừng", null)
            .setOnDismissListener { next?.let(onGo) ?: onStop() }.show()
        val go = dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        go.isEnabled = can
        boxes.forEach { it.setOnCheckedChangeListener { _, _ -> go.isEnabled = boxes.any { b -> b.isChecked } } }
    }

    private val scanFlags = booleanArrayOf(true, true, true, true, true)

    private fun scanDialog() {
        val names = arrayOf("Manifest", "Secrets", "Dangerous code", "Protections", "Skip libraries")
        val results = HitList()
        val stat = TextView(this).apply { textSize = 12f; setPadding(dp(20), dp(4), dp(20), dp(4)); maxLines = 6; ellipsize = TextUtils.TruncateAt.END; text = "Tick what to check, then tap Scan" }
        val bar = LinearProgressIndicator(this).apply { isIndeterminate = true; visibility = View.INVISIBLE }
        val list = ListView(this).apply { adapter = results.adapter; isFastScrollEnabled = true }
        results.list = list
        var job: Job? = null
        lateinit var button: TextView
        lateinit var panes: View
        val boxes = names.mapIndexed { i, n ->
            CheckBox(this).apply { text = n; isChecked = scanFlags[i]; setOnCheckedChangeListener { _, v -> scanFlags[i] = v } }
        }
        // before the first scan the boxes come with explanations, later they are one row and the results get the room
        val slim = row().apply { setPadding(dp(14), 0, dp(14), 0) }
        val slimScroll = HorizontalScrollView(this).apply { addView(slim); isVisible = false }
        val full = ScrollView(this).apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(4), dp(20), dp(16))
                boxes.forEachIndexed { i, b -> addView(withHelp(b, scanHelp[i])) }
            })
        }
        fun showResults() {
            if (slimScroll.isVisible) return
            boxes.forEach { (it.parent as android.view.ViewGroup).removeView(it); slim.addView(it, LinearLayout.LayoutParams(-2, -2)) }
            full.isVisible = false
            slimScroll.isVisible = true
            panes.isVisible = true
        }
        fun idle() {
            bar.visibility = View.INVISIBLE
            button.text = "Scan"
            boxes.forEach { it.isEnabled = true }
        }
        fun run(o: Scan.Options, state: Scan.State, gen: Int) {
            bar.visibility = View.VISIBLE
            button.text = "Stop"
            boxes.forEach { it.isEnabled = false }
            job = lifecycleScope.launch {
                val me = coroutineContext[Job]
                val asking = launch { askAboutSlowClasses(state.watch) }
                try {
                    val r = withContext(Session.dispatcher) { Scan.run(o, state, { results.add(gen, it) }) { s -> stat.post { if (me?.isActive == true) stat.text = s } } }
                    idle()
                    if (state.low) {
                        stat.text = "Paused, memory is almost full. ${r.summary}"
                        lowMemoryDialog(o, state, { stat.text = "Stopped, the list is not complete. ${r.summary}" }) { next -> state.resumed++; run(next, state, gen) }
                    } else {
                        Scan.last = r
                        stat.text = r.summary
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    stat.text = "Scan failed: ${explain(t)}"
                    idle()
                } finally {
                    asking.cancel()
                }
            }
        }
        fun go() {
            if (job?.isActive == true) {
                job?.cancel()
                stat.text = "Stopped, the list is not complete"
                return idle()
            }
            val o = Scan.Options(scanFlags[0], scanFlags[1], scanFlags[2], scanFlags[3], scanFlags[4])
            if (!o.manifest && !o.secrets && !o.code && !o.protections) {
                stat.text = "Tick at least one of the first four boxes"
                return
            }
            Scan.last = null
            showResults()
            run(o, Scan.State(), results.clear())
        }
        button = textButton("Scan", ::go)
        val head = row().apply {
            setPadding(dp(20), dp(8), dp(8), 0)
            addView(TextView(context).apply { text = "Scan for problems"; textSize = 18f; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(head)
            addView(slimScroll)
            addView(stat)
            addView(bar)
            addView(full, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        panes = resultDialog(head, box, list, results) { job?.cancel() }
        panes.isVisible = false
        Scan.last?.let { r ->
            val gen = results.clear()
            r.hits.forEach { results.add(gen, it) }
            stat.text = r.summary
            showResults()
        }
    }

    private fun usagesDialog(n: JavaNode) {
        val results = HitList()
        val stat = TextView(this).apply { textSize = 12f; setPadding(dp(20), dp(4), dp(20), dp(4)) }
        val list = ListView(this).apply { adapter = results.adapter }
        val head = row().apply {
            setPadding(dp(20), dp(8), dp(8), 0)
            addView(TextView(context).apply { text = "Usages of ${n.name}"; textSize = 18f; isSingleLine = true; ellipsize = TextUtils.TruncateAt.MIDDLE }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(head)
            addView(stat)
        }
        val gen = results.clear()
        val job = lifecycleScope.launch {
            try {
                withContext(Session.dispatcher) { Search.usages(n, { results.add(gen, it) }) { s -> stat.post { stat.text = s } } }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                stat.text = "Failed: ${explain(t)}"
            }
        }
        resultDialog(head, box, list, results) { job.cancel() }
    }

    // ---------------------------------------------------------------- menu actions

    private fun manifestTab(): Tab? = Session.decompiler?.resources?.firstOrNull { it.type == ResourceType.MANIFEST }
        ?.let { r -> Tab("res:" + r.deobfName, "AndroidManifest.xml", res = r) { loadResource(r) } }

    private fun openManifest() = manifestTab()?.let { openTab(it) } ?: toast("No AndroidManifest.xml in this file")

    private fun openMainActivity() = work("Reading manifest", false) {
        val name = withContext(Session.dispatcher) {
            val xml = (manifestTab()?.load?.invoke() as? TextContent)?.text ?: return@withContext null
            val p = android.util.Xml.newPullParser().apply { setInput(xml.reader()) }
            var pkg = ""
            var act: String? = null
            var main = false
            while (p.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (p.eventType != org.xmlpull.v1.XmlPullParser.START_TAG) continue
                fun attr(n: String) = (0 until p.attributeCount).firstOrNull { p.getAttributeName(it).substringAfter(':') == n }?.let(p::getAttributeValue)
                when (p.name) {
                    "manifest" -> pkg = attr("package") ?: ""
                    "activity" -> { act = attr("name"); main = false }
                    "activity-alias" -> { act = attr("targetActivity"); main = false }
                    "action" -> if (attr("name") == "android.intent.action.MAIN") main = true
                    "category" -> if (main && attr("name") == "android.intent.category.LAUNCHER") break
                }
                if (p.name == "service" || p.name == "receiver") act = null
            }
            act?.takeIf { main }?.let { if (it.startsWith(".")) pkg + it else if ('.' in it) it else "$pkg.$it" }
        }
        val cls = name?.let { Session.decompiler?.searchJavaClassByOrigFullName(it) }
        status.text = name ?: "No launcher activity in the manifest"
        if (cls != null) goTo(cls) else if (name != null) status.text = "$name is not in the loaded code"
    }

    private fun startExport(gradle: Boolean) {
        exportGradle = gradle
        createZip.launch(Session.title.substringBeforeLast('.').ifBlank { "export" } + if (gradle) "-gradle.zip" else "-sources.zip")
    }

    private fun export(uri: Uri) = work("Exporting", true) {
        val job = workJob!!
        try {
            withContext(Session.dispatcher) {
                Session.export(exportGradle, uri, { done, total ->
                    status.post { if (job.isActive) status.text = if (total < 0) "Writing zip…" else "Decompiling $done / $total" }
                }) { !job.isActive }
            }
        } catch (t: Throwable) {
            // don't leave a broken zip behind
            runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, uri) }
            throw t
        }
        status.text = "Export finished"
        toast("Export finished")
    }

    private fun settingsDialog() {
        val s = Settings(this)
        val opts = listOf<Triple<String, () -> Boolean, (Boolean) -> Unit>>(
            Triple("Deobfuscation", { s.deobf }, { s.deobf = it }),
            Triple("Show inconsistent code", { s.showBad }, { s.showBad = it }),
            Triple("Use debug info", { s.debugInfo }, { s.debugInfo = it }),
            Triple("Use imports", { s.useImports }, { s.useImports = it }),
            Triple("Inline anonymous classes and synthetic methods", { s.inline }, { s.inline = it }),
            Triple("Escape unicode", { s.escapeUnicode }, { s.escapeUnicode = it }),
        )
        val checks = opts.map { o -> CheckBox(this).apply { text = o.first; isChecked = o.second(); minHeight = dp(44) } }
        fun spinner(items: List<String>, sel: Int) = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, items)
            setSelection(sel.coerceIn(0, items.size - 1))
        }
        val mode = spinner(DecompilationMode.values().map { it.name.lowercase().replaceFirstChar(Char::uppercase) }, s.mode)
        val threads = spinner((1..8).map { "$it" }, s.threads - 1)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            checks.forEach(::addView)
            addView(TextView(context).apply { text = "Decompilation mode"; setPadding(dp(4), dp(10), 0, 0) })
            addView(mode)
            addView(TextView(context).apply { text = "Threads (fewer threads use less memory)"; setPadding(dp(4), dp(10), 0, 0) })
            addView(threads)
        }
        MaterialAlertDialogBuilder(this).setTitle("Settings").setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton(if (Session.decompiler != null) "Save and reload" else "Save") { _, _ ->
                opts.zip(checks).forEach { (o, c) -> o.third(c.isChecked) }
                s.mode = mode.selectedItemPosition
                s.threads = threads.selectedItemPosition + 1
                reload()
            }.show()
    }

    private fun guide() {
        val html = resources.openRawResource(R.raw.guide_vi).use { it.reader().readText() }
        val v = TextView(this).apply {
            text = android.text.SpannableStringBuilder(android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_COMPACT).trim()).apply {
                // the default bullets touch the text
                getSpans(0, length, android.text.style.BulletSpan::class.java).forEach {
                    val from = getSpanStart(it)
                    val to = getSpanEnd(it)
                    removeSpan(it)
                    setSpan(android.text.style.BulletSpan(dp(10)), from, to, android.text.Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
                }
            }
            textSize = 15f
            setLineSpacing(0f, 1.15f)
            setPadding(dp(24), dp(12), dp(24), dp(12))
        }
        MaterialAlertDialogBuilder(this).setTitle("Hướng dẫn sử dụng").setView(ScrollView(this).apply { addView(v) })
            .setPositiveButton("Đóng", null).show()
    }

    private fun about() = MaterialAlertDialogBuilder(this).setTitle("JADX Droid ${BuildConfig.VERSION_NAME}")
        .setMessage("Unofficial Android front end for jadx.\n\nDecompiler: jadx-core ${BuildConfig.JADX_VERSION} by skylot, Apache License 2.0\ngithub.com/skylot/jadx\n\n" +
            "Tap a name for actions, double tap to go to its declaration, long press and drag to select text, pinch to change the font size.")
        .setPositiveButton("OK", null).show()
}

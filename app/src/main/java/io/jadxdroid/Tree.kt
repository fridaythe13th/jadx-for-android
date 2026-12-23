package io.jadxdroid

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import jadx.api.JadxDecompiler
import jadx.api.JavaClass
import jadx.api.JavaNode
import jadx.api.ResourceType
import jadx.core.dex.attributes.AFlag
import jadx.core.dex.attributes.AType
import jadx.core.dex.nodes.ClassNode
import jadx.core.xmlgen.ResContainer

enum class Icon(val letter: String, val color: Int) {
    FOLDER("", 0xFFD9A441.toInt()), PACKAGE("", 0xFF8E9BAA.toInt()), CLASS("C", 0xFF3D8BD4.toInt()),
    INTERFACE("I", 0xFF4B9E5F.toInt()), ENUM("E", 0xFF9A6CC4.toInt()), ANNOTATION("@", 0xFFB08B2E.toInt()),
    METHOD("m", 0xFFC75450.toInt()), FIELD("f", 0xFFC98A1B.toInt()), FILE("≡", 0xFF7A8794.toInt()),
    XML("<>", 0xFFCB7832.toInt()), IMAGE("▣", 0xFF4F9E97.toInt()), INFO("i", 0xFF6C7A89.toInt()),
    HIGH("H", 0xFFD64541.toInt()), MEDIUM("M", 0xFFE08A1E.toInt()), LOW("L", 0xFF3D8BD4.toInt())
}

class IconDrawable(private val icon: Icon, private val px: Int) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(c: Canvas) {
        val b = RectF(bounds)
        p.color = icon.color
        if (icon.letter.isEmpty()) {
            val h = b.height()
            c.drawRoundRect(b.left, b.top + h * .14f, b.left + b.width() * .5f, b.bottom - h * .3f, h * .1f, h * .1f, p)
            c.drawRoundRect(b.left, b.top + h * .27f, b.right, b.bottom - h * .1f, h * .1f, h * .1f, p)
            return
        }
        c.drawRoundRect(b, px * .28f, px * .28f, p)
        p.color = Color.WHITE
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.DEFAULT_BOLD
        p.textSize = px * if (icon.letter.length > 1) .5f else .68f
        c.drawText(icon.letter, b.centerX(), b.centerY() - (p.ascent() + p.descent()) / 2, p)
    }

    override fun getIntrinsicWidth() = px
    override fun getIntrinsicHeight() = px
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** children == null means a leaf. slow = children must be loaded off the main thread. */
class TreeNode(
    val title: String, val icon: Icon, val slow: Boolean = false,
    val node: JavaNode? = null, val tab: (() -> Tab)? = null,
    private val loader: (() -> List<TreeNode>)? = null,
) {
    val expandable get() = loader != null
    val children: List<TreeNode> by lazy { loader?.invoke() ?: emptyList() }
    var expanded = false
    var depth = 0
}

fun iconOf(c: ClassNode): Icon = c.accessFlags.let {
    when {
        it.isAnnotation -> Icon.ANNOTATION
        it.isInterface -> Icon.INTERFACE
        it.isEnum -> Icon.ENUM
        else -> Icon.CLASS
    }
}

fun classTab(c: JavaClass) = Tab("cls:" + c.rawName, c.name, cls = c)

object TreeBuilder {
    fun build(d: JadxDecompiler): List<TreeNode> = listOf(
        TreeNode("Source code", Icon.FOLDER) { packages(d) },
        TreeNode("Resources", Icon.FOLDER) { resources(d) },
        TreeNode("APK signature", Icon.INFO, tab = { Tab("signature", "APK signature") { TextContent(signatureInfo(), Lang.PLAIN) } }),
        TreeNode("Summary", Icon.INFO, tab = { Tab("summary", "Summary") { TextContent(summary(), Lang.PLAIN) } }),
    )

    private class Dir<T> {
        val dirs = sortedMapOf<String, Dir<T>>(String.CASE_INSENSITIVE_ORDER.thenComparing(naturalOrder()))
        val items = ArrayList<T>()
        fun at(path: List<String>): Dir<T> = path.fold(this) { d, s -> d.dirs.getOrPut(s) { Dir() } }
    }

    private fun packages(d: JadxDecompiler): List<TreeNode> {
        val root = Dir<JavaClass>()
        d.classes.forEach { c -> root.at(c.`package`.split('.').filter { it.isNotEmpty() }).items += c }
        return dirNodes(root, ".", Icon.PACKAGE) { classNode(d, it.classNode) }
    }

    private fun <T> dirNodes(dir: Dir<T>, sep: String, icon: Icon, leaf: (T) -> TreeNode): List<TreeNode> =
        dir.dirs.map { (n, child) ->
            // like jadx-gui: chains of packages with a single child are shown as one row
            var name = n
            var cur = child
            while (cur.items.isEmpty() && cur.dirs.size == 1) {
                val (k, v) = cur.dirs.entries.first()
                name += sep + k
                cur = v
            }
            val target = cur
            TreeNode(name, icon) { dirNodes(target, sep, icon, leaf) }
        } + dir.items.map(leaf).sortedBy { it.title.lowercase() }

    private fun classNode(d: JadxDecompiler, c: ClassNode): TreeNode {
        val jc = d.getJavaNodeByRef(c) as JavaClass
        return TreeNode(jc.name, iconOf(c), node = jc) {
            // ClassNode is used directly: the JavaClass getters would decompile the class
            val inner = c.innerClasses.filter { !it.contains(AFlag.DONT_GENERATE) && !it.contains(AType.ANONYMOUS_CLASS) }
                .map { classNode(d, it) }.sortedBy { it.title }
            val fields = c.fields.filter { !it.contains(AFlag.DONT_GENERATE) }
                .map { TreeNode("${it.alias} : ${it.type.short()}", Icon.FIELD, node = d.getJavaNodeByRef(it)) }
            val methods = c.methods.filter { !it.contains(AFlag.DONT_GENERATE) }.map { m ->
                val name = if (m.methodInfo.isConstructor) c.alias else if (m.methodInfo.isClassInit) "static {}" else m.alias
                val args = m.methodInfo.argumentsTypes.joinToString(", ") { it.short() }
                TreeNode(if (m.methodInfo.isClassInit) name else "$name($args) : ${m.methodInfo.returnType.short()}", Icon.METHOD, node = d.getJavaNodeByRef(m))
            }
            inner + fields + methods
        }
    }

    private fun Any.short() = toString().replace(Regex("[\\w$]+\\."), "")

    private fun resources(d: JadxDecompiler): List<TreeNode> {
        val root = Dir<TreeNode>()
        for (r in d.resources) {
            val parts = r.deobfName.split('/', '\\').filter { it.isNotEmpty() }
            val name = parts.lastOrNull() ?: continue
            if (r.type == ResourceType.CODE) continue
            val tab = { Tab("res:" + r.deobfName, name, res = r) { loadResource(r) } }
            root.at(parts.dropLast(1)).items += if (r.type == ResourceType.ARSC) {
                TreeNode(name, Icon.FILE, slow = true) { table(r.loadContent()) }
            } else TreeNode(name, when (r.type) {
                ResourceType.MANIFEST, ResourceType.XML, ResourceType.HTML -> Icon.XML
                ResourceType.IMG -> Icon.IMAGE
                else -> Icon.FILE
            }, tab = tab)
        }
        return dirNodes(root, "/", Icon.FOLDER) { it }
    }

    private fun table(c: ResContainer): List<TreeNode> {
        val root = Dir<TreeNode>()
        fun add(x: ResContainer, path: String) {
            val parts = path.split('/').filter { it.isNotEmpty() }
            val name = parts.lastOrNull() ?: return
            root.at(parts.dropLast(1)).items += TreeNode(name, Icon.XML, tab = { Tab("arsc:$path", name) { loadContainer(x) } })
        }
        add(c, "res/values/public.xml")
        c.subFiles.forEach { add(it, it.fileName) }
        return dirNodes(root, "/", Icon.FOLDER) { it }
    }
}

class TreeAdapter(private val onOpen: (TreeNode) -> Unit, private val onLoad: (TreeNode, () -> Unit) -> Unit,
                  private val onLong: (TreeNode) -> Unit) : RecyclerView.Adapter<TreeAdapter.VH>() {
    private val rows = ArrayList<TreeNode>()

    class VH(val root: LinearLayout, val arrow: TextView, val text: TextView) : RecyclerView.ViewHolder(root)

    fun setRoots(r: List<TreeNode>) {
        rows.clear()
        rows += r
        notifyDataSetChanged()
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, t: Int): VH {
        val ctx = parent.context
        val row = LinearLayout(ctx).apply {
            layoutParams = RecyclerView.LayoutParams(-1, ctx.dp(38))
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(ctx.attrRes(android.R.attr.selectableItemBackground))
        }
        val arrow = TextView(ctx).apply { gravity = Gravity.CENTER; textSize = 13f }
        val text = TextView(ctx).apply {
            textSize = 14f; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END; compoundDrawablePadding = ctx.dp(7)
        }
        row.addView(arrow, LinearLayout.LayoutParams(ctx.dp(26), -1))
        row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        val vh = VH(row, arrow, text)
        arrow.setOnClickListener { vh.item()?.let { if (it.expandable) toggle(it) else onOpen(it) } }
        row.setOnClickListener { vh.item()?.let { if (it.node != null || it.tab != null) onOpen(it) else toggle(it) } }
        row.setOnLongClickListener { vh.item()?.let(onLong); true }
        return vh
    }

    private fun VH.item() = rows.getOrNull(bindingAdapterPosition)

    override fun onBindViewHolder(h: VH, pos: Int) {
        val n = rows[pos]
        val ctx = h.root.context
        h.root.setPadding(ctx.dp(4 + 13 * n.depth), 0, ctx.dp(8), 0)
        h.arrow.text = if (!n.expandable) "" else if (n.expanded) "▾" else "▸"
        h.arrow.contentDescription = if (!n.expandable) null else if (n.expanded) "Collapse" else "Expand"
        h.text.text = n.title
        h.text.setCompoundDrawablesRelativeWithIntrinsicBounds(IconDrawable(n.icon, ctx.dp(17)), null, null, null)
    }

    private fun toggle(n: TreeNode) {
        if (n.slow && !n.expanded) onLoad(n) { toggleNow(n) } else toggleNow(n)
    }

    private fun toggleNow(n: TreeNode) {
        val i = rows.indexOf(n)
        if (i < 0) return
        if (n.expanded) {
            var end = i + 1
            while (end < rows.size && rows[end].depth > n.depth) end++
            rows.subList(i + 1, end).onEach { it.expanded = false }.clear()
            notifyItemRangeRemoved(i + 1, end - i - 1)
        } else {
            n.children.forEach { it.depth = n.depth + 1 }
            rows.addAll(i + 1, n.children)
            notifyItemRangeInserted(i + 1, n.children.size)
        }
        n.expanded = !n.expanded
        notifyItemChanged(i)
    }

    /** Expands the tree down to the class and returns its row, or -1. */
    fun reveal(cls: JavaClass): Int {
        fun open(n: TreeNode) { if (!n.expanded) toggleNow(n) }
        var cur = rows.firstOrNull { it.depth == 0 } ?: return -1
        open(cur)
        var rest = cls.`package`
        while (rest.isNotEmpty()) {
            cur = cur.children.firstOrNull { it.icon == Icon.PACKAGE && (rest == it.title || rest.startsWith(it.title + ".")) } ?: return -1
            open(cur)
            rest = rest.removePrefix(cur.title).removePrefix(".")
        }
        return rows.indexOf(cur.children.firstOrNull { it.node == cls } ?: return -1)
    }
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Context.attrRes(a: Int): Int = android.util.TypedValue().also { theme.resolveAttribute(a, it, true) }.resourceId
fun Context.attrColor(a: Int): Int = com.google.android.material.color.MaterialColors.getColor(this, a, Color.GRAY)

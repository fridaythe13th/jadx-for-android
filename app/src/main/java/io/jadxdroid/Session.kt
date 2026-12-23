package io.jadxdroid

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import jadx.api.JadxArgs
import jadx.api.JadxDecompiler
import jadx.api.JavaClass
import jadx.api.JavaMethod
import jadx.api.JavaNode
import jadx.api.JavaVariable
import jadx.api.ResourceFile
import jadx.api.args.*
import jadx.api.data.CodeRefType
import jadx.api.data.ICodeRename
import jadx.api.data.IJavaNodeRef
import jadx.api.data.impl.JadxCodeData
import jadx.api.data.impl.JadxCodeRef
import jadx.api.data.impl.JadxCodeRename
import jadx.api.data.impl.JadxNodeRef
import jadx.core.export.ExportGradleType
import jadx.core.plugins.files.SingleDirFilesGetter
import jadx.api.DecompilationMode
import kotlinx.coroutines.asCoroutineDispatcher
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var deobf get() = p.getBoolean("deobf", false); set(v) = p.edit().putBoolean("deobf", v).apply()
    var showBad get() = p.getBoolean("showBad", false); set(v) = p.edit().putBoolean("showBad", v).apply()
    var debugInfo get() = p.getBoolean("debugInfo", true); set(v) = p.edit().putBoolean("debugInfo", v).apply()
    var useImports get() = p.getBoolean("imports", true); set(v) = p.edit().putBoolean("imports", v).apply()
    var inline get() = p.getBoolean("inline", true); set(v) = p.edit().putBoolean("inline", v).apply()
    var escapeUnicode get() = p.getBoolean("escape", false); set(v) = p.edit().putBoolean("escape", v).apply()
    var mode get() = p.getInt("mode", 0); set(v) = p.edit().putInt("mode", v).apply()
    var threads get() = p.getInt("threads", defaultThreads); set(v) = p.edit().putInt("threads", v).apply()
    var paneDp get() = p.getInt("pane", 250); set(v) = p.edit().putInt("pane", v).apply()
    var wrap get() = p.getBoolean("wrap", true); set(v) = p.edit().putBoolean("wrap", v).apply()
    var quickX get() = p.getFloat("quickX", 1f); set(v) = p.edit().putFloat("quickX", v).apply()
    var quickY get() = p.getFloat("quickY", 1f); set(v) = p.edit().putFloat("quickY", v).apply()
    var fontSp get() = p.getFloat("font", 12f); set(v) = p.edit().putFloat("font", v).apply()

    companion object {
        val defaultThreads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
    }
}

/** Everything about the opened file. Lives as long as the process, not the activity. */
object Session {
    // jadx recursion is deep, default Android thread stacks (1 MB) are too small
    val dispatcher = Executors.newFixedThreadPool(6) { r ->
        Thread(null, r, "jadx-worker", 16L * 1024 * 1024).apply { isDaemon = true }
    }.asCoroutineDispatcher()

    var decompiler: JadxDecompiler? = null
        private set
    var title = ""
        private set
    var files: List<File> = emptyList()
        private set
    val tabs = ArrayList<Tab>()
    var current: Tab? = null
    private var renames = ArrayList<ICodeRename>()
    private var renameFile: File? = null
    private val work get() = File(App.instance.cacheDir, "work")

    /** Copies the picked documents to a private folder; bundles (.apks, .xapk...) are unpacked to their APKs. */
    fun importUris(ctx: Context, uris: List<Uri>): List<File> {
        val dir = File(work, "input-" + System.nanoTime()).apply { mkdirs() }
        return uris.flatMap { uri ->
            var name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: uri.lastPathSegment ?: "input.apk"
            name = name.substringAfterLast('/').replace(Regex("[^\\w.\\- ()]"), "_").ifBlank { "input.apk" }
            val f = File(dir, name)
            LoadLog.step("Chép file vào bộ nhớ riêng của app", "Đọc $name từ app quản lý file, ghi vào ${dir.path}", "Làm vậy vì jadx cần đọc file nhiều lần, ở vị trí bất kỳ")
            (ctx.contentResolver.openInputStream(uri) ?: throw IOException("Can't read $uri")).use { i ->
                f.outputStream().use { i.copyTo(it) }
            }
            LoadLog.add("INFO  $name: ${size(f)}")
            unpackBundle(f)
        }
    }

    private fun size(f: File) = String.format(java.util.Locale.ROOT, "%.2f MB", f.length() / 1048576.0)

    private fun unpackBundle(f: File): List<File> {
        if (f.extension.lowercase() !in setOf("apks", "xapk", "apkm", "zip")) return listOf(f)
        val out = ArrayList<File>()
        LoadLog.step("Giải nén gói nhiều APK", "Lấy các file .apk bên trong ${f.name}")
        ZipFile(f).use { zip ->
            for (e in zip.entries()) {
                if (e.isDirectory || !e.name.endsWith(".apk")) continue
                // only the last path segment is used, so an entry can't escape the folder
                val t = File(f.parentFile, "${out.size}-" + e.name.substringAfterLast('/').substringAfterLast('\\'))
                zip.getInputStream(e).use { i -> t.outputStream().use { i.copyTo(it) } }
                out += t
                LoadLog.add("INFO  ${e.name}: ${size(t)}")
            }
        }
        if (out.isEmpty()) return listOf(f)
        f.delete()
        return out
    }

    @Synchronized
    fun load(input: List<File>, name: String) {
        close(keep = input)
        LoadLog.step("Kiểm tra file và nạp tên đã đổi", "Tính SHA-256 để nhận ra file, rồi tìm các tên đã đổi ở lần mở trước")
        input.forEach { LoadLog.add("INFO  ${it.name}: ${size(it)}") }
        val hash = hash(input)
        LoadLog.add("INFO  SHA-256: $hash")
        val s = Settings(App.instance)
        val id = work.resolve("s-" + System.nanoTime())
        val args = JadxArgs().apply {
            inputFiles = input.toMutableList()
            outDir = File(id, "out")
            filesGetter = SingleDirFilesGetter(File(id, "jadx").toPath())
            security = AndroidSecurity()
            codeCache = DiskCodeCache(File(id, "code"), Runtime.getRuntime().maxMemory() / 64)
            threadsCount = s.threads
            isDeobfuscationOn = s.deobf
            generatedRenamesMappingFileMode = GeneratedRenamesMappingFileMode.IGNORE
            isShowInconsistentCode = s.showBad
            isDebugInfo = s.debugInfo
            isUseImports = s.useImports
            isInlineAnonymousClasses = s.inline
            isInlineMethods = s.inline
            isEscapeUnicode = s.escapeUnicode
            decompilationMode = DecompilationMode.values()[s.mode]
        }
        renameFile = File(App.instance.filesDir, "renames").apply { mkdirs() }.resolve("$hash.json")
        renames = readRenames(renameFile!!)
        LoadLog.add("INFO  Tên đã đổi: ${renames.size}")
        fun on(b: Boolean) = if (b) "bật" else "tắt"
        LoadLog.step("Khởi động jadx", "jadx-core ${BuildConfig.JADX_VERSION}, chế độ dịch ${args.decompilationMode.name}, ${args.threadsCount} luồng",
            "Deobfuscation ${on(s.deobf)}, debug info ${on(s.debugInfo)}, import ${on(s.useImports)}, inline ${on(s.inline)}, code lỗi ${on(s.showBad)}",
            "RAM tối đa cho app: ${Runtime.getRuntime().maxMemory() / 1048576} MB")
        args.codeData = JadxCodeData().also { it.renames = renames.toList() }
        val d = JadxDecompiler(args)
        try {
            d.load()
            LoadLog.step("Kiểm tra kết quả", "Phải có ít nhất một class hoặc một resource thì mới coi là mở được")
            LoadLog.add("INFO  ${d.classes.size} class, ${d.resources.size} resource")
            // a file jadx can't read is listed as the only resource
            val containers = input.filter { it.extension.lowercase() in setOf("apk", "jar", "aar", "zip", "dex", "class", "apks", "xapk", "apkm") }.map { it.name }
            if (d.classes.isEmpty() && d.resources.all { it.originalName.substringAfterLast('/') in containers })
                throw IOException("No code or resources found in $name. The file is damaged or not a supported format.")
        } catch (t: Throwable) {
            runCatching { d.close() }
            id.deleteRecursively()
            throw t
        }
        files = input
        title = name
        decompiler = d
    }

    @Synchronized
    fun close(keep: List<File> = emptyList()) {
        decompiler?.let { runCatching { it.close() } }
        decompiler = null
        Scan.last = null
        val keepDirs = keep.map { it.parentFile }.toSet()
        work.listFiles()?.forEach { if (it !in keepDirs) it.deleteRecursively() }
        files = emptyList()
        title = ""
    }

    private fun hash(input: List<File>): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16)
        input.sortedBy { it.length() }.forEach { f ->
            f.inputStream().use { i ->
                while (true) {
                    val n = i.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ---- renames ----

    private fun readRenames(f: File): ArrayList<ICodeRename> {
        val list = ArrayList<ICodeRename>()
        if (!f.exists()) return list
        try {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val ref = JadxNodeRef(IJavaNodeRef.RefType.valueOf(o.getString("type")), o.getString("cls"),
                    if (o.has("id")) o.getString("id") else null)
                val code = if (o.has("code")) JadxCodeRef(CodeRefType.valueOf(o.getString("code")), o.getInt("idx")) else null
                list += JadxCodeRename(ref, code, o.getString("name"))
            }
        } catch (e: Exception) {
            LogProvider.add("WARN can't read saved renames: $e")
        }
        return list
    }

    private fun writeRenames() {
        val arr = JSONArray()
        renames.forEach { r ->
            arr.put(JSONObject().apply {
                put("type", r.nodeRef.type.name)
                put("cls", r.nodeRef.declaringClass)
                r.nodeRef.shortId?.let { put("id", it) }
                r.codeRef?.let { put("code", it.attachType.name); put("idx", it.index) }
                put("name", r.newName)
            })
        }
        renameFile?.writeText(arr.toString())
    }

    /** Renames a node (blank name = restore the original) and drops the code of all affected classes. */
    fun rename(node: JavaNode, newName: String): Set<JavaClass> {
        val d = decompiler ?: return emptySet()
        val affected = LinkedHashSet<JavaClass>()
        val related: List<JavaNode> = if (node is JavaMethod) (node.overrideRelatedMethods + node).distinct() else listOf(node)
        for (n in related) {
            affected += n.topParentClass
            n.useIn.forEach { affected += it.topParentClass }
        }
        val nodeRef: JadxNodeRef
        val codeRef: JadxCodeRef?
        if (node is JavaVariable) {
            nodeRef = JadxNodeRef.forMth(node.mth)
            codeRef = JadxCodeRef.forVar(node)
        } else {
            nodeRef = JadxNodeRef.forJavaNode(node) ?: return emptySet()
            codeRef = null
        }
        renames.removeAll { it.nodeRef == nodeRef && it.codeRef == codeRef }
        if (newName.isBlank()) node.removeAlias() else renames.add(JadxCodeRename(nodeRef, codeRef, newName))
        writeRenames()
        d.args.codeData = JadxCodeData().also { it.renames = renames.sorted() }
        d.reloadCodeData()
        // only the code is dropped: a deep reload (JavaClass.unload) would replace the nodes used by the tree and lose @Override info
        affected.forEach { it.classNode.unloadFromCache(); it.classNode.unload() }
        return affected
    }

    // ---- export ----

    fun export(gradle: Boolean, out: Uri, progress: (Long, Long) -> Unit, cancelled: () -> Boolean) {
        val d = decompiler ?: return
        val dir = File(work, "export-" + System.nanoTime()).apply { mkdirs() }
        val a = d.args
        try {
            a.outDir = dir
            a.outDirSrc = File(dir, "sources")
            a.outDirRes = File(dir, "resources")
            a.exportGradleType = if (gradle) ExportGradleType.AUTO else null
            val task = d.saveTaskExecutor
            task.execute()
            while (task.isRunning) {
                if (cancelled()) {
                    task.terminate()
                    task.awaitTermination()
                    return
                }
                progress(task.progress.toLong(), task.tasksCount.toLong())
                Thread.sleep(200)
            }
            progress(-1, -1)
            val os = App.instance.contentResolver.openOutputStream(out, "wt") ?: throw IOException("Can't write output")
            ZipOutputStream(os.buffered()).use { zip ->
                dir.walkTopDown().filter { it.isFile }.forEach { f ->
                    if (cancelled()) return
                    zip.putNextEntry(ZipEntry(f.relativeTo(dir).invariantSeparatorsPath))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        } finally {
            a.exportGradleType = null
            dir.deleteRecursively()
        }
    }
}

enum class Mode(val label: String) { JAVA("Code"), SMALI("Smali"), SIMPLE("Simple"), FALLBACK("Fallback") }

class Tab(val id: String, var title: String, val cls: JavaClass? = null, val res: ResourceFile? = null, val load: (() -> Content)? = null) {
    var mode = Mode.JAVA
    var scrollX = 0f
    var scrollY = 0f
}

sealed interface Content
class TextContent(val text: String, val lang: Lang) : Content
class ImageContent(val bytes: ByteArray) : Content

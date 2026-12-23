package io.jadxdroid

import jadx.api.JadxDecompiler
import jadx.core.dex.nodes.RootNode
import jadx.core.dex.visitors.IDexTreeVisitor
import java.util.Locale

/**
 * Step by step log of opening a file: what runs, how it runs and the log lines of each step.
 * The steps inside JadxDecompiler.load() are reported by calls that JadxAndroidPatch adds at build time.
 */
object LoadLog {
    private const val MAX_LINES = 400

    private class Step(val title: String, val how: List<String>) {
        val t0 = System.nanoTime()
        var t1 = 0L
        var failed = false
        val lines = ArrayList<String>()
        var skipped = 0
        var now: String? = null

        fun seconds() = ((if (t1 == 0L) System.nanoTime() else t1) - t0) / 1e9
    }

    @Volatile
    var active = false
        private set

    private var name = ""
    private val steps = ArrayList<Step>()
    private var start = 0L
    private var end = 0L
    private var result: String? = null
    private var passIndex = 0

    val isEmpty: Boolean @Synchronized get() = steps.isEmpty()

    @Synchronized
    fun begin(what: String) {
        name = what
        steps.clear()
        result = null
        passIndex = 0
        start = System.nanoTime()
        end = 0
        active = true
    }

    @Synchronized
    fun rename(what: String) {
        name = what
    }

    /** Starts the next step; the previous one is finished. */
    @Synchronized
    fun step(title: String, vararg how: String) {
        if (!active) return
        steps.lastOrNull()?.finish()
        steps += Step(title, how.asList())
    }

    @Synchronized
    fun add(line: String) {
        val s = steps.lastOrNull()
        if (!active || s == null) return
        if (s.lines.size >= MAX_LINES) {
            s.skipped++
            return
        }
        s.lines += String.format(Locale.ROOT, "+%.2fs  ", s.seconds()) + line.trimEnd().replace("\t", "    ")
    }

    @Synchronized
    fun done(summary: String) {
        steps.lastOrNull()?.finish()
        fun count(level: String) = steps.sumOf { s -> s.lines.count { it.substringAfter("  ").startsWith(level) } }
        val errors = count("ERROR")
        val warnings = count("WARN")
        result = "✓ XONG: $summary" + if (errors + warnings > 0) "; log có $errors ERROR, $warnings WARN" else ""
        stop()
    }

    @Synchronized
    fun fail(t: Throwable) {
        add("ERROR " + android.util.Log.getStackTraceString(t).ifBlank { t.toString() })
        steps.lastOrNull()?.let { it.failed = true; it.finish() }
        result = "✗ LỖI: ${t.message ?: t.javaClass.simpleName}"
        stop()
    }

    private fun stop() {
        end = System.nanoTime()
        active = false
    }

    private fun Step.finish() {
        now = null
        if (t1 == 0L) t1 = System.nanoTime()
    }

    // ---- called from the patched jadx code, must never throw

    @JvmStatic
    fun phase(d: JadxDecompiler, id: String) {
        if (!active) return
        try {
            val a = d.args
            when (id) {
                "loadPlugins" -> step("Nạp plugin của jadx",
                    "Tìm và khởi động các plugin đi kèm app: đọc DEX, đọc JAR/CLASS, đọc metadata Kotlin")
                "loadInputFiles" -> {
                    add("INFO  Plugin đang bật: " + d.pluginManager.resolvedPluginContexts.joinToString(", ") { it.pluginId })
                    step("Đọc file code (DEX/CLASS)",
                        "Đưa ${a.inputFiles.size} file cho từng plugin, plugin nào nhận ra định dạng thì đọc")
                }
                "root" -> step("Tạo cây chương trình rỗng",
                    "Tạo RootNode để chứa mọi class, package và hằng số" + if (a.isDeobfuscationOn) "; Deobfuscation đang bật nên sẽ tạo tên mới cho tên bị rút gọn" else "; Deobfuscation đang tắt nên giữ nguyên tên")
                "loadClasses" -> step("Nạp class vào bộ nhớ",
                    "Duyệt lần lượt từng class trong DEX, lấy field và method; chưa dịch ra Java")
                "getResources" -> {
                    add("INFO  Đã nạp ${d.root.getClasses(true).size} class (tính cả class lồng nhau)")
                    step("Liệt kê resource", "Đọc danh sách file trong APK: manifest, layout, ảnh...; chưa giải mã nội dung")
                }
                "loadResources" -> {
                    val r = d.resources
                    add("INFO  Tìm thấy ${r.size} file")
                    r.groupingBy { it.type.name }.eachCount().entries.sortedByDescending { it.value }.forEach { add("INFO    ${it.key}: ${it.value}") }
                    step("Giải mã resources.arsc", "Đọc bảng resource để đổi số ID thành tên, ví dụ 0x7f0b001c thành R.layout.main")
                }
                "finishClassLoad" -> step("Sắp xếp class", "Xử lý class trùng tên, gắn class lồng nhau vào class cha, xếp theo tên")
                "initClassPath" -> step("Dựng sơ đồ kế thừa",
                    "Nạp danh sách class Android/Java có sẵn trong jadx rồi nối với class của app, để biết class nào kế thừa class nào")
                "runPreDecompileStage" -> step("Phân tích trước khi dịch",
                    "Chạy ${d.root.preDecompilePasses.size} lượt (pass), mỗi lượt đi qua toàn bộ class: đổi tên, tìm nơi sử dụng, kiểu dữ liệu, override...",
                    "Các lượt chạy lần lượt trên 1 luồng")
                "initPasses" -> step("Chuẩn bị bộ dịch Java",
                    "Khởi động ${d.root.passes.size} lượt dịch. Class chỉ được dịch khi được mở, tìm kiếm hoặc export")
                "loadFinished" -> step("Báo cho plugin là đã nạp xong", "Gọi các plugin có việc cần làm sau khi nạp")
            }
        } catch (t: Throwable) {
            add("WARN  Không ghi được log của bước $id: $t")
        }
    }

    @JvmStatic
    @Synchronized
    fun pass(v: IDexTreeVisitor, root: RootNode) {
        if (!active) return
        try {
            passIndex++
            steps.lastOrNull()?.now = "lượt $passIndex/${root.preDecompilePasses.size}: ${v.name ?: v.javaClass.simpleName}"
        } catch (_: Throwable) {
        }
    }

    // ---- text of the tab

    private fun sec(n: Double) = String.format(Locale.ROOT, "%.2f s", n)

    /** Column where the wrapped rest of a log line starts: under the text after the label or level. */
    fun hang(s: String, from: Int, end: Int): Int = when {
        s.startsWith("    Cách chạy: ", from) -> 15
        s.startsWith("      +", from) -> 20
        else -> {
            var n = 0
            while (from + n < end && s[from + n] == ' ') n++
            if (n == 15) 15 else n + 2 // 15: second line of "Cách chạy"
        }
    }

    @Synchronized
    fun render(): String = buildString {
        if (steps.isEmpty() && !active) return "Chưa mở file nào."
        append("Mở: ").append(name).append('\n')
        append("Thời gian: ").append(sec(((if (end == 0L) System.nanoTime() else end) - start) / 1e9))
        append(if (active) "  (đang chạy)\n" else "\n")
        val slow = if (active) null else steps.maxByOrNull { it.seconds() }
        steps.forEachIndexed { i, s ->
            append('\n').append(if (s.failed) "✗ " else if (s.t1 == 0L) "▶ " else "✓ ")
            append("BƯỚC ").append(i + 1).append(": ").append(s.title).append("  [").append(sec(s.seconds()))
            if (s === slow && steps.size > 1) append(", lâu nhất")
            append("]\n")
            s.how.forEachIndexed { k, h -> append(if (k == 0) "    Cách chạy: " else "               ").append(h).append('\n') }
            s.now?.let { append("    Đang chạy: ").append(it).append('\n') }
            if (s.lines.isEmpty()) append("    Log: ").append(if (s.t1 == 0L) "đang chờ..." else "bước này không ghi log").append('\n')
            else {
                append("    Log:\n")
                s.lines.forEach { l -> l.lineSequence().forEach { append("      ").append(it).append('\n') } }
                if (s.skipped > 0) append("      ... bỏ bớt ").append(s.skipped).append(" dòng\n")
            }
        }
        result?.let { append('\n').append(it).append('\n') }
    }
}

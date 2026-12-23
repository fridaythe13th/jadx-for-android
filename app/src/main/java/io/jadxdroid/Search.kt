package io.jadxdroid

import jadx.api.JavaClass
import jadx.api.JavaMethod
import jadx.api.JavaNode
import jadx.api.ResourceFile
import jadx.api.ResourceType
import jadx.core.dex.attributes.AFlag
import jadx.core.dex.nodes.ClassNode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

class Hit(val title: String, val line: String, val icon: Icon, val node: JavaNode? = null, val pos: Int = -1,
          val cls: JavaClass? = null, val tab: (() -> Tab)? = null,
          /** Not 0: the list is sorted by rank, then title. */ val rank: Int = 0, val note: String? = null)

class Query(val text: String, val ignoreCase: Boolean, val regex: Boolean, val pkg: String,
            val classes: Boolean, val methods: Boolean, val fields: Boolean, val code: Boolean, val resources: Boolean) {
    private val re = if (regex) Regex(text, if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()) else null
    fun find(s: String, from: Int = 0): Int = if (re != null) re.find(s, from)?.range?.first ?: -1 else s.indexOf(text, from, ignoreCase)
}

const val MAX_HITS = 2000

object Search {
    /** onHit and onProgress are called from worker threads. */
    suspend fun run(q: Query, onHit: (Hit) -> Unit, onProgress: (String) -> Unit) = coroutineScope {
        val d = Session.decompiler ?: return@coroutineScope
        val count = AtomicInteger()
        fun hit(h: Hit): Boolean {
            if (count.incrementAndGet() > MAX_HITS) return false
            onHit(h)
            return true
        }

        val inPkg = { p: String -> q.pkg.isBlank() || p == q.pkg || p.startsWith(q.pkg + ".") }
        if (q.classes || q.methods || q.fields) {
            onProgress("Searching names…")
            for (c: ClassNode in d.root.getClasses(false)) {
                coroutineContext.ensureActive()
                if (c.contains(AFlag.DONT_GENERATE) || !inPkg(c.`package`)) continue
                val full = c.fullName
                if (q.classes && (q.find(full) >= 0 || q.find(c.rawName) >= 0))
                    if (!hit(Hit(c.alias, full, iconOf(c), node = d.getJavaNodeByRef(c)))) break
                if (q.methods) for (m in c.methods) if (!m.contains(AFlag.DONT_GENERATE) && (q.find(m.alias) >= 0 || q.find(m.name) >= 0))
                    hit(Hit(m.alias, "$full.${m.methodInfo.shortId}", Icon.METHOD, node = d.getJavaNodeByRef(m)))
                if (q.fields) for (f in c.fields) if (!f.contains(AFlag.DONT_GENERATE) && (q.find(f.alias) >= 0 || q.find(f.name) >= 0))
                    hit(Hit(f.alias, "$full.${f.alias} : ${f.type}", Icon.FIELD, node = d.getJavaNodeByRef(f)))
            }
        }
        if (q.resources) {
            for (r in d.resources) {
                coroutineContext.ensureActive()
                if (count.get() > MAX_HITS) break
                onProgress("Searching ${r.deobfName}")
                searchResource(r, q, ::hit)
            }
        }
        if (q.code) {
            val list = d.classes.filter { inPkg(it.`package`) }
            val next = AtomicInteger()
            val cache = d.args.codeCache
            (1..d.args.threadsCount).map {
                async {
                    while (true) {
                        yield() // lets a preview of a result load while the search runs
                        val i = next.getAndIncrement()
                        if (i >= list.size || count.get() > MAX_HITS) break
                        val c = list[i]
                        val code = try {
                            cache.getCode(c.rawName) ?: c.code
                        } catch (e: Throwable) {
                            LogProvider.add("ERROR search: can't decompile ${c.fullName}: $e")
                            continue
                        }
                        eachLine(code, q) { pos, line -> hit(Hit(c.fullName, line, iconOf(c.classNode), cls = c, pos = pos)) }
                        if (i % 10 == 0) onProgress("Searching code: $i / ${list.size} classes")
                    }
                }
            }.awaitAll()
        }
        onProgress(if (count.get() > MAX_HITS) "Stopped at $MAX_HITS results, narrow the search" else "${count.get()} results")
    }

    /** Calls onLine once per matching line; it returns false to stop. */
    private fun eachLine(s: String, q: Query, onLine: (Int, String) -> Boolean) {
        var i = q.find(s)
        while (i in s.indices) {
            val a = s.lastIndexOf('\n', i - 1).let { if (i == 0) 0 else it + 1 }
            val e = s.indexOf('\n', i).let { if (it < 0) s.length else it }
            val from = maxOf(a, i - 120)
            if (!onLine(i, s.substring(from, minOf(e, i + 200)).trim())) return
            if (e >= s.length) return
            i = q.find(s, e + 1)
        }
    }

    private fun searchResource(r: ResourceFile, q: Query, hit: (Hit) -> Boolean) {
        val name = r.deobfName
        if (r.type == ResourceType.CODE) return
        if (r.type != ResourceType.ARSC && q.find(name) >= 0) hit(Hit(name.substringAfterLast('/'), name, Icon.FILE, tab = resTab(r)))
        try {
            when (r.type) {
                ResourceType.ARSC -> r.loadContent().subFiles.forEach { sub ->
                    val c = loadContainer(sub) as? TextContent ?: return@forEach
                    eachLine(c.text, q) { pos, line ->
                        hit(Hit(sub.fileName, line, Icon.XML, pos = pos, tab = { Tab("arsc:" + sub.fileName, sub.fileName.substringAfterLast('/')) { loadContainer(sub) } }))
                    }
                }
                ResourceType.IMG, ResourceType.LIB, ResourceType.FONT, ResourceType.SOUNDS, ResourceType.VIDEOS, ResourceType.ARCHIVE, ResourceType.APK -> {}
                else -> {
                    if (readResource(r, 4096).any { it.toInt() == 0 } && r.type != ResourceType.XML && r.type != ResourceType.MANIFEST) return
                    val c = loadResource(r) as? TextContent ?: return
                    eachLine(c.text, q) { pos, line -> hit(Hit(name, line, Icon.XML, pos = pos, tab = resTab(r))) }
                }
            }
        } catch (e: Throwable) {
            LogProvider.add("ERROR search in $name: $e")
        }
    }

    fun resTab(r: ResourceFile) = { Tab("res:" + r.deobfName, r.deobfName.substringAfterLast('/'), res = r) { loadResource(r) } }

    suspend fun usages(node: JavaNode, onHit: (Hit) -> Unit, onProgress: (String) -> Unit) {
        val nodes = if (node is JavaMethod) (node.overrideRelatedMethods + node).distinct() else listOf(node)
        val users = LinkedHashSet<JavaClass>()
        nodes.forEach { n -> n.useIn.forEach { users += it.topParentClass } }
        node.topParentClass?.let { users += it }
        var count = 0
        users.forEachIndexed { i, c ->
            coroutineContext.ensureActive()
            onProgress("Checking ${i + 1} / ${users.size} classes")
            val info = try {
                c.codeInfo
            } catch (e: Throwable) {
                LogProvider.add("ERROR usages: can't decompile ${c.fullName}: $e")
                return@forEachIndexed
            }
            val code = info.codeStr
            nodes.flatMap { c.getUsePlacesFor(info, it) }.distinct().sorted().forEach { pos ->
                val a = code.lastIndexOf('\n', maxOf(0, pos - 1)) + 1
                val e = code.indexOf('\n', pos).let { if (it < 0) code.length else it }
                val line = code.substring(a, e).trim()
                if (line.startsWith("import ")) return@forEach
                count++
                onHit(Hit(c.fullName, line, iconOf(c.classNode), cls = c, pos = pos))
            }
        }
        onProgress("$count usages")
    }
}

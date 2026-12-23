package io.jadxdroid

import jadx.api.ICodeCache
import jadx.api.ICodeInfo
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * jadx keeps every decompiled class in memory by default, which does not fit an Android heap.
 * Here only recent classes stay in memory (with metadata), the text of all others goes to disk
 * so a repeated code search does not decompile again.
 */
class DiskCodeCache(private val dir: File, private val maxChars: Long) : ICodeCache {
    private val mem = LinkedHashMap<String, ICodeInfo>(64, 0.75f, true)
    private var chars = 0L
    private val files = ConcurrentHashMap<String, File>()
    private val counter = AtomicInteger()

    init {
        dir.mkdirs()
    }

    override fun add(clsFullName: String, codeInfo: ICodeInfo) {
        val code = codeInfo.codeStr
        synchronized(mem) {
            mem.put(clsFullName, codeInfo)?.let { chars -= it.codeStr.length }
            chars += code.length
            val it = mem.entries.iterator()
            while (chars > maxChars && mem.size > 1 && it.hasNext()) {
                chars -= it.next().value.codeStr.length
                it.remove()
            }
        }
        try {
            val f = files.getOrPut(clsFullName) { File(dir, counter.incrementAndGet().toString()) }
            f.writeText(code)
        } catch (_: Exception) {
            files.remove(clsFullName)
        }
    }

    override fun remove(clsFullName: String) {
        synchronized(mem) { mem.remove(clsFullName)?.let { chars -= it.codeStr.length } }
        files.remove(clsFullName)?.delete()
    }

    override fun get(clsFullName: String): ICodeInfo =
        synchronized(mem) { mem[clsFullName] } ?: ICodeInfo.EMPTY

    override fun getCode(clsFullName: String): String? {
        synchronized(mem) { mem[clsFullName] }?.let { return it.codeStr }
        return try {
            files[clsFullName]?.readText()
        } catch (_: Exception) {
            null
        }
    }

    override fun contains(clsFullName: String) = synchronized(mem) { mem.containsKey(clsFullName) }

    override fun close() {
        synchronized(mem) { mem.clear(); chars = 0 }
        files.clear()
        dir.deleteRecursively()
    }
}

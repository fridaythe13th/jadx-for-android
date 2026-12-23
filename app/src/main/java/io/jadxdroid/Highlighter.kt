package io.jadxdroid

enum class Lang { JAVA, SMALI, XML, LOG, PLAIN }

/** Token types; the values index CodeView's palette. Default text has no token. */
object T {
    const val KEYWORD = 1
    const val STRING = 2
    const val COMMENT = 3
    const val NUMBER = 4
    const val ANNOTATION = 5
    const val TYPE = 6
    const val METHOD = 7
    const val ERROR = 8
}

class Tokens {
    var start = IntArray(1024); private set
    var end = IntArray(1024); private set
    var type = ByteArray(1024); private set
    var size = 0; private set

    fun add(s: Int, e: Int, t: Int) {
        if (e <= s) return
        if (size == start.size) {
            start = start.copyOf(size * 2)
            end = end.copyOf(size * 2)
            type = type.copyOf(size * 2)
        }
        start[size] = s
        end[size] = e
        type[size++] = t.toByte()
    }

    /** Index of the first token that ends after pos. */
    fun firstAfter(pos: Int): Int {
        var lo = 0
        var hi = size
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            if (end[m] <= pos) lo = m + 1 else hi = m
        }
        return lo
    }
}

object Highlighter {
    /** The text made by LoadLog. */
    private fun log(s: String, t: Tokens) {
        var i = 0
        var level = 0
        var head = T.STRING
        while (i < s.length) {
            val e = s.indexOf('\n', i).let { if (it < 0) s.length else it }
            when {
                s.startsWith("✓", i) -> { head = T.STRING; t.add(i, e, head) }
                s.startsWith("▶", i) -> { head = T.METHOD; t.add(i, e, head) }
                s.startsWith("✗", i) -> { head = T.ERROR; t.add(i, e, head) }
                s.startsWith("  ", i) && !s.startsWith("   ", i) -> t.add(i, e, head)
                s.startsWith("      ", i) -> {
                    // lines without a time continue the previous one
                    if (s.startsWith("      +", i)) level = s.substring(i, minOf(e, i + 24)).let {
                        if ("ERROR" in it) T.ERROR else if ("WARN" in it) T.ANNOTATION else if ("DEBUG" in it) T.COMMENT else 0
                    }
                    if (level != 0) t.add(i, e, level)
                }
                else -> {
                    level = 0
                    s.indexOf(':', i).let { if (it in i until e) t.add(i, it + 1, T.TYPE) }
                }
            }
            i = e + 1
        }
    }

    private val JAVA_KW = ("abstract assert boolean break byte case catch char class const continue default do double else enum extends " +
        "false final finally float for goto if implements import instanceof int interface long native new null package private protected " +
        "public return short static strictfp super switch synchronized this throw throws transient true try var void volatile while " +
        "fun val function let object").split(' ').toHashSet()
    private val SMALI_KW = ("public private protected static final synchronized bridge varargs native abstract strictfp synthetic constructor " +
        "interface enum annotation volatile transient declared-synchronized system runtime build").split(' ').toHashSet()

    fun run(s: String, lang: Lang): Tokens = Tokens().also {
        when (lang) {
            Lang.JAVA -> java(s, it)
            Lang.SMALI -> smali(s, it)
            Lang.XML -> xml(s, it)
            Lang.LOG -> log(s, it)
            Lang.PLAIN -> {}
        }
    }

    private fun lineEnd(s: String, i: Int) = s.indexOf('\n', i).let { if (it < 0) s.length else it }

    private fun quoted(s: String, i: Int): Int {
        val q = s[i]
        var j = i + 1
        while (j < s.length && s[j] != q && s[j] != '\n') j += if (s[j] == '\\') 2 else 1
        return minOf(if (j < s.length && s[j] == q) j + 1 else j, s.length)
    }

    private fun java(s: String, t: Tokens) {
        var i = 0
        val n = s.length
        while (i < n) {
            val c = s[i]
            when {
                c == '/' && s.startsWith("//", i) -> lineEnd(s, i).let { t.add(i, it, T.COMMENT); i = it }
                c == '/' && s.startsWith("/*", i) -> {
                    val e = s.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                    t.add(i, e, T.COMMENT)
                    i = e
                }
                c == '"' || c == '\'' -> quoted(s, i).let { t.add(i, it, T.STRING); i = it }
                c == '@' -> {
                    var e = i + 1
                    while (e < n && (s[e].isJavaIdentifierPart() || s[e] == '.')) e++
                    t.add(i, e, T.ANNOTATION)
                    i = e
                }
                c in '0'..'9' -> {
                    var e = i + 1
                    while (e < n && (s[e].isLetterOrDigit() || s[e] == '.' || s[e] == '_')) e++
                    t.add(i, e, T.NUMBER)
                    i = e
                }
                c.isJavaIdentifierStart() -> {
                    var e = i + 1
                    while (e < n && s[e].isJavaIdentifierPart()) e++
                    when {
                        e - i <= 12 && s.substring(i, e) in JAVA_KW -> t.add(i, e, T.KEYWORD)
                        e < n && s[e] == '(' -> t.add(i, e, T.METHOD)
                        c.isUpperCase() -> t.add(i, e, T.TYPE)
                    }
                    i = e
                }
                else -> i++
            }
        }
    }

    private fun smali(s: String, t: Tokens) {
        var i = 0
        val n = s.length
        while (i < n) {
            val le = lineEnd(s, i)
            var first = true
            while (i < le) {
                val c = s[i]
                if (c == ' ' || c == ',' || c == '{' || c == '}' || c == '(' || c == ')' || c == '\t' || c == '=') { i++; continue }
                if (c == '#') { t.add(i, le, T.COMMENT); i = le; continue }
                if (c == '"' || c == '\'') { quoted(s, i).let { t.add(i, it, T.STRING); i = it }; first = false; continue }
                var e = i
                while (e < le && s[e] !in " ,{}()\t=") e++
                if (e == i) e++
                val w = s.substring(i, minOf(e, i + 40))
                when {
                    c == '.' -> t.add(i, e, T.ANNOTATION)
                    c == ':' -> t.add(i, e, T.TYPE)
                    w in SMALI_KW -> t.add(i, e, T.KEYWORD)
                    first && c.isLowerCase() -> t.add(i, e, T.KEYWORD)
                    (c == 'v' || c == 'p') && w.length in 2..6 && w.drop(1).all { it.isDigit() } -> t.add(i, e, T.NUMBER)
                    c == '-' || c.isDigit() -> t.add(i, e, T.NUMBER)
                    c == 'L' || c == '[' -> {
                        val a = s.indexOf("->", i)
                        if (a in i until e) { t.add(i, a, T.TYPE); t.add(a + 2, e, T.METHOD) } else t.add(i, e, T.TYPE)
                    }
                }
                first = false
                i = e
            }
            i = le + 1
        }
    }

    private fun xml(s: String, t: Tokens) {
        var i = 0
        val n = s.length
        while (i < n) {
            if (s[i] != '<') { i = s.indexOf('<', i).let { if (it < 0) n else it }; continue }
            if (s.startsWith("<!--", i)) {
                val e = s.indexOf("-->", i).let { if (it < 0) n else it + 3 }
                t.add(i, e, T.COMMENT)
                i = e
                continue
            }
            var e = i + 1
            while (e < n && s[e] !in " \n\t>") e++
            if (e < n && s[e] == '>') e++
            t.add(i, e, T.KEYWORD)
            i = e
            if (s[i - 1] == '>') continue
            while (i < n && s[i] != '>') {
                val c = s[i]
                when {
                    c == '"' || c == '\'' -> {
                        val q = s.indexOf(c, i + 1).let { if (it < 0) n else it + 1 }
                        t.add(i, q, T.STRING)
                        i = q
                    }
                    c.isLetter() || c == '_' -> {
                        var a = i + 1
                        while (a < n && s[a] !in " =\n\t>\"") a++
                        t.add(i, a, T.ANNOTATION)
                        i = a
                    }
                    else -> i++
                }
            }
            if (i < n) { t.add(i, i + 1, T.KEYWORD); i++ }
        }
    }
}

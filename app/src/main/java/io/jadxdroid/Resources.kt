package io.jadxdroid

import android.content.pm.PackageManager
import android.os.Build
import jadx.api.ResourceFile
import jadx.api.ResourceType
import jadx.api.ResourcesLoader
import jadx.core.xmlgen.ResContainer
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

private const val HEX_LIMIT = 256 * 1024
private const val TEXT_LIMIT = 8 * 1024 * 1024

fun langOf(name: String): Lang = when (name.substringAfterLast('.').lowercase()) {
    "xml", "html", "htm", "svg" -> Lang.XML
    "java", "kt", "js", "json", "gradle", "css" -> Lang.JAVA
    "smali" -> Lang.SMALI
    else -> Lang.PLAIN
}

fun readResource(rf: ResourceFile, limit: Int): ByteArray =
    ResourcesLoader.decodeStream(rf) { _, input -> Compat.readNBytes(input, limit) }

fun loadResource(rf: ResourceFile): Content = when (rf.type) {
    ResourceType.IMG -> {
        val c = rf.loadContent()
        ImageContent(if (c.dataType == ResContainer.DataType.DECODED_DATA) c.decodedData else readResource(rf, Int.MAX_VALUE))
    }
    ResourceType.MANIFEST, ResourceType.XML, ResourceType.ARSC -> TextContent(rf.loadContent().text.codeStr, Lang.XML)
    else -> {
        val head = readResource(rf, 4096)
        if (head.none { it.toInt() == 0 }) TextContent(String(readResource(rf, TEXT_LIMIT)), langOf(rf.deobfName))
        else TextContent(hexDump(readResource(rf, HEX_LIMIT)), Lang.PLAIN)
    }
}

fun loadContainer(c: ResContainer): Content = when (c.dataType) {
    ResContainer.DataType.TEXT, ResContainer.DataType.RES_TABLE -> TextContent(c.text.codeStr, langOf(c.fileName))
    ResContainer.DataType.DECODED_DATA -> ImageContent(c.decodedData)
    ResContainer.DataType.RES_LINK -> loadResource(c.resLink)
    else -> TextContent("Unsupported resource", Lang.PLAIN)
}

fun hexDump(b: ByteArray): String {
    val sb = StringBuilder(b.size * 5)
    val hex = "0123456789abcdef"
    for (o in b.indices step 16) {
        for (s in 28 downTo 0 step 4) sb.append(hex[(o ushr s) and 15])
        sb.append("  ")
        for (i in o until o + 16) {
            if (i < b.size) sb.append(hex[(b[i].toInt() shr 4) and 15]).append(hex[b[i].toInt() and 15]) else sb.append("  ")
            sb.append(if (i - o == 7) "  " else " ")
        }
        sb.append(' ')
        for (i in o until minOf(o + 16, b.size)) sb.append(b[i].toInt().let { if (it in 32..126) it.toChar() else '.' })
        sb.append('\n')
    }
    if (b.size >= HEX_LIMIT) sb.append("... truncated, only the first ${HEX_LIMIT / 1024} KB are shown\n")
    return sb.toString()
}

fun summary(): String {
    val d = Session.decompiler ?: return ""
    val sb = StringBuilder("Input files:\n")
    Session.files.forEach { sb.append("  ${it.name}  (${it.length() / 1024} KB)\n") }
    Session.files.firstNotNullOfOrNull { App.instance.packageManager.getPackageArchiveInfo(it.path, 0) }?.let { p ->
        sb.append("\nPackage: ${p.packageName}\n")
        sb.append("Version: ${p.versionName} (${if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode})\n")
        p.applicationInfo?.let {
            sb.append("SDK: min ${it.minSdkVersion}, target ${it.targetSdkVersion}\n")
            sb.append("Debuggable: ${it.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0}\n")
        }
    }
    val classes = d.root.getClasses(true)
    sb.append("\nCode:\n")
    sb.append("  Top level classes: ${d.classes.size}\n  All classes: ${classes.size}\n")
    sb.append("  Methods: ${classes.sumOf { it.methods.size }}\n  Fields: ${classes.sumOf { it.fields.size }}\n")
    sb.append("  Code sources:\n")
    classes.filter { it.clsData != null }.groupingBy { it.inputFileName }.eachCount().toSortedMap()
        .entries.take(100).forEach { sb.append("    ${it.key}  (${it.value} classes)\n") }
    val libs = d.resources.filter { it.type == ResourceType.LIB }
    if (libs.isNotEmpty()) {
        sb.append("\nNative libs:\n")
        libs.forEach { sb.append("  ${it.originalName}\n") }
    }
    sb.append("\nResources: ${d.resources.size} files\n")
    sb.append("\nDecompilation so far: ${d.errorsCount} errors, ${d.warnsCount} warnings\n")
    return sb.toString()
}

@Suppress("DEPRECATION")
fun signatureInfo(): String {
    val sb = StringBuilder()
    for (f in Session.files) {
        val pm = App.instance.packageManager
        var sigs = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo?.apkContentsSigners
        } else null
        if (sigs.isNullOrEmpty()) sigs = pm.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNATURES)?.signatures
        sb.append("${f.name}\n")
        if (sigs.isNullOrEmpty()) {
            sb.append("  No signer found (unsigned, invalid signature or not an APK)\n\n")
            continue
        }
        sigs.forEach { s ->
            val raw = s.toByteArray()
            val c = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(raw)) as X509Certificate
            sb.append("  Subject: ${c.subjectX500Principal.name}\n  Issuer: ${c.issuerX500Principal.name}\n")
            sb.append("  Serial: 0x${c.serialNumber.toString(16)}\n  Valid: ${c.notBefore} - ${c.notAfter}\n")
            sb.append("  Algorithm: ${c.sigAlgName}, key ${c.publicKey.algorithm}\n")
            for (a in listOf("MD5", "SHA-1", "SHA-256")) {
                sb.append("  $a: ${MessageDigest.getInstance(a).digest(raw).joinToString(":") { "%02X".format(it) }}\n")
            }
            sb.append('\n')
        }
    }
    return sb.toString()
}

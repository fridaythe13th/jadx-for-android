package io.jadxdroid

import jadx.api.JadxDecompiler
import jadx.api.ResourceFile
import jadx.api.ResourceType
import jadx.core.dex.attributes.AFlag
import jadx.core.dex.nodes.ClassNode
import jadx.core.dex.nodes.ProcessState
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.yield
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.write

enum class Level(val label: String, val icon: Icon) {
    HIGH("high", Icon.HIGH), MEDIUM("medium", Icon.MEDIUM), LOW("low", Icon.LOW), INFO("info", Icon.INFO)
}

/** Static checks on the opened file: manifest, secrets, dangerous code and protections. */
object Scan {
    class Options(val manifest: Boolean, val secrets: Boolean, val code: Boolean, val protections: Boolean, val skipLibs: Boolean)

    class Result(val hits: List<Hit>, val summary: String)

    /** One scan, which can stop when memory runs low and go on later with other options. */
    class State {
        internal var finder: Finder? = null

        /** Knows the classes in work, to offer the user to skip a slow one. */
        val watch = Skip.Watch()
        internal val failed = AtomicInteger()
        internal var manifestDone = false
        internal var packersDone = false
        internal val resources: MutableSet<String> = ConcurrentHashMap.newKeySet()
        internal val classes: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /** Times the user chose to go on after a warning. */
        var resumed = 0

        /** Set when the scan stopped because of the memory. */
        @Volatile
        var low = false
        var classCount = 0

        /** Memory in use at the moment that stopped the scan. The threads free some of it while they end. */
        var usedAtStop = 0L
            private set

        /** False when even the cleaned memory is too full to go on. */
        val canResume get() = usedMemory() < maxMemory() * WARN_AGAIN_AT / 100
        val classesDone get() = classes.size
        val found get() = finder?.levels?.values?.sumOf { it.get() } ?: 0
        internal var checkedAt = 0L

        /** True when the memory is really full, not just full of garbage. */
        internal fun outOfRoom(): Boolean {
            if (low) return true
            val limit = maxMemory() * (if (resumed == 0) WARN_AT else WARN_AGAIN_AT) / 100
            if (usedMemory() < limit) return false
            synchronized(this) {
                if (low) return true
                if (System.nanoTime() - checkedAt < 500_000_000L) return false
                Runtime.getRuntime().gc()
                checkedAt = System.nanoTime()
                val used = usedMemory()
                if (used >= limit) stopAt(used)
                return low
            }
        }

        /** The first thread that finds the memory full counts. */
        @Synchronized
        internal fun stopAt(used: Long) {
            if (low) return
            usedAtStop = used
            low = true
        }
    }

    /** Percent of the memory Android allows the app. After the user chose to go on, the second value counts. */
    private const val WARN_AT = 85
    private const val WARN_AGAIN_AT = 93

    /** Read: someone decompiles for the screen. Write: classes are being unloaded. */
    val lock = ReentrantReadWriteLock()

    /** jadx keeps the classes that others depend on. They are loaded again when needed. */
    private fun unloadClasses(d: JadxDecompiler) = lock.write {
        for (c in d.root.getClasses(false)) if (c.state == ProcessState.PROCESS_COMPLETE && !c.contains(AFlag.DONT_UNLOAD_CLASS)) c.unload()
        Runtime.getRuntime().gc()
    }

    fun maxMemory() = Runtime.getRuntime().maxMemory()
    fun usedMemory() = Runtime.getRuntime().run { totalMemory() - freeMemory() }

    /** The last finished scan of the opened file, so it can be shown again without another run. */
    @Volatile
    var last: Result? = null

    /**
     * needles: lower case texts, one of them must be in the file before the (slow) regex runs; none = always run.
     * unique: report every matched text only once in the whole app.
     */
    internal class Rule(val title: String, val level: Level, val note: String, re: String, val needles: List<String> = emptyList(),
                       val unique: Boolean = false, val check: (MatchResult, String) -> Boolean = { _, _ -> true }) {
        val regex = Regex(re)
    }

    /** Only for LOW and INFO; HIGH and MEDIUM are never cut. */
    private const val MAX_PER_RULE = 1000
    private const val MAX_TEXT = 8 * 1024 * 1024

    private val libs = listOf(
        "android.", "androidx.", "com.android.", "com.google.", "kotlin.", "kotlinx.", "java.", "javax.", "j$.", "okhttp3.", "okio.", "retrofit2.",
        "com.squareup.", "org.apache.", "org.json.", "org.jetbrains.", "org.intellij.", "org.bouncycastle.", "org.reactivestreams.", "org.greenrobot.",
        "org.slf4j.", "org.koin.", "org.conscrypt.", "org.checkerframework.", "io.reactivex.", "io.ktor.", "io.flutter.", "io.grpc.", "io.realm.",
        "rx.", "dagger.", "hilt_aggregated_deps.", "butterknife.", "coil.", "timber.", "com.facebook.", "com.bumptech.", "com.airbnb.", "com.fasterxml.",
        "com.github.", "com.jakewharton.", "com.unity3d.", "com.appsflyer.", "com.adjust.", "com.onesignal.", "com.crashlytics.", "net.sqlcipher.",
    )

    // ---- secrets ----

    private const val KW = "(?:passw(?:or)?d|passphrase|pwd|secret|api_?key|access_?key|access_?token|auth_?token|private_?key|encrypt(?:ion)?_?key|aes_?key|credential)"
    private val KWS = listOf("passw", "passphrase", "pwd", "secret", "apikey", "api_key", "accesskey", "access_key", "accesstoken", "access_token", "authtoken", "auth_token",
        "privatekey", "private_key", "encryptkey", "encrypt_key", "encryptionkey", "encryption_key", "aeskey", "aes_key", "credential")
    private val WORDY = Regex("[A-Za-z_.\\- ]+")

    /** False for names of keys ("auth_token"), references and other texts that are not a value someone wanted to hide. */
    private fun looksReal(v: String): Boolean {
        val l = v.lowercase()
        if (l.toSet().size < 3 || l.startsWith("@") || l.startsWith("?") || l.startsWith("http") || l.startsWith("$") || l.startsWith("%")) return false
        return !(WORDY.matches(v) && (KWS.any { it in l } || "token" in l || "key" in l || l == "null" || l == "true" || l == "false"))
    }

    private val noiseHosts = listOf("schemas.android.com", "schemas.microsoft.com", "www.w3.org", "ns.adobe.com", "xmlpull.org", "www.xmlpull.org", "apache.org", "www.apache.org",
        "xml.org", "java.sun.com", "developer.android.com", "developers.google.com", "goo.gl", "g.co", "github.com", "youtrack.jetbrains.com", "issuetracker.google.com",
        "example.com", "www.example.com", "play.google.com", "localhost", "json-schema.org", "opensource.org")

    private fun usefulUrl(m: MatchResult) = m.value.substringAfter("://").substringBefore('/').substringBefore(':').lowercase() !in noiseHosts

    private fun usefulIp(m: MatchResult): Boolean {
        val p = m.value.split('.').map { it.toInt() }
        // short ones such as 1.2.3.4 are version numbers most of the time
        return p.all { it <= 255 } && p[0] != 0 && p[0] != 127 && p[0] != 255 && p.any { it > 9 } && p[0] < 224
    }

    private val secretRules = listOf(
        Rule("Private key", Level.HIGH, "Khóa bí mật nằm ngay trong app, ai giải nén APK cũng lấy được.",
            "-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY", listOf("private key")),
        Rule("AWS access key", Level.HIGH, "Tìm thêm secret key đi kèm ở gần đó. Có cả hai là gọi được API của AWS.", "\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b", listOf("akia", "asia")),
        Rule("Google OAuth client secret", Level.HIGH, "Client secret không được để trong app.", "\\bGOCSPX-[\\w-]{20,}", listOf("gocspx-")),
        Rule("Slack token or webhook", Level.HIGH, "Dùng được để đọc hoặc gửi tin vào Slack.", "\\bxox[abprs]-[0-9A-Za-z-]{10,}|https://hooks\\.slack\\.com/services/[\\w/]+", listOf("xox", "hooks.slack.com")),
        Rule("GitHub token", Level.HIGH, "Dùng được để truy cập repo.", "\\b(?:gh[opsur]_[A-Za-z0-9]{36}|github_pat_\\w{30,})", listOf("ghp_", "gho_", "ghs_", "ghu_", "ghr_", "github_pat_")),
        Rule("Stripe secret key", Level.HIGH, "Khóa thanh toán thật, chỉ được để trên server.", "\\b[rs]k_live_[0-9A-Za-z]{16,}", listOf("k_live_")),
        Rule("SendGrid key", Level.HIGH, "Dùng được để gửi email.", "\\bSG\\.[\\w-]{16,32}\\.[\\w-]{30,}", listOf("sg.")),
        Rule("Telegram bot token", Level.HIGH, "Điều khiển được bot.", "\\b\\d{8,10}:AA[\\w-]{33}(?![\\w-])", listOf(":aa")),
        Rule("AI service key", Level.HIGH, "Khóa kiểu sk-…, dùng được để gọi API tính tiền.", "\\bsk-[A-Za-z0-9][\\w-]{31,}", listOf("sk-")),
        Rule("Password in a URL", Level.HIGH, "URL chứa sẵn user và mật khẩu.", "\\b[a-z][a-z0-9+]{2,9}://[^/\\s:@\"'<>]+:[^/\\s:@\"'<>]+@[\\w.-]+", listOf("://")),
        Rule("Google API key", Level.MEDIUM, "Thường phải có trong app, nhưng cần thử xem key có bị giới hạn theo package/SHA-1 không.", "\\bAIza[0-9A-Za-z_-]{35}", listOf("aiza"), unique = true),
        Rule("JWT", Level.MEDIUM, "Giải mã phần giữa để xem quyền và hạn dùng.", "\\beyJ[\\w-]{8,}\\.eyJ[\\w-]{8,}\\.[\\w-]*", listOf("eyj"), unique = true),
        Rule("Firebase database", Level.MEDIUM, "Thử mở URL kèm /.json xem có đọc được mà không cần đăng nhập không (chỉ khi được phép test).",
            "https://[\\w.-]+\\.(?:firebaseio\\.com|firebasedatabase\\.app)", listOf("firebaseio.com", "firebasedatabase.app"), unique = true),
        Rule("Cloud storage bucket", Level.LOW, "Xem bucket có cho đọc hoặc ghi công khai không (chỉ khi được phép test).",
            "\\b[\\w.-]+\\.(?:s3[\\w.-]*\\.amazonaws\\.com|appspot\\.com|firebasestorage\\.app|blob\\.core\\.windows\\.net)", listOf("amazonaws.com", "appspot.com", "firebasestorage.app", "blob.core.windows.net"), unique = true),
        Rule("IP address", Level.LOW, "Có thể là server nội bộ hoặc server test. Cũng có thể chỉ là số phiên bản.", "(?<![\\w.])(?:\\d{1,3}\\.){3}\\d{1,3}(?![\\w.])", unique = true) { m, _ -> usefulIp(m) },
        Rule("HTTP URL", Level.LOW, "Không mã hóa, dữ liệu gửi qua đây bị nghe lén hoặc sửa được.", "\\bhttp://[\\w.-]+(?::\\d+)?[^\\s\"'<>\\\\)]*", listOf("http://"), unique = true) { m, _ -> usefulUrl(m) },
        Rule("Server URL", Level.INFO, "Địa chỉ app có thể gọi tới.", "\\bhttps://[\\w.-]+\\.[a-z]{2,}(?::\\d+)?[^\\s\"'<>\\\\)]*", listOf("https://"), unique = true) { m, _ -> usefulUrl(m) },
    )

    private const val HARDCODED = "Giá trị viết cứng, có thể báo nhầm. Xem nó được dùng ở đâu."
    private val codeSecretRules = listOf(
        Rule("Key built from a fixed text", Level.HIGH, "Khóa mã hóa viết cứng trong code, ai đọc code cũng giải mã được dữ liệu.",
            "new (?:SecretKeySpec|DESKeySpec|DESedeKeySpec|PBEKeySpec)\\(\\s*\"[^\"\\n]+\"", listOf("keyspec")),
        Rule("Fixed text mixed into a hash", Level.HIGH, "Thường là khóa ký request hoặc salt. Biết chuỗi này là tự tính được chữ ký.",
            "\\.update\\(\\s*\"[^\"\\n]{4,}\"\\.getBytes\\(", listOf(".update(")),
        Rule("Hardcoded credential", Level.MEDIUM, HARDCODED, "(?i)\\b\\w*$KW\\w*\\s*=\\s*\"([^\"\\\\\\s]{4,})\"", KWS) { m, _ -> looksReal(m.groupValues[1]) },
        Rule("Hardcoded credential", Level.MEDIUM, "So sánh mật khẩu hoặc PIN với giá trị có sẵn trong code: đọc code là biết đáp án.",
            "(?i)\"[^\"\\n]{3,}\"\\.equals(?:IgnoreCase)?\\([^;\\n]*(?:$KW|\\bpin\\b)|\\b\\w*(?:$KW|\\bpin)\\w*(?:\\(\\))?\\.equals(?:IgnoreCase)?\\(\"[^\"\\n]{3,}\"", listOf("equals")),
    )
    private val xmlSecretRules = listOf(
        Rule("Hardcoded credential", Level.MEDIUM, HARDCODED, "(?i)name=\"[\\w.]*$KW[\\w.]*\"[^>\\n]*>([^<\\s]{6,})<", KWS, unique = true) { m, _ -> looksReal(m.groupValues[1]) },
    )
    private val textSecretRules = listOf(
        Rule("Hardcoded credential", Level.MEDIUM, HARDCODED, "(?i)[\\w.-]{0,40}$KW[\\w.-]{0,40}[\"']?\\s*[:=]\\s*[\"']?([^\\s\"',;<>{}()\\[\\]]{6,})", KWS, unique = true) { m, _ -> looksReal(m.groupValues[1]) },
    )

    // ---- dangerous code ----

    private const val GAP = "(?:\\s|//[^\\n]*)*"

    private val codeRules = listOf(
        Rule("Accepts any TLS certificate", Level.HIGH, "checkServerTrusted để trống: chứng chỉ giả cũng được chấp nhận, nghe lén được HTTPS.", "\\bcheckServerTrusted\\([^{;]*\\{$GAP\\}", listOf("checkservertrusted")),
        Rule("Accepts any TLS host name", Level.HIGH, "Không kiểm tra tên miền trong chứng chỉ, nghe lén được HTTPS.",
            "\\bverify\\(String[^{;]*SSLSession[^{;]*\\{${GAP}return true;|ALLOW_ALL_HOSTNAME_VERIFIER|new (?:AllowAll|Noop)HostnameVerifier", listOf("sslsession", "allow_all_hostname", "hostnameverifier")),
        Rule("WebView ignores TLS errors", Level.HIGH, "Gặp chứng chỉ lỗi vẫn tải tiếp.", "\\bonReceivedSslError\\([^{;]*\\{[^}]*\\.proceed\\(\\)", listOf("onreceivedsslerror")),
        Rule("WebView JavaScript bridge", Level.HIGH, "Trang web gọi được method Java có @JavascriptInterface. Xem trang nào được tải và các method đó làm gì.", "\\.addJavascriptInterface\\(", listOf("addjavascriptinterface")),
        Rule("WebView loads a URL from outside", Level.HIGH, "URL lấy từ Intent hoặc deep link: app khác có thể bắt WebView mở trang tùy ý.",
            "\\.loadUrl\\([^;\\n]*(?:getStringExtra|getDataString|getQueryParameter|getData\\(\\))", listOf("loadurl")),
        Rule("WebView file access from file URLs", Level.HIGH, "Trang file:// đọc được file khác của app.", "\\.setAllow(?:Universal|File)AccessFromFileURLs\\(true\\)", listOf("fromfileurls")),
        Rule("WebView runs JavaScript", Level.MEDIUM, "Chỉ nguy hiểm khi trang được tải do người khác kiểm soát (XSS, HTTP, URL từ ngoài).", "\\.setJavaScriptEnabled\\(true\\)", listOf("setjavascriptenabled")),
        Rule("WebView debugging on", Level.MEDIUM, "Cắm USB là soi và chạy lệnh được trong WebView bằng chrome://inspect.", "\\bsetWebContentsDebuggingEnabled\\(true\\)", listOf("setwebcontentsdebuggingenabled")),
        Rule("WebView file access", Level.LOW, "Cho phép mở file://. Xem có URL nào lấy từ ngoài không.", "\\.setAllowFileAccess\\(true\\)", listOf("setallowfileaccess")),
        Rule("Loads code at run time", Level.HIGH, "Nạp dex từ file. Nếu file nằm ở chỗ app khác ghi được thì bị chạy code lạ. Cũng là dấu hiệu của packer.",
            "\\bnew (?:Dex|Path|InMemoryDex|DelegateLast)ClassLoader\\(", listOf("classloader(")),
        Rule("Weak cipher", Level.MEDIUM, "Thuật toán cũ, phá được.", "\\bCipher\\.getInstance\\(\"(?i:DES|DESede|RC2|RC4|ARCFOUR|Blowfish)\\b", listOf("cipher.getinstance")),
        Rule("ECB mode", Level.MEDIUM, "Khối giống nhau cho ra bản mã giống nhau. Chỉ ghi \"AES\" thì mặc định cũng là ECB.", "\\bCipher\\.getInstance\\(\"(?!RSA)[^\"/]+(?:/ECB[^\"]*)?\"", listOf("cipher.getinstance")),
        Rule("Fixed IV", Level.MEDIUM, "IV cố định làm lộ các bản tin giống nhau.", "\\bnew (?:IvParameterSpec\\(|GCMParameterSpec\\(\\d+, )\\s*(?:\"[^\"\\n]*\"|new byte\\[)", listOf("parameterspec")),
        Rule("Weak hash", Level.LOW, "MD5/SHA-1 không dùng được cho mật khẩu hay chữ ký. Dùng để kiểm tra file thì không sao.", "\\bMessageDigest\\.getInstance\\(\"(?i:MD[245]|SHA-?1|SHA)\"", listOf("messagedigest")),
        Rule("Predictable random", Level.LOW, "Đoán được. Chỉ đáng lo khi dùng để tạo khóa, token, OTP.", "\\bnew Random\\(|\\bMath\\.random\\(", listOf("new random(", "math.random(")),
        Rule("SQL built from pieces", Level.MEDIUM, "Nếu phần được ghép vào lấy từ người dùng hoặc app khác thì bị SQL injection.",
            "\\.(?:rawQuery|execSQL)\\((?:[^;\\n]*\"\\s*\\+|[^;\\n\"]*\\+\\s*\")", listOf("rawquery(", "execsql(")),
        Rule("Runs a system command", Level.MEDIUM, "Xem lệnh có ghép dữ liệu từ ngoài vào không.", "\\bRuntime\\.getRuntime\\(\\)\\.exec\\(|\\bnew ProcessBuilder\\(", listOf(".exec(", "processbuilder(")),
        Rule("Starts an Intent received from outside", Level.HIGH, "App khác gửi Intent vào để mở màn hình không exported (intent redirection).",
            "\\bstart(?:Activity|Service|ActivityForResult)\\([^;\\n]*getParcelableExtra", listOf("getparcelableextra")),
        Rule("Mutable PendingIntent", Level.MEDIUM, "Không có FLAG_IMMUTABLE: app nhận được có thể sửa Intent bên trong, nhất là khi Intent không chỉ rõ đích.",
            "\\bPendingIntent\\.get(?:Activity|Activities|Service|ForegroundService|Broadcast)\\(", listOf("pendingintent.get")) { m, s -> mutableFlags(s, m.range.last + 1) },
        Rule("World readable or writable file", Level.MEDIUM, "App khác đọc hoặc ghi được file này.",
            "\\bMODE_WORLD_(?:READABLE|WRITEABLE)|\\b(?:getSharedPreferences|openFileOutput)\\([^;\\n,]*,\\s*[123]\\)", listOf("mode_world_", "getsharedpreferences(", "openfileoutput(")),
        Rule("External storage", Level.LOW, "File ở bộ nhớ chung có thể bị app khác đọc hoặc sửa.", "\\bgetExternalStorage(?:Directory|PublicDirectory)\\(", listOf("getexternalstorage")),
        Rule("Sensitive data in the log", Level.MEDIUM, "Đọc được bằng adb logcat.", "\\bLog\\.(?:[vdiwe]|wtf)\\([^;\\n]*(?i:passw|passphrase|token|secret|credential|\\bpin\\b)", listOf("log.")),
    )

    /** The text after "PendingIntent.getX(": true when the flags are known and have no FLAG_IMMUTABLE. */
    private fun mutableFlags(s: String, from: Int): Boolean {
        val args = ArrayList<String>()
        var depth = 0
        var a = from
        var i = from
        var quoted = false
        while (i < s.length && i < from + 2000) {
            val c = s[i]
            if (quoted) {
                if (c == '\\') i++ else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '(', '{', '[' -> depth++
                ',' -> if (depth == 0) { args += s.substring(a, i); a = i + 1 }
                ')', '}', ']' -> if (--depth < 0) { args += s.substring(a, i); break }
            }
            i++
        }
        val f = args.getOrNull(3) ?: return false
        val numbers = Regex("\\b\\d+\\b").findAll(f).mapNotNull { it.value.toLongOrNull() }.toList()
        return "IMMUTABLE" !in f && numbers.none { it and 0x04000000L != 0L } && (numbers.isNotEmpty() || "FLAG_" in f)
    }

    // ---- protections ----

    private val protectionRules = listOf(
        Rule("Root check", Level.INFO, "Chỗ này dò máy đã root. Hook method chứa nó cho trả về false để qua.",
            "(?i)\"[^\"\\n]*(?:/su\\b|superuser|magisk|supersu|busybox|test-keys|kingroot)[^\"\\n]*\"|\"ro\\.(?:debuggable|secure)\"|\\b(?:is|check|detect)\\w{0,12}Root(?:ed)?\\w*\\(",
            listOf("/su", "superuser", "magisk", "supersu", "busybox", "test-keys", "kingroot", "ro.debuggable", "ro.secure", "root")),
        Rule("Debugger check", Level.INFO, "Chống debug.", "\\bisDebuggerConnected\\(|\\bwaitingForDebugger\\(|TracerPid|[fF]lags\\s*&\\s*2\\)", listOf("isdebuggerconnected", "waitingfordebugger", "tracerpid", "flags")),
        Rule("Frida or Xposed check", Level.INFO, "Dò công cụ hook. Có thể phải đổi tên hoặc đổi cổng frida-server.",
            "(?i)\"[^\"\\n]*(?:frida|gum-js-loop|gmain|linjector|xposed|substrate|edxp|lsposed)[^\"\\n]*\"|\\b27042\\b|/proc/(?:self|\\d+)/maps",
            listOf("frida", "gum-js-loop", "gmain", "linjector", "xposed", "substrate", "edxp", "27042", "/maps")),
        Rule("Emulator check", Level.INFO, "Dò máy ảo.", "(?i)\"[^\"\\n]*(?:goldfish|ranchu|genymotion|google_sdk|sdk_gphone|vbox86|ro\\.kernel\\.qemu|bluestacks)[^\"\\n]*\"",
            listOf("goldfish", "ranchu", "genymotion", "google_sdk", "sdk_gphone", "vbox86", "ro.kernel.qemu", "bluestacks")),
        Rule("SSL pinning", Level.INFO, "Muốn bắt HTTPS qua proxy thì phải gỡ chỗ này trước.", "\\bCertificatePinner\\b|\"sha(?:256|1)/[A-Za-z0-9+/=]{20,}|\\bTrustKit\\b|\\bPinningTrustManager", listOf("certificatepinner", "\"sha256/", "\"sha1/", "trustkit", "pinningtrustmanager")),
        Rule("Signature or installer check", Level.INFO, "App tự kiểm tra chữ ký hoặc nơi cài: sửa rồi ký lại APK sẽ bị phát hiện.",
            "\\bGET_SIGN(?:ATURES|ING_CERTIFICATES)|\\bgetPackageInfo\\([^;\\n]*,\\s*(?:64|134217728)\\)|\\bgetInstallerPackageName\\(|\\bgetInstallSourceInfo\\(", listOf("get_sign", "getpackageinfo(", "getinstallerpackagename", "getinstallsourceinfo")),
        Rule("Play Integrity or SafetyNet", Level.INFO, "Nhờ Google xác nhận máy và app, thường được kiểm tra trên server.", "\\bIntegrityManager\\w*|\\bSafetyNet\\w*", listOf("integritymanager", "safetynet")),
        Rule("Screenshot blocked", Level.INFO, "FLAG_SECURE: không chụp hoặc quay được màn hình này.", "\\b(?:set|add)Flags\\(8192\\b|\\bFLAG_SECURE\\b", listOf("flags(8192", "flag_secure")),
    )
    private val pinConfig = Rule("SSL pinning", Level.INFO, "Pinning khai báo trong network security config.", "<pin-set\\b", listOf("<pin-set"))

    /** Class name prefix or native library name → product. */
    private val packerClasses = listOf(
        "com.stub.StubApp" to "Qihoo 360 Jiagu (packer)", "com.qihoo.util." to "Qihoo 360 Jiagu (packer)", "com.secneo." to "Bangcle/SecNeo (packer)", "com.SecShell." to "Bangcle/SecNeo (packer)",
        "com.tencent.StubShell." to "Tencent Legu (packer)", "com.baidu.protect." to "Baidu (packer)", "com.netease.nis.wrapper." to "NetEase (packer)",
        "com.guardsquare." to "DexGuard", "com.pairip." to "Google PairIP", "com.aheaditec.talsec" to "Talsec freeRASP", "com.scottyab.rootbeer." to "RootBeer (root check)",
        "com.datatheorem.android.trustkit." to "TrustKit (SSL pinning)", "com.appsealing." to "AppSealing",
    )
    private val packerLibs = listOf(
        "libjiagu" to "Qihoo 360 Jiagu (packer)", "libdexhelper" to "Bangcle/SecNeo (packer)", "libsecshell" to "Bangcle/SecNeo (packer)", "libshella" to "Tencent Legu (packer)", "libshellx" to "Tencent Legu (packer)",
        "liblegudb" to "Tencent Legu (packer)", "libexecmain" to "Ijiami (packer)", "libbaiduprotect" to "Baidu (packer)", "libnesec" to "NetEase (packer)", "libchaosvmp" to "Nagain (packer)",
        "libapkprotect" to "APKProtect (packer)", "libcovault" to "AppSealing", "libpairipcore" to "Google PairIP", "libtoolchecker" to "RootBeer (root check)", "libdexprotector" to "DexProtector",
    )

    // ---- running ----

    internal class Finder(val onHit: (Hit) -> Unit) {
        val levels = Level.entries.associateWith { AtomicInteger() }
        val seen = ConcurrentHashMap.newKeySet<String>()
        val perRule = ConcurrentHashMap<String, AtomicInteger>()
        val hits = ArrayList<Hit>()

        /** Everything is counted, but a noisy rule stops filling the list. */
        fun add(rule: String, level: Level, make: () -> Hit) {
            levels.getValue(level).incrementAndGet()
            if (level >= Level.LOW && perRule.computeIfAbsent(rule) { AtomicInteger() }.incrementAndGet() > MAX_PER_RULE) return
            val h = make()
            synchronized(hits) { hits += h }
            onHit(h)
        }

        fun text(s: String, rules: List<Rule>, make: (Rule, Int, String) -> Hit) {
            val low = s.lowercase()
            for (r in rules) {
                if (r.needles.isNotEmpty() && r.needles.none { it in low }) continue
                var m = r.regex.find(s)
                while (m != null) {
                    val pos = m.range.first
                    val a = s.lastIndexOf('\n', pos) + 1
                    val e = s.indexOf('\n', pos).let { if (it < 0) s.length else it }
                    var next = m.range.last + 1
                    if (!s.startsWith("import ", a) && r.check(m, s) && (!r.unique || seen.add(r.title + "\n" + m.value))) {
                        val line = s.substring(maxOf(a, pos - 120), minOf(e, pos + 200)).trim()
                        add(r.title, r.level) { make(r, pos, line) }
                        if (!r.unique) next = maxOf(next, e) // one report per line
                    }
                    m = if (next < s.length) r.regex.find(s, next) else null
                }
            }
        }
    }

    /** onHit and onProgress are called from worker threads. */
    suspend fun run(o: Options, st: State, onHit: (Hit) -> Unit, onProgress: (String) -> Unit): Result {
        st.watch.begin()
        try {
            return scan(o, st, onHit, onProgress)
        } finally {
            // the threads are done: make jadx start again from zero if one of the skipped classes is opened later
            val half = st.watch.end()
            if (half.isNotEmpty()) lock.write {
                for (c in half) {
                    c.unload()
                    c.add(AFlag.CLASS_DEEP_RELOAD)
                }
            }
        }
    }

    private suspend fun scan(o: Options, st: State, onHit: (Hit) -> Unit, onProgress: (String) -> Unit): Result = coroutineScope {
        val d = Session.decompiler ?: return@coroutineScope Result(emptyList(), "")
        val f = st.finder ?: Finder(onHit).also { st.finder = it }
        val failed = st.failed
        st.low = false
        if (st.outOfRoom()) { // left over from an earlier scan or search: clean before asking the user anything
            unloadClasses(d)
            st.low = false
        }
        val manifests = d.resources.filter { it.type == ResourceType.MANIFEST }.mapNotNull { r ->
            try {
                (loadResource(r) as? TextContent)?.let { r to it.text }
            } catch (e: Throwable) {
                LogProvider.add("ERROR scan: can't read ${r.deobfName}: $e")
                failed.incrementAndGet()
                null
            }
        }
        val app = manifests.firstNotNullOfOrNull { (_, s) -> Xml.parse(s).firstOrNull()?.attrs?.get("package") }
        val isLib = { name: String -> o.skipLibs && libs.any { name.startsWith(it) } && (app == null || !name.startsWith("$app.")) }

        if (o.manifest && !st.manifestDone) {
            st.manifestDone = true
            onProgress("Checking the manifest…")
            for ((r, s) in manifests) manifest(r, s, f, isLib)
        }
        if (o.manifest || o.secrets || o.protections) for (r in d.resources) {
            yield()
            if (st.outOfRoom()) break
            if (!st.resources.add(r.originalName)) continue
            onProgress("Checking ${r.deobfName}")
            try {
                resource(r, o, f)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (e is OutOfMemoryError) st.stopAt(maxMemory())
                LogProvider.add("ERROR scan in ${r.deobfName}: $e")
                failed.incrementAndGet()
            }
        }
        if (o.protections && !st.packersDone && !st.low) {
            st.packersDone = true
            packers(d, f)
        }

        val rules = (if (o.secrets) codeSecretRules + secretRules else emptyList()) + (if (o.code) codeRules else emptyList()) + (if (o.protections) protectionRules else emptyList())
        if (rules.isNotEmpty()) {
            val all = d.classes.filter { it.name != "R" && !isLib(it.fullName) }
            val list = all.filter { it.rawName !in st.classes }
            st.classCount = st.classesDone + list.size
            val next = AtomicInteger()
            val cache = d.args.codeCache
            (1..if (st.resumed == 0) d.args.threadsCount else 1).map { // one thread needs the least memory
                async {
                    while (true) {
                        yield() // lets a preview load while the scan runs, and stops a cancelled scan
                        if (st.outOfRoom()) break
                        val c = list.getOrNull(next.getAndIncrement()) ?: break
                        try {
                            val code = cache.getCode(c.rawName) ?: st.watch.run { c.code }
                            f.text(code, rules) { r, pos, line -> Hit("${r.title}  ·  ${c.fullName}", line, r.level.icon, pos = pos, cls = c, rank = r.level.ordinal + 1, note = r.note) }
                        } catch (_: Skip.Skipped) {
                            // already in the log
                        } catch (e: Throwable) {
                            LogProvider.add("ERROR scan: can't check ${c.fullName}: $e")
                            failed.incrementAndGet()
                            if (e is OutOfMemoryError) st.stopAt(maxMemory())
                        }
                        st.classes += c.rawName
                        val n = st.classesDone
                        if (n % 10 == 0) onProgress("Checking code: $n / ${st.classCount} classes")
                    }
                }
            }.awaitAll()
        }
        if (st.low) {
            unloadClasses(d)
        }
        val s = StringBuilder(if (f.hits.isEmpty()) "Nothing found" else f.levels.entries.filter { it.value.get() > 0 }.joinToString("  ·  ") { "${it.value.get()} ${it.key.label}" })
        f.perRule.entries.filter { it.value.get() > MAX_PER_RULE }.sortedBy { it.key }.forEach { s.append("\n${it.key}: showing $MAX_PER_RULE / ${it.value.get()}") }
        if (st.watch.skipped.isNotEmpty()) s.append("  ·  ${st.watch.skipped.size} slow classes skipped, see Log")
        if (failed.get() > 0) s.append("  ·  ${failed.get()} files could not be checked, see Log")
        Result(f.hits, s.toString())
    }

    private fun packers(d: JadxDecompiler, f: Finder) {
        val note = "Nhận ra qua tên class hoặc thư viện. Nếu là packer thì code thật được giải mã lúc chạy, phải dump dex từ bộ nhớ."
        val found = HashSet<String>()
        for (c: ClassNode in d.root.getClasses(false)) {
            val name = c.rawName
            val p = packerClasses.firstOrNull { name.startsWith(it.first) }?.second ?: continue
            if (found.add(p)) f.add("Protection", Level.INFO) { Hit("Protection: $p", name, Icon.INFO, node = d.getJavaNodeByRef(c), rank = 4, note = note) }
        }
        for (r in d.resources) {
            val name = r.originalName.substringAfterLast('/').lowercase()
            val p = packerLibs.firstOrNull { name.startsWith(it.first) }?.second ?: continue
            if (found.add(p)) f.add("Protection", Level.INFO) { Hit("Protection: $p", r.originalName, Icon.INFO, tab = Search.resTab(r), rank = 4, note = note) }
        }
    }

    private fun resource(r: ResourceFile, o: Options, f: Finder) {
        val name = r.deobfName
        fun check(where: String, s: String, rules: List<Rule>, tab: () -> Tab) {
            if (s.length <= MAX_TEXT) f.text(s, rules) { x, pos, line -> Hit("${x.title}  ·  $where", line, x.level.icon, pos = pos, tab = tab, rank = x.level.ordinal + 1, note = x.note) }
        }
        when (r.type) {
            ResourceType.CODE, ResourceType.IMG, ResourceType.LIB, ResourceType.FONT, ResourceType.SOUNDS, ResourceType.VIDEOS, ResourceType.ARCHIVE, ResourceType.APK -> {}
            // translations only repeat the texts of the default language
            ResourceType.ARSC -> if (o.secrets) r.loadContent().subFiles.forEach { sub ->
                if ("/values-" in sub.fileName || sub.fileName.endsWith("/public.xml")) return@forEach
                val c = loadContainer(sub) as? TextContent ?: return@forEach
                check(sub.fileName, c.text, xmlSecretRules + secretRules) { Tab("arsc:" + sub.fileName, sub.fileName.substringAfterLast('/')) { loadContainer(sub) } }
            }
            ResourceType.XML, ResourceType.MANIFEST -> {
                // layouts, drawables and the like are many and hold no settings
                if (r.type == ResourceType.XML && "res/" in name && "/xml" !in name && "/raw" !in name) return
                val s = (loadResource(r) as? TextContent)?.text ?: return
                if (o.secrets) check(name, s, xmlSecretRules + secretRules, Search.resTab(r))
                if (o.protections) check(name, s, listOf(pinConfig), Search.resTab(r))
                if (o.manifest && r.type == ResourceType.XML) xmlConfig(r, s, f)
            }
            else -> {
                if (!o.secrets || name.startsWith("META-INF/") || readResource(r, 4096).any { it.toInt() == 0 }) return
                check(name, (loadResource(r) as? TextContent)?.text ?: return, textSecretRules + secretRules, Search.resTab(r))
            }
        }
    }

    // ---- manifest and its XML files ----

    private fun report(f: Finder, r: ResourceFile, s: String, tag: Xml, attr: String?, title: String, level: Level, line: String, note: String) {
        // points at the attribute, or at the name of the tag
        val at = attr?.let { a -> s.indexOf("$a=\"", tag.start).takeIf { it in tag.start until tag.end }?.let { if (a == "android:name") it + a.length + 2 else it + a.indexOf(':') + 1 } } ?: (tag.start + 1)
        f.add(title, level) { Hit(title, line, level.icon, pos = at, tab = Search.resTab(r), rank = level.ordinal + 1, note = note) }
    }

    private fun manifest(r: ResourceFile, s: String, f: Finder, isLib: (String) -> Boolean) {
        val tags = Xml.parse(s)
        val root = tags.firstOrNull { it.name == "manifest" } ?: return
        if ("split" in root.attrs) return // part of a bundle, the settings are in the base APK
        val pkg = root.attrs["package"] ?: ""
        val target = tags.firstOrNull { it.name == "uses-sdk" }?.attrs?.get("android:targetSdkVersion")?.toIntOrNull()
        fun hit(t: Xml, attr: String?, title: String, level: Level, line: String, note: String) = report(f, r, s, t, attr, title, level, line, note)

        val app = tags.firstOrNull { it.name == "application" }
        if (app != null) {
            if (app.attrs["android:debuggable"] == "true")
                hit(app, "android:debuggable", "App is debuggable", Level.HIGH, "android:debuggable=\"true\"", "Cắm USB là gắn debugger và vào được dữ liệu của app bằng run-as, không cần root.")
            val backup = app.attrs["android:allowBackup"]
            if (backup != "false") {
                val old = target == null || target < 31
                hit(app, "android:allowBackup", "Backup allowed", if (old && backup != null) Level.MEDIUM else Level.LOW, if (backup == null) "android:allowBackup is not set, the default is true" else "android:allowBackup=\"$backup\"",
                    if (old) "Lấy được dữ liệu của app bằng adb backup." else "Target từ 31 trở lên thì adb backup không lấy được dữ liệu nữa, nhưng vẫn được sao lưu lên cloud.")
            }
            val clear = app.attrs["android:usesCleartextTraffic"]
            if (clear == "true" || clear == null && target != null && target < 28 && "android:networkSecurityConfig" !in app.attrs)
                hit(app, "android:usesCleartextTraffic", "HTTP allowed", if (clear != null) Level.MEDIUM else Level.LOW, if (clear == null) "android:usesCleartextTraffic is not set, target $target allows HTTP by default" else "android:usesCleartextTraffic=\"true\"",
                    "App được gửi dữ liệu không mã hóa.")
        }
        if (target != null && target < 24) tags.first { it.name == "uses-sdk" }.let {
            hit(it, "android:targetSdkVersion", "Trusts user certificates", Level.LOW, "android:targetSdkVersion=\"$target\"", "Target dưới 24 tin chứng chỉ người dùng tự cài: bắt HTTPS bằng Burp chỉ cần cài CA vào máy.")
        }
        for (p in tags) if (p.name == "permission") {
            val l = p.attrs["android:protectionLevel"]
            if ((l ?: "normal") in setOf("normal", "dangerous", "0", "1", "0x0", "0x1") && !isLib(p.attrs["android:name"] ?: ""))
                hit(p, "android:name", "Weak custom permission", Level.LOW, "${p.attrs["android:name"]}  (${l ?: "normal"})", "App nào cũng xin được quyền này. Component được nó bảo vệ coi như vẫn mở. Nên dùng signature.")
        }
        for (c in tags) {
            if (c.name !in setOf("activity", "activity-alias", "service", "receiver", "provider")) continue
            val name = (c.attrs["android:name"] ?: continue).let { if (it.startsWith(".")) pkg + it else if ('.' !in it) "$pkg.$it" else it }
            if (isLib(name)) continue
            val filters = tags.filter { it.name == "intent-filter" && it.parent === c }
            val exported = c.attrs["android:exported"]
            val open = if (exported == null) filters.isNotEmpty() else exported == "true" || exported.startsWith("@")
            fun inside(filter: Xml, tag: String) = tags.filter { it.name == tag && it.parent === filter }
            fun names(filter: Xml, tag: String) = inside(filter, tag).mapNotNull { it.attrs["android:name"] }
            val launcherOnly = filters.size == 1 && "android.intent.action.MAIN" in names(filters[0], "action") && "android.intent.category.LAUNCHER" in names(filters[0], "category")
            val lock = c.attrs["android:permission"] ?: app?.attrs?.get("android:permission")
            val locked = lock != null || c.name == "provider" && "android:readPermission" in c.attrs && "android:writePermission" in c.attrs
            if (open && !locked && !launcherOnly) {
                val actions = filters.flatMap { names(it, "action") }.distinct().joinToString(", ")
                hit(c, "android:name", "Exported ${c.name}", if (c.name == "provider") Level.HIGH else Level.MEDIUM, name + if (actions.isEmpty()) "" else "  ($actions)", when (c.name) {
                    "provider" -> "App khác đọc hoặc ghi được qua content://${c.attrs["android:authorities"] ?: ""}. Thử query, SQL injection và path traversal."
                    "service" -> "App khác gọi được service này. Xem onStartCommand, onBind làm gì với Intent."
                    "receiver" -> "App khác gửi broadcast giả vào được. Xem onReceive tin dữ liệu nào."
                    else -> "App khác mở được màn hình này. Xem có vượt qua đăng nhập không, và nó đọc gì từ Intent."
                })
            }
            if (c.name == "provider" && !open && c.attrs["android:grantUriPermissions"] == "true")
                hit(c, "android:grantUriPermissions", "Provider can share its files", Level.LOW, name, "Không exported nhưng app có thể cấp quyền tạm cho app khác. Xem chỗ nào trả Uri ra ngoài.")
            if (open) for (x in filters) {
                if ("android.intent.action.VIEW" !in names(x, "action")) continue
                val data = inside(x, "data")
                val schemes = data.mapNotNull { it.attrs["android:scheme"] }.distinct()
                if (schemes.isEmpty()) continue
                val host = data.firstNotNullOfOrNull { it.attrs["android:host"] } ?: "*"
                val path = data.firstNotNullOfOrNull { it.attrs["android:path"] ?: it.attrs["android:pathPrefix"] ?: it.attrs["android:pathPattern"] } ?: ""
                val verified = x.attrs["android:autoVerify"] == "true"
                val own = schemes.any { it != "http" && it != "https" }
                hit(data.first { "android:scheme" in it.attrs }, "android:scheme", "Deep link", if (own || !verified) Level.MEDIUM else Level.LOW, "${schemes.joinToString("|")}://$host$path  →  $name",
                    if (own || !verified) "Trang web hoặc app khác mở được, và app khác có thể đăng ký trùng link để cướp. Xem tham số trong link được dùng thế nào."
                    else "Trang web mở được. Link đã bật autoVerify. Xem tham số trong link được dùng thế nào.")
            }
        }
    }

    private fun xmlConfig(r: ResourceFile, s: String, f: Finder) {
        val tags = Xml.parse(s)
        fun hit(t: Xml, attr: String?, title: String, level: Level, note: String) = report(f, r, s, t, attr, title, level, s.substring(t.start, t.end).replace(Regex("\\s+"), " "), note)
        when (tags.firstOrNull()?.name) {
            "network-security-config" -> for (t in tags) {
                if (generateSequence(t) { it.parent }.any { it.name == "debug-overrides" }) continue
                if (t.attrs["cleartextTrafficPermitted"] == "true") hit(t, "cleartextTrafficPermitted", "HTTP allowed", Level.MEDIUM, "Cấu hình mạng cho phép gửi dữ liệu không mã hóa.")
                if (t.name == "certificates" && t.attrs["src"] == "user") hit(t, "src", "Trusts user certificates", Level.MEDIUM, "Tin chứng chỉ người dùng tự cài: bắt HTTPS bằng Burp chỉ cần cài CA vào máy.")
            }
            "paths" -> for (t in tags) {
                if (t.name == "root-path") hit(t, null, "FileProvider shares the whole device", Level.MEDIUM, "root-path cho phép chia sẻ mọi file app đọc được, kể cả dữ liệu riêng.")
                else if (t.name.endsWith("-path") && t.attrs["path"] in setOf("", ".", "/", "./")) hit(t, "path", "FileProvider shares a whole folder", Level.LOW, "Chia sẻ cả thư mục thay vì một thư mục con.")
            }
        }
    }
}

/** A start tag with its place in the text. Enough for the XML that jadx writes; keeps offsets, which the Android parsers don't give. */
class Xml(val name: String, val start: Int, val end: Int, val attrs: Map<String, String>, val parent: Xml?) {
    companion object {
        fun parse(s: String): List<Xml> {
            val out = ArrayList<Xml>()
            val stack = ArrayDeque<Xml>()
            var i = s.indexOf('<')
            while (i >= 0) {
                var e: Int
                if (s.startsWith("<!--", i)) {
                    e = s.indexOf("-->", i)
                } else {
                    var quote = '\u0000'
                    e = i
                    while (e < s.length) {
                        val c = s[e]
                        if (quote != '\u0000') { if (c == quote) quote = '\u0000' } else if (c == '"' || c == '\'') quote = c else if (c == '>') break
                        e++
                    }
                    if (e >= s.length) break
                    when (s.getOrNull(i + 1)) {
                        '/' -> stack.removeLastOrNull()
                        '?', '!' -> {}
                        else -> {
                            val body = s.substring(i + 1, e)
                            val t = Xml(body.takeWhile { !it.isWhitespace() && it != '/' }, i, e + 1, attr.findAll(body).associate { it.groupValues[1] to it.groupValues[2] }, stack.lastOrNull())
                            out += t
                            if (!body.endsWith("/")) stack.addLast(t)
                        }
                    }
                }
                if (e < 0) break
                i = s.indexOf('<', e)
            }
            return out
        }

        private val attr = Regex("([\\w:.-]+)\\s*=\\s*\"([^\"]*)\"")
    }
}

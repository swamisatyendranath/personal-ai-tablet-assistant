package com.sanatan.tabletassistant

import android.app.*
import android.app.usage.UsageStatsManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.*
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import rikka.shizuku.Shizuku

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private lateinit var tts: TextToSpeech
    private var speech: SpeechRecognizer? = null
    private var authAction: (() -> Unit)? = null
    private var authCancellationSignal: android.os.CancellationSignal? = null
    private var exportBytes: ByteArray? = null
    private var exportName: String = "private_file"
    private var pendingDeleteUris: ArrayList<Uri> = arrayListOf()
    private data class PhotoRow(val uri: Uri, val label: String)
    private data class ScreenshotRow(val uri: Uri, val label: String)
    private var afterImagePermission: (() -> Unit)? = null
    private val vault by lazy { File(filesDir, "vault").apply { mkdirs() } }
    private val keyAlias = "personal_tablet_vault"
    private lateinit var shizukuStatusView: TextView
    private val shizukuStatusHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val shizukuStatusRefresh = object : Runnable {
        override fun run() {
            refreshShizukuStatus()
            if (!isFinishing) shizukuStatusHandler.postDelayed(this, 2500L)
        }
    }
    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == 200) {
            if (grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                val uid = runCatching { Shizuku.getUid() }.getOrDefault(-1)
                say(if (uid == 2000) "Shizuku अनुमति मिल गई। ADB shell access सक्रिय है।" else "Shizuku अनुमति मिल गई। UID: $uid")
            } else say("Shizuku अनुमति नहीं मिली। जरूरत पड़ने पर दोबारा अनुमति दे सकते हैं।")
            refreshShizukuStatus()
        }
    }


    @Volatile private var shizukuCommandService: IShizukuCommandService? = null
    @Volatile private var shizukuBinding = false
    private val pendingShizukuCommands = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, (Int, String) -> Unit>>()
    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        shizukuCommandService = null
        shizukuBinding = false
        while (true) {
            val item = pendingShizukuCommands.poll() ?: break
            runOnUiThread {
                if (!isFinishing && !isDestroyed) item.second(-1, "Shizuku service disconnected. Please retry.")
            }
        }
        runOnUiThread {
            if (!isFinishing && !isDestroyed) refreshShizukuStatus()
        }
    }
    private val shizukuServiceArgs by lazy {
        Shizuku.UserServiceArgs(android.content.ComponentName(packageName, ShizukuCommandService::class.java.name))
            .daemon(false).processNameSuffix("commands").version(1)
    }
    private val shizukuServiceConnection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName?, binder: android.os.IBinder?) {
            shizukuCommandService = IShizukuCommandService.Stub.asInterface(binder)
            shizukuBinding = false
            drainShizukuCommands()
        }
        override fun onServiceDisconnected(name: android.content.ComponentName?) {
            shizukuCommandService = null
            shizukuBinding = false
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun fullWidthParams(bottomMarginDp: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            if (bottomMarginDp > 0) bottomMargin = dp(bottomMarginDp)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(0xFF10131B.toInt())
        }
        val baseH = dp(18)
        val baseV = dp(20)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.TOP
            setPadding(baseH, baseV, baseH, dp(24))
            setBackgroundColor(0xFF10131B.toInt())
        }
        scroll.addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        scroll.setOnApplyWindowInsetsListener { _, insets ->
            val left: Int
            val top: Int
            val right: Int
            val bottom: Int
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val sys = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                left = sys.left; top = sys.top; right = sys.right; bottom = sys.bottom
            } else {
                @Suppress("DEPRECATION")
                run {
                    left = insets.systemWindowInsetLeft
                    top = insets.systemWindowInsetTop
                    right = insets.systemWindowInsetRight
                    bottom = insets.systemWindowInsetBottom
                }
            }
            root.setPadding(baseH + left, baseV + top, baseH + right, dp(24) + bottom)
            insets
        }
        root.addView(TextView(this).apply {
            text = "PERSONAL AI TABLET ASSISTANT"
            textSize = 23f
            setTextColor(0xFFFFD479.toInt())
            isSingleLine = false
        }, fullWidthParams())
        root.addView(TextView(this).apply {
            text = "Xiaomi Pad • Hindi voice • Privacy-first"
            textSize = 14f
            setTextColor(0xFFCCD2DF.toInt())
            setPadding(0, dp(4), 0, dp(8))
            isSingleLine = false
        }, fullWidthParams())
        shizukuStatusView = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(dp(12), dp(6), dp(12), dp(6))
            isSingleLine = false
            isClickable = true
            setOnClickListener { shizukuControl() }
        }
        root.addView(shizukuStatusView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        refreshShizukuStatus()
        status = TextView(this).apply {
            text = "नमस्ते! सुविधा चुनें या हिंदी में आदेश दें।"
            textSize = 16f
            setTextColor(-1)
            setPadding(0, dp(4), 0, dp(12))
            isSingleLine = false
        }
        root.addView(status, fullWidthParams())
        section("VOICE & DEVICE")
        button("🎙 हिंदी में बोलकर आदेश दें") { listen() }
        button("Accessibility अनुमति सेट करें") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        button("Home / Back / Notifications / Quick Settings") { chooseGlobal() }
        button("Installed apps खोलें / Manage करें") { showApps() }
        button("🛠 Stuck App Recovery — Force Stop / Uninstall") { stuckAppRecovery() }
        button("Home Screen पर app shortcut pin करें") { pinShortcut() }
        section("STORAGE & CLEANUP")
        button("📁 File Manager — folders / downloads / documents") { openFileManager() }
        button("🖼 Photos Manager — Select All / Deselect All / Bulk Delete") { managePhotos() }
        button("📸 Screenshot Manager — thumbnails / list / bulk delete") { manageScreenshots() }
        button("⚡ Smart Memory Optimizer") { memoryOptimizer() }
        button("Storage overview") { storageInfo() }
        button("इस Assistant की temporary cache साफ करें") { clearOwnCache() }
        button("Duplicate photos scan करें") { scanDuplicates() }
        button("Unused apps review करें") { unusedApps() }
        button("Android Storage Settings") { startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) }
        section("PRIVATE SPACE")
        button("🔐 Private Vault खोलें") { showVault() }
        button("Vault में photo / file जोड़ें") { pickVaultFile() }
        button("Device PIN / Pattern / Password सेट करें") { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
        section("SYSTEM SETTINGS")
        button("Wi-Fi settings") { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
        button("Bluetooth settings") { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        button("App permissions") { startActivity(Intent(Settings.ACTION_APPLICATION_SETTINGS)) }
        button("Developer options") { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        button("🛡 Developer Control — Shizuku / ADB permission") { shizukuControl() }
        button("🧰 Shizuku App & System Manager — Force Stop / Disable / Restore") { shizukuAppManager() }
        button("🚀 Advanced RAM Optimizer — background process cleanup") { advancedMemoryOptimizer() }
        root.addView(TextView(this).apply {
            text = "\nAndroid दूसरे apps का private cache चुपचाप साफ करने, बिना पुष्टि uninstall करने या launcher की पूरी home-screen व्यवस्था बदलने नहीं देता। Unused-app सूची के लिए Usage Access चाहिए। Duplicate scan केवल पहचानता है; हटाने से पहले Gallery में review करें।"
            textSize = 12f
            setTextColor(0xFFB8C0CE.toInt())
            isSingleLine = false
        }, fullWidthParams())
        setContentView(scroll)
        scroll.requestApplyInsets()
    }

    private fun refreshShizukuStatus() {
        if (!::shizukuStatusView.isInitialized) return
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = running && runCatching {
            Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        val label = when {
            !running -> "● Shizuku Stopped"
            granted -> "● Shizuku Running  •  Access Granted"
            else -> "● Shizuku Running  •  Permission Needed"
        }
        val color = when {
            !running -> 0xFF8B3038.toInt()
            granted -> 0xFF236B48.toInt()
            else -> 0xFF8A641E.toInt()
        }
        shizukuStatusView.text = label
        shizukuStatusView.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = 18f * resources.displayMetrics.density
        }
        shizukuStatusView.contentDescription = label + ". Tap to open Shizuku controls."
    }

    override fun onResume() {
        super.onResume()
        shizukuStatusHandler.removeCallbacks(shizukuStatusRefresh)
        shizukuStatusHandler.post(shizukuStatusRefresh)
    }

    override fun onPause() {
        shizukuStatusHandler.removeCallbacks(shizukuStatusRefresh)
        super.onPause()
    }

    private fun shizukuControl() {
        val connected = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!connected) {
            AlertDialog.Builder(this).setTitle("Developer Control")
                .setMessage("Shizuku service अभी उपलब्ध नहीं है। Shizuku app खोलकर Start करें और फिर यहाँ लौटें।")
                .setPositiveButton("Open Shizuku") { _, _ ->
                    val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    if (launch != null) startActivity(launch) else say("Shizuku app नहीं मिली।")
                }.setNegativeButton("Close", null).show()
            return
        }
        val granted = runCatching { Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        val uid = if (granted) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1
        val statusText = if (granted) "Connected • Permission granted • UID: $uid" else "Connected • Permission not granted yet"
        AlertDialog.Builder(this).setTitle("Developer Control — Shizuku")
            .setMessage(statusText + "\n\nयह ADB-level access है, Root नहीं। Android/HyperOS की सुरक्षा सीमाएँ फिर भी लागू रहेंगी।")
            .setPositiveButton(if (granted) "Refresh status" else "Grant permission") { _, _ ->
                if (!granted) {
                    runCatching { Shizuku.requestPermission(200) }
                        .onFailure { say("Permission request error: " + it.localizedMessage) }
                } else say("Shizuku connected. UID: $uid")
            }.setNeutralButton("Open Shizuku") { _, _ ->
                packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")?.let { startActivity(it) }
            }.setNegativeButton("Close", null).show()
    }


    private fun shizukuReady(): Boolean {
        val connected = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val supported = connected && runCatching { !Shizuku.isPreV11() && Shizuku.getVersion() >= 10 }.getOrDefault(false)
        val granted = supported && runCatching { Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        if (!connected) say("पहले Shizuku app में service Start करें।")
        else if (!supported) say("Shizuku API 10 या नया संस्करण आवश्यक है।")
        else if (!granted) say("पहले Developer Control में Shizuku permission दें।")
        return connected && supported && granted
    }


    private fun runShizuku(command: String, done: (Int, String) -> Unit) {
        if (!shizukuReady()) return
        pendingShizukuCommands.add(command to done)
        val activeService = shizukuCommandService
        if (activeService != null && activeService.asBinder().isBinderAlive) {
            drainShizukuCommands()
            return
        }
        shizukuCommandService = null
        if (!shizukuBinding) {
            try {
                if (Shizuku.getVersion() < 10) {
                    pendingShizukuCommands.poll()?.second?.invoke(-1, "Shizuku API 10 or newer is required.")
                    return
                }
                shizukuBinding = true
                Shizuku.bindUserService(shizukuServiceArgs, shizukuServiceConnection)
            } catch (e: Exception) {
                shizukuBinding = false
                pendingShizukuCommands.poll()?.second?.invoke(-1, e.localizedMessage ?: "Could not start Shizuku service.")
            }
        }
    }

    private fun drainShizukuCommands() {
        val service = shizukuCommandService ?: return
        while (true) {
            val item = pendingShizukuCommands.poll() ?: break
            Thread {
                var code = -1
                var output = ""
                try {
                    val result = service.runCommand(item.first)
                    val split = result.indexOf('\n')
                    code = if (split >= 0) result.substring(0, split).trim().toIntOrNull() ?: -1 else -1
                    output = if (split >= 0) result.substring(split + 1).trim() else result
                } catch (e: android.os.DeadObjectException) {
                    shizukuCommandService = null
                    shizukuBinding = false
                    output = "Shizuku service disconnected. Please retry."
                } catch (e: Exception) {
                    output = e.localizedMessage ?: e.javaClass.simpleName
                }
                val finalCode = code
                val finalOutput = output
                runOnUiThread { item.second(finalCode, finalOutput) }
            }.start()
        }
    }

    private fun safePackage(pkg: String): Boolean =
        pkg.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))

    private fun runShizukuPackageCommand(title: String, pkg: String, commandPrefix: String) {
        if (!safePackage(pkg)) {
            say("Invalid package name: $pkg")
            return
        }
        runShizuku("$commandPrefix $pkg") { code, out -> showShizukuResult(title, code, out) }
    }

    private fun shizukuAppManager() {
        if (!shizukuReady()) return
        val apps = packageManager.getInstalledApplications(android.content.pm.PackageManager.GET_META_DATA or android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS)
            .filter { it.packageName != packageName }
            .sortedWith(compareBy<android.content.pm.ApplicationInfo>({ (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 }, { packageManager.getApplicationLabel(it).toString().lowercase(Locale.ROOT) }))
        if (apps.isEmpty()) { say("कोई app सूची उपलब्ध नहीं है।"); return }
        val labels = apps.map {
            val system = (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            packageManager.getApplicationLabel(it).toString() + if (system) "  • System" else "  • User"
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Apps & system packages (" + apps.size + ")")
            .setItems(labels) { _, index ->
                val app = apps[index]
                val pkg = app.packageName
                val label = packageManager.getApplicationLabel(app).toString()
                val system = (app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                val actions = if (system) arrayOf("Enable / Restore (if disabled)", "App info / system controls")
                    else arrayOf("Open app", "Force Stop (Shizuku)", "Disable for this user", "Enable / Restore", "Uninstall for this user", "App info")
                AlertDialog.Builder(this).setTitle(label).setItems(actions) { _, choice ->
                    when {
                        system && choice == 0 -> confirmShizukuAction("Enable / restore $label for this user?") {
                            runShizukuPackageCommand("Enable system app", pkg, "pm enable --user 0")
                        }
                        system && choice == 1 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
                        !system && choice == 0 -> packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it) } ?: say("App launch नहीं हो सकी।")
                        !system && choice == 1 -> confirmShizukuAction("Force Stop $label?") {
                            runShizukuPackageCommand("Force Stop", pkg, "am force-stop --user 0")
                        }
                        !system && choice == 2 -> confirmShizukuAction("Disable $label? App इस user के लिए बंद हो जाएगी।") {
                            runShizukuPackageCommand("Disable app", pkg, "pm disable-user --user 0")
                        }
                        !system && choice == 3 -> confirmShizukuAction("Enable / restore $label?") {
                            runShizukuPackageCommand("Enable app", pkg, "pm enable --user 0")
                        }
                        !system && choice == 4 -> confirmShizukuAction("Uninstall $label for Android user 0? App data may be removed. This does not delete the APK from the system partition.") {
                            runShizukuPackageCommand("Uninstall app", pkg, "pm uninstall --user 0")
                        }
                        !system && choice == 5 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
                    }
                }.show()
            }.setNegativeButton("Close", null).show()
    }

    private fun confirmShizukuAction(message: String, action: () -> Unit) {
        AlertDialog.Builder(this).setTitle("Confirm device action").setMessage(message + "\n\nयह Shizuku / ADB shell से चलेगा।")
            .setPositiveButton("Continue") { _, _ -> action() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showShizukuResult(title: String, code: Int, output: String) {
        val success = code == 0
        val detail = if (output.isBlank()) if (success) "Command completed." else "Command failed (exit $code)." else output
        AlertDialog.Builder(this).setTitle(title + if (success) " • Done" else " • Check result")
            .setMessage(detail + "\n\nExit code: $code")
            .setPositiveButton("OK", null).show()
        status.text = title + if (success) " पूरा हुआ।" else " का परिणाम जाँचें।"
    }

    private fun advancedMemoryOptimizer() {
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val text = "RAM total: ${bytes(mi.totalMem)}\nAvailable: ${bytes(mi.availMem)}\nIn use (approx.): ${bytes((mi.totalMem - mi.availMem).coerceAtLeast(0L))}\n\nAndroid स्वयं memory manage करता है। Background processes cleanup से unsaved काम बंद हो सकता है।"
        AlertDialog.Builder(this).setTitle("Advanced RAM Optimizer").setMessage(text)
            .setPositiveButton("Clean background processes") { _, _ ->
                confirmShizukuAction("Android background processes को बंद करने की कोशिश करे? Unsaved work प्रभावित हो सकता है।") {
                    runShizuku("am kill-all") { code, out -> showShizukuResult("Background cleanup", code, out) }
                }
            }
            .setNeutralButton("Refresh RAM") { _, _ -> advancedMemoryOptimizer() }
            .setNegativeButton("Running services") { _, _ -> startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            .show()
    }

    private fun section(s: String) {
        root.addView(TextView(this).apply {
            text = s
            textSize = 13f
            setTextColor(0xFFFFD479.toInt())
            setPadding(0, dp(14), 0, dp(6))
            isSingleLine = false
        }, fullWidthParams())
    }

    private fun button(s: String, f: () -> Unit) {
        root.addView(Button(this).apply {
            text = s
            isAllCaps = false
            isSingleLine = false
            textSize = 15f
            gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setTextColor(-1)
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF293448.toInt())
            setOnClickListener { f() }
        }, fullWidthParams(bottomMarginDp = 6))
    }
    private fun say(s: String) { status.text=s; if (::tts.isInitialized) tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "status") }

    private fun listen() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 11); return }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { say("Speech recognition उपलब्ध नहीं है।"); return }
        speech?.destroy()
        speech=SpeechRecognizer.createSpeechRecognizer(this)
        speech?.setRecognitionListener(object: android.speech.RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { status.text="सुन रहा हूँ…" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { status.text="समझ रहा हूँ…" }
            override fun onError(e: Int) { say("आवाज़ पहचानने में समस्या ("+e+")") }
            override fun onResults(b: Bundle?) { val q=b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty(); status.text="आपने कहा: "+q; voiceCommand(q) }
            override fun onPartialResults(b: Bundle?) {}
            override fun onEvent(e: Int,b: Bundle?) {}
        })
        speech?.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "अपना आदेश बोलिए")
        })
    }

    private fun voiceCommand(q: String) {
        val s=q.lowercase(Locale.ROOT)
        when {
            "youtube" in s || "यूट्यूब" in s -> openNamedApp("youtube")
            "होम" in s || s=="home" -> global("home")
            "वापस" in s || s=="back" -> global("back")
            "notification" in s || "नोटिफिकेशन" in s -> global("notifications")
            "quick settings" in s || "क्विक सेटिंग" in s -> global("quick_settings")
            "वाईफाई" in s || "wi-fi" in s -> startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
            "ब्लूटूथ" in s || "bluetooth" in s -> startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            "duplicate" in s || "डुप्लीकेट" in s -> scanDuplicates()
            "vault" in s || "वॉल्ट" in s -> showVault()
            "storage" in s || "स्टोरेज" in s -> storageInfo()
            else -> say("यह voice command अभी उपलब्ध नहीं है। Dashboard से सुविधा खोलें।")
        }
    }

    private fun global(a: String) { if (TabletAccessibilityService.instance?.runLocalAction(a)!=true) say("पहले Accessibility अनुमति चालू करें।") }
    private fun chooseGlobal() {
        val a=arrayOf("Home","Back","Notifications","Quick Settings")
        AlertDialog.Builder(this).setTitle("Device controls").setItems(a){_,i->global(arrayOf("home","back","notifications","quick_settings")[i])}.show()
    }
    private fun openNamedApp(name:String) {
        val list=packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
        val a=list.firstOrNull{it.loadLabel(packageManager).toString().contains(name,true)}?.activityInfo
        if(a!=null) startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(a.packageName,a.name)) else say(name+" app नहीं मिला।")
    }


    private fun openFileManager() {
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            ), 81)
        } catch (e: Exception) { say("File Manager नहीं खुल पाया: " + e.localizedMessage) }
    }

    private fun hasImageAccess(): Boolean {
        val pmGranted = android.content.pm.PackageManager.PERMISSION_GRANTED
        return when {
            android.os.Build.VERSION.SDK_INT >= 34 ->
                checkSelfPermission(android.Manifest.permission.READ_MEDIA_IMAGES) == pmGranted ||
                    checkSelfPermission(android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == pmGranted
            android.os.Build.VERSION.SDK_INT >= 33 ->
                checkSelfPermission(android.Manifest.permission.READ_MEDIA_IMAGES) == pmGranted
            else ->
                checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == pmGranted
        }
    }

    private fun ensureImageAccess(requestCode: Int, action: () -> Unit): Boolean {
        if (hasImageAccess()) return true
        afterImagePermission = action
        val perms = when {
            android.os.Build.VERSION.SDK_INT >= 34 -> arrayOf(
                android.Manifest.permission.READ_MEDIA_IMAGES,
                android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )
            android.os.Build.VERSION.SDK_INT >= 33 -> arrayOf(android.Manifest.permission.READ_MEDIA_IMAGES)
            else -> arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        requestPermissions(perms, requestCode)
        return false
    }

    private fun toolbarButton(label: String): Button = Button(this).apply {
        text = label
        isAllCaps = false
        isSingleLine = false
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }

    private fun boundedListHeight(): Int =
        (resources.displayMetrics.heightPixels * 0.45f).toInt().coerceAtLeast(dp(180))

    private fun managePhotos() {
        if (!ensureImageAccess(33) { managePhotos() }) return
        say("Photos की सूची तैयार हो रही है…")
        Thread {
            val rows = arrayListOf<PhotoRow>()
            try {
                val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                contentResolver.query(base, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.SIZE),
                    null, null, MediaStore.Images.Media.DATE_ADDED + " DESC")?.use { cur ->
                    val idCol=cur.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nameCol=cur.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    val sizeCol=cur.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                    while(cur.moveToNext()) {
                        val id=cur.getLong(idCol); val name=cur.getString(nameCol) ?: "Photo"
                        val size=cur.getLong(sizeCol)
                        rows.add(PhotoRow(Uri.withAppendedPath(base,id.toString()), name+" • "+bytes(size)))
                    }
                }
                runOnUiThread { showPhotoSelection(rows) }
            } catch(e: Exception) { runOnUiThread { say("Photos list error: "+e.localizedMessage) } }
        }.start()
    }

    private fun showPhotoSelection(rows: ArrayList<PhotoRow>) {
        if(rows.isEmpty()) { say("कोई photo नहीं मिली।"); return }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.TOP
            setPadding(dp(12), dp(8), dp(12), 0)
        }
        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val list = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, rows.map { it.label })
        list.adapter = adapter
        val selectAll = toolbarButton("Select All")
        val clear = toolbarButton("Deselect All")
        tools.addView(selectAll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        tools.addView(clear, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        wrap.addView(tools, fullWidthParams())
        wrap.addView(TextView(this).apply {
            text = "${rows.size} photos • चयनित photos ही delete होंगी"
            setPadding(dp(4), dp(6), dp(4), dp(6))
            isSingleLine = false
        }, fullWidthParams())
        wrap.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, boundedListHeight()))
        val dialog = AlertDialog.Builder(this).setTitle("Photos Manager").setView(wrap)
            .setPositiveButton("Delete selected", null).setNegativeButton("Close", null).create()
        selectAll.setOnClickListener { for (i in rows.indices) list.setItemChecked(i, true) }
        clear.setOnClickListener { for (i in rows.indices) list.setItemChecked(i, false) }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val selected = rows.indices.filter { list.isItemChecked(it) }.map { rows[it].uri }
                if (selected.isEmpty()) { say("पहले photos select करें।"); return@setOnClickListener }
                AlertDialog.Builder(this).setTitle("Confirm bulk delete")
                    .setMessage("${selected.size} photos delete request Android system को भेजें?")
                    .setPositiveButton("Continue") { _, _ ->
                        dialog.dismiss()
                        requestPhotoDelete(selected)
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        }
        dialog.show()
    }

    private fun requestPhotoDelete(uris: List<Uri>) {
        if(android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                pendingDeleteUris=ArrayList(uris)
                val request=MediaStore.createDeleteRequest(contentResolver,pendingDeleteUris)
                startIntentSenderForResult(request.intentSender,74,null,0,0,0)
            } catch(e:Exception) { say("Delete request नहीं खुली: "+e.localizedMessage) }
        } else {
            say("इस Android version पर bulk delete के लिए Gallery खोलें और वहाँ selection confirm करें।")
            openGallery()
        }
    }

    private fun showApps() {
        val list=packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0).distinctBy{it.activityInfo.packageName}.sortedBy{it.loadLabel(packageManager).toString()}
        val labels=list.map{it.loadLabel(packageManager).toString()}.toTypedArray()
        AlertDialog.Builder(this).setTitle("Installed apps ("+list.size+")").setItems(labels){_,i->
            val a=list[i].activityInfo
            AlertDialog.Builder(this).setTitle(a.loadLabel(packageManager).toString()).setItems(arrayOf("Open app","App info / Uninstall")){_,j->
                if(j==0) runCatching {
                    startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(a.packageName,a.name))
                }.onFailure { say("App launch नहीं हो सकी।") }
                else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+a.packageName)))
            }.show()
        }.show()
    }

    private fun pinShortcut() {
        val sm=getSystemService(android.content.pm.ShortcutManager::class.java)
        if(!sm.isRequestPinShortcutSupported){say("इस launcher में shortcut pinning supported नहीं है।");return}
        val apps=packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0).distinctBy{it.activityInfo.packageName}
        AlertDialog.Builder(this).setTitle("Shortcut के लिए app चुनें").setItems(apps.map{it.loadLabel(packageManager).toString()}.toTypedArray()){_,i->
            val a=apps[i].activityInfo
            val launch=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(a.packageName,a.name)
            val sc=android.content.pm.ShortcutInfo.Builder(this,"pin_"+a.packageName.replace('.','_')).setShortLabel(a.loadLabel(packageManager).toString()).setIntent(launch).setIcon(android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_menu_view)).build()
            sm.requestPinShortcut(sc,null)
        }.show()
    }

    private fun memoryOptimizer() {
        val am=getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi=android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val total=mi.totalMem
        val available=mi.availMem
        val used=(total-available).coerceAtLeast(0L)
        val msg="RAM total: "+bytes(total)+"\nAvailable now: "+bytes(available)+"\nIn use (approx.): "+bytes(used)+"\n\nAndroid खुद background processes manage करता है। यह ऐप दूसरे apps के processes जबरन बंद नहीं कर सकती।"
        AlertDialog.Builder(this).setTitle("Smart Memory Optimizer").setMessage(msg)
            .setPositiveButton("Clear Assistant cache"){_,_->clearOwnCache()}
            .setNeutralButton("Running services"){_,_->startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))}
            .setNegativeButton("System app management"){_,_->startActivity(Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS))}
            .show()
    }
    private fun stuckAppRecovery() {
        val apps=packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
            .distinctBy{it.activityInfo.packageName}.filter{it.activityInfo.packageName!=packageName}
            .sortedBy{it.loadLabel(packageManager).toString()}
        if(apps.isEmpty()){say("कोई user app नहीं मिली।");return}
        AlertDialog.Builder(this).setTitle("Select stuck app").setItems(apps.map{it.loadLabel(packageManager).toString()}.toTypedArray()){_,i->
            val pkg=apps[i].activityInfo.packageName
            val label=apps[i].loadLabel(packageManager).toString()
            val actions=arrayOf("Open app","App info / Force Stop","Uninstall (Android confirmation)")
            AlertDialog.Builder(this).setTitle(label).setItems(actions){_,choice->
                when(choice){
                    0 -> { val launch=packageManager.getLaunchIntentForPackage(pkg); if(launch!=null)startActivity(launch) else say("इस app को launch नहीं किया जा सकता।") }
                    1 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+pkg)))
                    2 -> {
                        AlertDialog.Builder(this).setTitle("Uninstall "+label+"?")
                            .setMessage("Android system confirmation खुलेगा। System/preinstalled apps uninstall नहीं हो सकतीं।")
                            .setPositiveButton("Continue"){_,_->try{startActivity(Intent(Intent.ACTION_DELETE,Uri.parse("package:"+pkg)))}catch(e:Exception){say("Uninstall screen नहीं खुली: "+e.localizedMessage)}}
                            .setNegativeButton("Cancel",null).show()
                    }
                }
            }.show()
        }.setNegativeButton("Close",null).show()
    }

    private fun manageScreenshots() {
        if (!ensureImageAccess(34) { manageScreenshots() }) return
        say("Screenshots खोजे जा रहे हैं…")
        Thread {
            val rows=arrayListOf<ScreenshotRow>()
            try {
                val base=MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val projection=mutableListOf(MediaStore.Images.Media._ID,MediaStore.Images.Media.DISPLAY_NAME,MediaStore.Images.Media.SIZE)
                val selection:String?
                val args:Array<String>?
                if(android.os.Build.VERSION.SDK_INT>=29){
                    projection.add(MediaStore.Images.Media.RELATIVE_PATH)
                    selection=MediaStore.Images.Media.RELATIVE_PATH+" LIKE ?"
                    args=arrayOf("%Screenshots%")
                }else{
                    selection=MediaStore.Images.Media.DISPLAY_NAME+" LIKE ?"
                    args=arrayOf("%Screenshot%")
                }
                contentResolver.query(base,projection.toTypedArray(),selection,args,MediaStore.Images.Media.DATE_ADDED+" DESC")?.use{cur->
                    val idc=cur.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nc=cur.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    val zc=cur.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                    while(cur.moveToNext()){
                        val id=cur.getLong(idc); val name=cur.getString(nc)?:"Screenshot"
                        rows.add(ScreenshotRow(Uri.withAppendedPath(base,id.toString()),name+" • "+bytes(cur.getLong(zc))))
                    }
                }
                runOnUiThread{showScreenshotSelection(rows)}
            }catch(e:Exception){runOnUiThread{say("Screenshot scan error: "+e.localizedMessage)}}
        }.start()
    }

    private fun showScreenshotSelection(rows: ArrayList<ScreenshotRow>) {
        if (rows.isEmpty()) { say("Screenshot folder में कोई image नहीं मिली।"); return }
        val selected = mutableSetOf<Int>()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.TOP
            setPadding(dp(10), dp(8), dp(10), 0)
        }
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val select = toolbarButton("Select All")
        val deselect = toolbarButton("Deselect All")
        val mode = toolbarButton("Grid View")
        controls.addView(select, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(deselect, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(mode, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        panel.addView(controls, fullWidthParams())
        val count = TextView(this).apply {
            text = "0 selected / ${rows.size}"
            setPadding(dp(4), dp(6), dp(4), dp(6))
            isSingleLine = false
        }
        panel.addView(count, fullWidthParams())
        val list = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        val grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(160)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            choiceMode = GridView.CHOICE_MODE_MULTIPLE
            horizontalSpacing = dp(6)
            verticalSpacing = dp(6)
        }
        val thumbCache = android.util.LruCache<Uri, android.graphics.Bitmap>(48)
        val thumbExecutor = java.util.concurrent.Executors.newFixedThreadPool(2)
        val placeholder = getDrawable(android.R.drawable.ic_menu_camera)
        val thumbSize = dp(76)
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                val vertical = parent is GridView
                val uri = rows[position].uri
                val box = LinearLayout(this@MainActivity).apply {
                    orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                }
                val image = ImageView(this@MainActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        if (vertical) LinearLayout.LayoutParams.MATCH_PARENT else thumbSize,
                        thumbSize
                    )
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    tag = uri
                    val cached = thumbCache.get(uri)
                    if (cached != null) {
                        setImageBitmap(cached)
                    } else {
                        setImageDrawable(placeholder)
                        if (android.os.Build.VERSION.SDK_INT >= 29 && !thumbExecutor.isShutdown) {
                            runCatching {
                                thumbExecutor.execute {
                                    val bmp = runCatching {
                                        contentResolver.loadThumbnail(uri, android.util.Size(180, 180), null)
                                    }.getOrNull()
                                    if (bmp != null) {
                                        thumbCache.put(uri, bmp)
                                        runOnUiThread {
                                            if (!isFinishing && !isDestroyed && tag == uri) setImageBitmap(bmp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                val text = TextView(this@MainActivity).apply {
                    text = rows[position].label
                    setTextColor(0xFFFFFFFF.toInt())
                    textSize = if (vertical) 11f else 13f
                    setPadding(dp(6), dp(4), dp(6), dp(4))
                    isSingleLine = false
                }
                val check = CheckBox(this@MainActivity).apply {
                    isClickable = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                    isChecked = selected.contains(position)
                }
                box.addView(image)
                box.addView(text, if (vertical) fullWidthParams() else LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                box.addView(check)
                box.setBackgroundColor(if (selected.contains(position)) 0xFF34445B.toInt() else 0xFF171D28.toInt())
                return box
            }
        }
        list.adapter = adapter
        grid.adapter = adapter
        val toggleAt = { position: Int ->
            if (!selected.add(position)) selected.remove(position)
            count.text = "${selected.size} selected / ${rows.size}"
            adapter.notifyDataSetChanged()
        }
        list.setOnItemClickListener { _, _, position, _ -> toggleAt(position) }
        grid.setOnItemClickListener { _, _, position, _ -> toggleAt(position) }
        val viewHeight = boundedListHeight()
        panel.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, viewHeight))
        panel.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, viewHeight))
        grid.visibility = android.view.View.GONE
        select.setOnClickListener {
            selected.clear()
            selected.addAll(rows.indices)
            count.text = "${selected.size} selected / ${rows.size}"
            adapter.notifyDataSetChanged()
        }
        deselect.setOnClickListener {
            selected.clear()
            count.text = "0 selected / ${rows.size}"
            adapter.notifyDataSetChanged()
        }
        mode.setOnClickListener {
            val showGrid = grid.visibility != android.view.View.VISIBLE
            grid.visibility = if (showGrid) android.view.View.VISIBLE else android.view.View.GONE
            list.visibility = if (showGrid) android.view.View.GONE else android.view.View.VISIBLE
            mode.text = if (showGrid) "List View" else "Grid View"
        }
        AlertDialog.Builder(this).setTitle("Screenshot Manager").setView(panel)
            .setPositiveButton("Delete selected", null).setNegativeButton("Close", null).create().also { dialog ->
                dialog.setOnDismissListener {
                    thumbExecutor.shutdownNow()
                    thumbCache.evictAll()
                }
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val chosen = selected.map { rows[it].uri }
                        if (chosen.isEmpty()) { say("पहले screenshots select करें।"); return@setOnClickListener }
                        AlertDialog.Builder(this).setTitle("Confirm screenshot deletion")
                            .setMessage("${chosen.size} screenshots delete करने की अनुमति Android से माँगी जाएगी।")
                            .setPositiveButton("Continue") { _, _ ->
                                dialog.dismiss()
                                requestPhotoDelete(chosen)
                            }
                            .setNegativeButton("Cancel", null).show()
                    }
                }
                dialog.show()
            }
    }

    private fun storageInfo() {
        val s=android.os.StatFs(Environment.getDataDirectory().path)
        val total=s.blockCountLong*s.blockSizeLong
        val free=s.availableBlocksLong*s.blockSizeLong
        val cache=cacheDir.walkTopDown().filter{it.isFile}.sumOf{it.length()}
        val msg="Internal total: "+bytes(total)+"\nFree: "+bytes(free)+"\nAssistant cache: "+bytes(cache)+"\n\nदूसरे apps का private cache Android manage करता है।"
        AlertDialog.Builder(this).setTitle("Storage overview").setMessage(msg)
            .setPositiveButton("System storage"){_,_->startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))}
            .setNegativeButton("OK",null).show()
    }
    private fun clearOwnCache() {
        val n=cacheDir.walkTopDown().filter{it.isFile}.sumOf{it.length()}
        cacheDir.listFiles()?.forEach{it.deleteRecursively()}
        say("Assistant की "+bytes(n)+" temporary cache साफ हुई।")
    }
    private fun bytes(n:Long):String = when { n>1073741824L -> "%.2f GB".format(n/1073741824.0); n>1048576L -> "%.1f MB".format(n/1048576.0); n>1024L -> "%.1f KB".format(n/1024.0); else -> n.toString()+" B" }

    private fun scanDuplicates() {
        if (!ensureImageAccess(33) { scanDuplicates() }) return
        say("Photos scan हो रही हैं…")
        Thread {
            try {
                val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val bySize = mutableMapOf<Long, MutableList<Pair<Uri, String>>>()
                contentResolver.query(uri, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.SIZE), null, null, null)?.use { c ->
                    val idc = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nc = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    val zc = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                    while (c.moveToNext()) {
                        val id = c.getLong(idc)
                        val name = c.getString(nc) ?: "Image"
                        val size = c.getLong(zc)
                        if (size <= 0) continue
                        bySize.getOrPut(size) { mutableListOf() }.add(Uri.withAppendedPath(uri, id.toString()) to "$name (${bytes(size)})")
                    }
                }
                val groups = mutableMapOf<String, MutableList<String>>()
                for ((_, candidates) in bySize) {
                    if (candidates.size < 2) continue
                    for ((item, label) in candidates) {
                        val hash = contentResolver.openInputStream(item)?.use { input ->
                            val md = MessageDigest.getInstance("SHA-256")
                            val buf = ByteArray(32768)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                md.update(buf, 0, n)
                            }
                            md.digest().joinToString("") { "%02x".format(it) }
                        } ?: continue
                        groups.getOrPut(hash) { mutableListOf() }.add(label)
                    }
                }
                val dup = groups.values.filter { it.size > 1 }
                val extras = dup.sumOf { it.size - 1 }
                runOnUiThread {
                    val detail = if (dup.isEmpty()) "कोई exact duplicate नहीं मिली।" else "Groups: " + dup.size + "\nExtra copies: " + extras + "\n\n" + dup.take(30).joinToString("\n\n") { it.joinToString("\n") }
                    AlertDialog.Builder(this).setTitle("Duplicate photo scan").setMessage(detail)
                        .setPositiveButton("Open Gallery") { _, _ -> openGallery() }
                        .setNegativeButton("Close", null).show()
                    status.text = "Scan complete: $extras duplicate copies."
                }
            } catch (e: Exception) {
                runOnUiThread { say("Photo scan error: " + e.localizedMessage) }
            }
        }.start()
    }

    private fun openGallery() {
        val i = packageManager.getLaunchIntentForPackage("com.google.android.apps.photos")
            ?: Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        runCatching { startActivity(i) }.onFailure { say("Gallery app नहीं खुल सकी।") }
    }

    private fun hasUsageAccess(): Boolean {
        val appOps = getSystemService(APP_OPS_SERVICE) as AppOpsManager
        val mode = if (android.os.Build.VERSION.SDK_INT >= 29) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun unusedApps() {
        if (!hasUsageAccess()) {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            say("Usage Access दें, फिर Unused apps दोबारा खोलें।")
            return
        }
        val usm = getSystemService(USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_YEARLY, now - 90L * 86400000, now)
        if (stats.isNullOrEmpty()) {
            say("Usage stats अभी उपलब्ध नहीं हैं।")
            return
        }
        val last=stats.groupBy{it.packageName}.mapValues{it.value.maxOfOrNull{u->u.lastTimeUsed}?:0L}
        val apps=packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0).distinctBy{it.activityInfo.packageName}
            .filter{it.activityInfo.packageName!=packageName && (last[it.activityInfo.packageName]?:0L)<now-30L*86400000}
        if(apps.isEmpty()){say("कोई unused app नहीं मिला।");return}
        AlertDialog.Builder(this).setTitle("Unused for 30+ days").setItems(apps.map{it.loadLabel(packageManager).toString()}.toTypedArray()){_,i->
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+apps[i].activityInfo.packageName)))
        }.setNegativeButton("Close",null).show()
    }

    private fun showVault() {
        val files = vault.listFiles()?.filter { it.isFile } ?: emptyList()
        val builder = AlertDialog.Builder(this).setTitle("Private Vault • Device lock protected")
        if (files.isEmpty()) {
            builder.setMessage("Vault खाली है। 'Add file' से photo या document encrypt करके सुरक्षित करें।")
        } else {
            val labels = files.map { it.name.removeSuffix(".vault") }.toTypedArray()
            builder.setItems(labels) { _, i -> verifyDevice { exportVaultFile(files[i]) } }
        }
        builder.setPositiveButton("Add file") { _, _ -> pickVaultFile() }
            .setNegativeButton("Close", null)
            .show()
    }
    private fun pickVaultFile(){startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{type="*/*";addCategory(Intent.CATEGORY_OPENABLE)},71)}
    @Deprecated("legacy callback")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        when (req) {
            71 -> {
                val uri = if (res == RESULT_OK) data?.data else null
                if (uri != null) verifyDevice { encryptPickedFile(uri) }
            }
            72 -> {
                val act = authAction
                authAction = null
                if (res == RESULT_OK) act?.invoke()
            }
            73 -> {
                try {
                    if (res == RESULT_OK) {
                        val out = data?.data
                        if (out != null) {
                            contentResolver.openOutputStream(out)?.use { stream ->
                                stream.write(exportBytes ?: byteArrayOf())
                            }
                            say("Vault file चुनी गई जगह पर export हो गई।")
                        } else {
                            say("Export destination नहीं मिला।")
                        }
                    } else {
                        say("Vault export cancel हुआ।")
                    }
                } catch (e: Exception) {
                    say("Export error: " + e.localizedMessage)
                } finally {
                    exportBytes = null
                }
            }
            74 -> {
                pendingDeleteUris.clear()
                say(if (res == RESULT_OK) "Android ने selected photos delete कर दीं।" else "Delete cancel हुई।")
            }
            81 -> {
                val treeUri = if (res == RESULT_OK) data?.data else null
                if (treeUri != null) {
                    val flags = (data?.flags ?: 0) and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    runCatching { contentResolver.takePersistableUriPermission(treeUri, flags) }
                    say("Folder चुन लिया गया।")
                }
            }
        }
    }

    private fun verifyDevice(done: () -> Unit) {
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        if (!km.isDeviceSecure) {
            AlertDialog.Builder(this)
                .setMessage("Private Vault के लिए पहले device PIN/Pattern/Password लगाएँ।")
                .setPositiveButton("Settings") { _, _ -> startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            authAction = null
            authCancellationSignal?.cancel()
            val signal = android.os.CancellationSignal().also { authCancellationSignal = it }
            val prompt = android.hardware.biometrics.BiometricPrompt.Builder(this)
                .setTitle("Verify device owner")
                .setSubtitle("Private Vault में file सुरक्षित करने के लिए")
                .setAllowedAuthenticators(
                    android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
                .build()
            prompt.authenticate(
                signal,
                mainExecutor,
                object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) {
                        if (authCancellationSignal === signal) authCancellationSignal = null
                        if (!isFinishing && !isDestroyed) done()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        if (authCancellationSignal === signal) authCancellationSignal = null
                        if (!isFinishing && !isDestroyed &&
                            errorCode != android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                            errorCode != android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                        ) {
                            say("Authentication failed: ${errString ?: errorCode}")
                        }
                    }
                }
            )
            return
        }
        @Suppress("DEPRECATION")
        val intent = km.createConfirmDeviceCredentialIntent("Verify device owner", "Private Vault में file सुरक्षित करने के लिए")
        if (intent != null) {
            authAction = done
            startActivityForResult(intent, 72)
        } else {
            authAction = null
            done()
        }
    }

    private fun exportVaultFile(file: File) {
        try {
            val raw = file.readBytes()
            val iv = raw.copyOfRange(0, 12)
            val encrypted = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, vaultKey(), javax.crypto.spec.GCMParameterSpec(128, iv))
            exportBytes = cipher.doFinal(encrypted)
            exportName = file.name.removeSuffix(".vault")
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "application/octet-stream"
                putExtra(Intent.EXTRA_TITLE, exportName)
            }, 73)
        } catch (e: Exception) {
            exportBytes = null
            say("Vault decrypt failed: " + e.localizedMessage)
        }
    }

    private fun encryptPickedFile(u: Uri) {
        try {
            val name = contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else "private_file" } ?: "private_file"
            val data = contentResolver.openInputStream(u)?.use { it.readBytes() } ?: error("Cannot read file")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, vaultKey())
            val encrypted = cipher.doFinal(data)
            val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            File(vault, System.currentTimeMillis().toString() + "_" + safe + ".vault").writeBytes(cipher.iv + encrypted)
            say("फाइल encrypted Private Vault में सुरक्षित हो गई।")
        } catch (e: Exception) {
            say("Vault error: " + e.localizedMessage)
        }
    }
    private fun vaultKey():SecretKey{
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val existing=ks.getKey(keyAlias,null) as? SecretKey
        if(existing!=null)return existing
        val kg=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
        kg.init(KeyGenParameterSpec.Builder(keyAlias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
        return kg.generateKey()
    }
    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(req, perms, grants)
        when (req) {
            11 -> if (grants.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) listen() else say("Microphone permission नहीं मिली।")
            32, 33, 34 -> {
                val action = afterImagePermission
                afterImagePermission = null
                if (hasImageAccess()) action?.invoke()
                else say(if (req == 34) "Screenshots access permission नहीं मिली।" else "Photos permission नहीं मिली।")
            }
        }
    }

    override fun onInit(code: Int) {
        if (code == TextToSpeech.SUCCESS) {
            tts.language = Locale.Builder().setLanguage("hi").setRegion("IN").build()
        }
    }

    override fun onDestroy() {
        shizukuStatusHandler.removeCallbacks(shizukuStatusRefresh)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
        runCatching {
            if (shizukuCommandService != null || shizukuBinding) {
                Shizuku.unbindUserService(shizukuServiceArgs, shizukuServiceConnection, true)
            }
        }
        shizukuCommandService = null
        shizukuBinding = false
        pendingShizukuCommands.clear()
        pendingDeleteUris.clear()
        afterImagePermission = null
        authCancellationSignal?.cancel()
        authCancellationSignal = null
        authAction = null
        exportBytes = null
        speech?.destroy()
        if (::tts.isInitialized) tts.shutdown()
        super.onDestroy()
    }
}
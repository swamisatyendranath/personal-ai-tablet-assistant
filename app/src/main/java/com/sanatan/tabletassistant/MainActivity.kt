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
    private var pendingUri: Uri? = null
    private var authAction: (() -> Unit)? = null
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
        }
    }


    private var shizukuCommandService: IShizukuCommandService? = null
    private var shizukuBinding = false
    private val pendingShizukuCommands = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, (Int, String) -> Unit>>()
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        val scroll = ScrollView(this)
        root = LinearLayout(this).apply { orientation = 1; setPadding(28, 32, 28, 40); setBackgroundColor(0xFF10131B.toInt()) }
        scroll.addView(root)
        root.addView(TextView(this).apply { text = "PERSONAL AI TABLET ASSISTANT"; textSize = 23f; setTextColor(0xFFFFD479.toInt()) })
        root.addView(TextView(this).apply { text = "Xiaomi Pad • Hindi voice • Privacy-first"; textSize = 14f; setTextColor(0xFFCCD2DF.toInt()); setPadding(0,8,0,10) })
        shizukuStatusView = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(12, 8, 12, 8)
            isClickable = true
            setOnClickListener { shizukuControl() }
        }
        root.addView(shizukuStatusView, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = (12 * resources.displayMetrics.density).toInt() })
        refreshShizukuStatus()
        status = TextView(this).apply { text = "नमस्ते! सुविधा चुनें या हिंदी में आदेश दें।"; textSize = 16f; setTextColor(-1); setPadding(0,8,0,16) }
        root.addView(status)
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
            text = """\nAndroid दूसरे apps का private cache चुपचाप साफ करने, बिना पुष्टि uninstall करने या launcher की पूरी home-screen व्यवस्था बदलने नहीं देता। Unused-app सूची के लिए Usage Access चाहिए। Duplicate scan केवल पहचानता है; हटाने से पहले Gallery में review करें।"""
            textSize = 12f; setTextColor(0xFFB8C0CE.toInt())
        })
        setContentView(scroll)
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
        if (shizukuCommandService != null) {
            drainShizukuCommands()
        } else if (!shizukuBinding) {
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
                            runShizuku("pm enable --user 0 $pkg") { code, out -> showShizukuResult("Enable system app", code, out) }
                        }
                        system && choice == 1 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
                        !system && choice == 0 -> packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it) } ?: say("App launch नहीं हो सकी।")
                        !system && choice == 1 -> confirmShizukuAction("Force Stop $label?") {
                            runShizuku("am force-stop --user 0 $pkg") { code, out -> showShizukuResult("Force Stop", code, out) }
                        }
                        !system && choice == 2 -> confirmShizukuAction("Disable $label? App इस user के लिए बंद हो जाएगी।") {
                            runShizuku("pm disable-user --user 0 $pkg") { code, out -> showShizukuResult("Disable app", code, out) }
                        }
                        !system && choice == 3 -> confirmShizukuAction("Enable / restore $label?") {
                            runShizuku("pm enable --user 0 $pkg") { code, out -> showShizukuResult("Enable app", code, out) }
                        }
                        !system && choice == 4 -> confirmShizukuAction("Uninstall $label for Android user 0? App data may be removed. This does not delete the APK from the system partition.") {
                            runShizuku("pm uninstall --user 0 $pkg") { code, out -> showShizukuResult("Uninstall app", code, out) }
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
        val text = """RAM total: ${bytes(mi.totalMem)}\nAvailable: ${bytes(mi.availMem)}\nIn use (approx.): ${bytes((mi.totalMem - mi.availMem).coerceAtLeast(0L))}\n\nAndroid स्वयं memory manage करता है। Background processes cleanup से unsaved काम बंद हो सकता है।"""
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

    private fun section(s: String) { root.addView(TextView(this).apply { text=s; textSize=13f; setTextColor(0xFFFFD479.toInt()); setPadding(0,20,0,8) }) }
    private fun button(s: String, f: () -> Unit) { root.addView(Button(this).apply { text=s; isAllCaps=false; textSize=15f; setTextColor(-1); setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF293448.toInt())); setOnClickListener { f() } }) }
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

    private fun managePhotos() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.READ_MEDIA_IMAGES) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.READ_MEDIA_IMAGES), 33); return
        }
        if (android.os.Build.VERSION.SDK_INT < 33 && checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), 32); return
        }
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
        val wrap=LinearLayout(this).apply { orientation=1; setPadding(18,8,18,0) }
        val tools=LinearLayout(this).apply { orientation=0 }
        val list=ListView(this).apply { choiceMode=ListView.CHOICE_MODE_MULTIPLE }
        val adapter=ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, rows.map{it.label})
        list.adapter=adapter
        val selectAll=Button(this).apply { text="Select All"; isAllCaps=false }
        val clear=Button(this).apply { text="Deselect All"; isAllCaps=false }
        tools.addView(selectAll,LinearLayout.LayoutParams(0,-2,1f))
        tools.addView(clear,LinearLayout.LayoutParams(0,-2,1f))
        wrap.addView(tools)
        wrap.addView(TextView(this).apply { text=rows.size.toString()+" photos • चयनित photos ही delete होंगी"; setPadding(8,8,8,8) })
        wrap.addView(list,LinearLayout.LayoutParams(-1,(460 * resources.displayMetrics.density).toInt()))
        val dialog=AlertDialog.Builder(this).setTitle("Photos Manager").setView(wrap)
            .setPositiveButton("Delete selected",null).setNegativeButton("Close",null).create()
        selectAll.setOnClickListener { for(i in rows.indices) list.setItemChecked(i,true) }
        clear.setOnClickListener { for(i in rows.indices) list.setItemChecked(i,false) }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val selected=rows.indices.filter{list.isItemChecked(it)}.map{rows[it].uri}
                if(selected.isEmpty()) { say("पहले photos select करें।"); return@setOnClickListener }
                AlertDialog.Builder(this).setTitle("Confirm bulk delete")
                    .setMessage(selected.size.toString()+" photos delete request Android system को भेजें?")
                    .setPositiveButton("Continue"){_,_->requestPhotoDelete(selected)}
                    .setNegativeButton("Cancel",null).show()
                dialog.dismiss()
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
                if(j==0) startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(a.packageName,a.name))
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
        val msg="RAM total: "+bytes(total)+"\\nAvailable now: "+bytes(available)+"\\nIn use (approx.): "+bytes(used)+"\\n\\nAndroid खुद background processes manage करता है। यह ऐप दूसरे apps के processes जबरन बंद नहीं कर सकती।"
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
        val permission=if(android.os.Build.VERSION.SDK_INT>=33) android.Manifest.permission.READ_MEDIA_IMAGES else android.Manifest.permission.READ_EXTERNAL_STORAGE
        if(checkSelfPermission(permission)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            afterImagePermission={manageScreenshots()}
            requestPermissions(arrayOf(permission),34)
            return
        }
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

    private fun showScreenshotSelection(rows:ArrayList<ScreenshotRow>) {
        if(rows.isEmpty()){say("Screenshot folder में कोई image नहीं मिली।");return}
        val selected=mutableSetOf<Int>()
        val panel=LinearLayout(this).apply{orientation=1;setPadding(12,8,12,0)}
        val controls=LinearLayout(this).apply{orientation=0}
        val select=Button(this).apply{text="Select All";isAllCaps=false}
        val deselect=Button(this).apply{text="Deselect All";isAllCaps=false}
        val mode=Button(this).apply{text="Grid View";isAllCaps=false}
        controls.addView(select,LinearLayout.LayoutParams(0,-2,1f))
        controls.addView(deselect,LinearLayout.LayoutParams(0,-2,1f))
        controls.addView(mode,LinearLayout.LayoutParams(0,-2,1f))
        panel.addView(controls)
        val count=TextView(this).apply{text="0 selected / "+rows.size;setPadding(8,8,8,8)}
        panel.addView(count)
        val list=ListView(this).apply{choiceMode=ListView.CHOICE_MODE_MULTIPLE}
        val grid=GridView(this).apply{numColumns=3;choiceMode=GridView.CHOICE_MODE_MULTIPLE;horizontalSpacing=8;verticalSpacing=8}
        fun thumb(uri:Uri):android.graphics.drawable.Drawable? {
            return try {
                if(android.os.Build.VERSION.SDK_INT>=29) android.graphics.drawable.BitmapDrawable(resources,contentResolver.loadThumbnail(uri,android.util.Size(180,180),null))
                else null
            }catch(_:Exception){null}
        }
        val adapter=object:android.widget.BaseAdapter(){
            override fun getCount()=rows.size
            override fun getItem(position:Int)=rows[position]
            override fun getItemId(position:Int)=position.toLong()
            override fun getView(position:Int,convertView:android.view.View?,parent:android.view.ViewGroup):android.view.View{
                val vertical=parent is GridView
                val box=LinearLayout(this@MainActivity).apply{orientation=if(vertical)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL;gravity=android.view.Gravity.CENTER_VERTICAL;setPadding(8,8,8,8)}
                val image=ImageView(this@MainActivity).apply{layoutParams=LinearLayout.LayoutParams(if(vertical) -1 else (76*resources.displayMetrics.density).toInt(),(76*resources.displayMetrics.density).toInt());scaleType=ImageView.ScaleType.CENTER_CROP;setImageDrawable(thumb(rows[position].uri)?:getDrawable(android.R.drawable.ic_menu_camera))}
                val text=TextView(this@MainActivity).apply{text=rows[position].label;setTextColor(0xFFFFFFFF.toInt());textSize=if(vertical)11f else 13f;setPadding(8,4,8,4)}
                val check=CheckBox(this@MainActivity).apply{isClickable=false;isChecked=selected.contains(position)}
                box.addView(image)
                box.addView(text,if(vertical) LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
                box.addView(check)
                box.setBackgroundColor(if(selected.contains(position))0xFF34445B.toInt() else 0xFF171D28.toInt())
                return box
            }
        }
        list.adapter=adapter;grid.adapter=adapter
        list.setOnItemClickListener{_,_,position,_->if(!selected.add(position))selected.remove(position);count.text=selected.size.toString()+" selected / "+rows.size;adapter.notifyDataSetChanged()}
        grid.setOnItemClickListener{_,_,position,_->if(!selected.add(position))selected.remove(position);count.text=selected.size.toString()+" selected / "+rows.size;adapter.notifyDataSetChanged()}
        panel.addView(list,LinearLayout.LayoutParams(-1,(440*resources.displayMetrics.density).toInt()))
        panel.addView(grid,LinearLayout.LayoutParams(-1,(440*resources.displayMetrics.density).toInt()))
        grid.visibility=android.view.View.GONE
        select.setOnClickListener{selected.clear();selected.addAll(rows.indices);count.text=selected.size.toString()+" selected / "+rows.size;adapter.notifyDataSetChanged()}
        deselect.setOnClickListener{selected.clear();count.text="0 selected / "+rows.size;adapter.notifyDataSetChanged()}
        mode.setOnClickListener{val showGrid=grid.visibility!=android.view.View.VISIBLE;grid.visibility=if(showGrid)android.view.View.VISIBLE else android.view.View.GONE;list.visibility=if(showGrid)android.view.View.GONE else android.view.View.VISIBLE;mode.text=if(showGrid)"List View" else "Grid View"}
        AlertDialog.Builder(this).setTitle("Screenshot Manager").setView(panel)
            .setPositiveButton("Delete selected",null).setNegativeButton("Close",null).create().also{dialog->
                dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                    val chosen=selected.map{rows[it].uri}
                    if(chosen.isEmpty()){say("पहले screenshots select करें।");return@setOnClickListener}
                    AlertDialog.Builder(this).setTitle("Confirm screenshot deletion")
                        .setMessage(chosen.size.toString()+" screenshots delete करने की अनुमति Android से माँगी जाएगी।")
                        .setPositiveButton("Continue"){_,_->requestPhotoDelete(chosen)}
                        .setNegativeButton("Cancel",null).show()
                    dialog.dismiss()
                }}
                dialog.show()
            }
    }

    private fun storageInfo() {
        val s=android.os.StatFs(Environment.getDataDirectory().path)
        val total=s.blockCountLong*s.blockSizeLong
        val free=s.availableBlocksLong*s.blockSizeLong
        val cache=cacheDir.walkTopDown().filter{it.isFile}.sumOf{it.length()}
        val msg="Internal total: "+bytes(total)+"\\nFree: "+bytes(free)+"\\nAssistant cache: "+bytes(cache)+"\\n\\nदूसरे apps का private cache Android manage करता है।"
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
        if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.READ_MEDIA_IMAGES)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.READ_MEDIA_IMAGES),33); return
        }
        if(android.os.Build.VERSION.SDK_INT<33 && checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE),32); return
        }
        say("Photos scan हो रही हैं…")
        Thread {
            try {
                val uri=MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val groups=mutableMapOf<String,MutableList<String>>()
                contentResolver.query(uri,arrayOf(MediaStore.Images.Media._ID,MediaStore.Images.Media.DISPLAY_NAME,MediaStore.Images.Media.SIZE),null,null,null)?.use{c->
                    val idc=c.getColumnIndexOrThrow(MediaStore.Images.Media._ID); val nc=c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME); val zc=c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                    while(c.moveToNext()){
                        val id=c.getLong(idc); val name=c.getString(nc)?:"Image"; val size=c.getLong(zc)
                        if(size<=0) continue
                        val item=Uri.withAppendedPath(uri,id.toString())
                        val hash=contentResolver.openInputStream(item)?.use{input->
                            val md=MessageDigest.getInstance("SHA-256"); val buf=ByteArray(32768)
                            while(true){val n=input.read(buf);if(n<0)break;md.update(buf,0,n)}
                            md.digest().joinToString(""){"%02x".format(it)}
                        }?:continue
                        groups.getOrPut(hash){mutableListOf()}.add(name+" ("+bytes(size)+")")
                    }
                }
                val dup=groups.values.filter{it.size>1}; val extras=dup.sumOf{it.size-1}
                runOnUiThread{
                    val detail=if(dup.isEmpty()) "कोई exact duplicate नहीं मिली।" else "Groups: "+dup.size+"\\nExtra copies: "+extras+"\\n\\n"+dup.take(30).joinToString("\\n\\n"){it.joinToString("\\n")}\n                    AlertDialog.Builder(this).setTitle("Duplicate photo report").setMessage(detail+"\\n\\nGallery में review करके ही delete करें।")
                        .setPositiveButton("Open Gallery"){_,_->openGallery()}.setNegativeButton("Close",null).show()
                    status.text="Scan complete: "+extras+" duplicate copies."
                }
            }catch(e:Exception){runOnUiThread{say("Photo scan error: "+e.localizedMessage)}}
        }.start()
    }
    private fun openGallery(){val i=packageManager.getLaunchIntentForPackage("com.google.android.apps.photos")?:Intent(Intent.ACTION_VIEW,MediaStore.Images.Media.EXTERNAL_CONTENT_URI);startActivity(i)}

    private fun unusedApps() {
        val usm=getSystemService(USAGE_STATS_SERVICE) as UsageStatsManager
        val now=System.currentTimeMillis()
        val stats=usm.queryUsageStats(UsageStatsManager.INTERVAL_YEARLY,now-90L*86400000,now)
        if(stats.isNullOrEmpty()){startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));say("Usage Access दें, फिर Unused apps दोबारा खोलें।");return}
        val last=stats.groupBy{it.packageName}.mapValues{it.value.maxOfOrNull{u->u.lastTimeUsed}?:0L}
        val apps=packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0).distinctBy{it.activityInfo.packageName}
            .filter{it.activityInfo.packageName!=packageName && (last[it.activityInfo.packageName]?:0L)<now-30L*86400000}
        if(apps.isEmpty()){say("कोई unused app नहीं मिला।");return}
        AlertDialog.Builder(this).setTitle("Unused for 30+ days").setItems(apps.map{it.loadLabel(packageManager).toString()}.toTypedArray()){_,i->
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+apps[i].activityInfo.packageName)))
        }.setNegativeButton("Close",null).show()
    }

    private fun showVault() {
        val files=vault.listFiles()?.filter{it.isFile}?: emptyList()
        val labels=files.map{it.name.removeSuffix(".vault")}.toTypedArray()
        AlertDialog.Builder(this).setTitle("Private Vault • Device lock protected").setItems(labels){_,i->verifyDevice{exportVaultFile(files[i])}}
            .setPositiveButton("Add file"){_,_->pickVaultFile()}.setNegativeButton("Close",null).show()
    }
    private fun pickVaultFile(){startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{type="*/*";addCategory(Intent.CATEGORY_OPENABLE)},71)}
    @Deprecated("legacy callback")
    override fun onActivityResult(req:Int,res:Int,data:Intent?){
        super.onActivityResult(req,res,data)
        if(req==71 && res==RESULT_OK){pendingUri=data?.data;if(pendingUri!=null)verifyDevice{encryptPickedFile()}}
        if(req==72 && res==RESULT_OK){authAction?.invoke();authAction=null}
        if(req==73 && res==RESULT_OK){try{val out=data?.data; if(out!=null) contentResolver.openOutputStream(out)?.use{stream->stream.write(exportBytes ?: byteArrayOf())}; say("Vault file चुनी गई जगह पर export हो गई।")}catch(e:Exception){say("Export error: "+e.localizedMessage)}finally{exportBytes=null}}
        if(req==74){pendingDeleteUris.clear(); say(if(res==RESULT_OK) "Android ने selected photos delete कर दीं।" else "Delete cancel हुई।")}
    }
    private fun verifyDevice(done:()->Unit){
        val km=getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        if(!km.isDeviceSecure){AlertDialog.Builder(this).setMessage("Private Vault के लिए पहले device PIN/Pattern/Password लगाएँ।").setPositiveButton("Settings"){_,_->startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))}.setNegativeButton("Cancel",null).show();return}
        authAction=done
        val intent=km.createConfirmDeviceCredentialIntent("Verify device owner","Private Vault में file सुरक्षित करने के लिए")
        if(intent!=null)startActivityForResult(intent,72) else done()
    }
    private fun exportVaultFile(file: File) {
        try {
            val raw=file.readBytes()
            val iv=raw.copyOfRange(0,12)
            val encrypted=raw.copyOfRange(12,raw.size)
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,vaultKey(),javax.crypto.spec.GCMParameterSpec(128,iv))
            exportBytes=cipher.doFinal(encrypted)
            exportName=file.name.removeSuffix(".vault")
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type="application/octet-stream"
                putExtra(Intent.EXTRA_TITLE,exportName)
            },73)
        } catch(e:Exception) { say("Vault decrypt failed: "+e.localizedMessage) }
    }
    private fun encryptPickedFile(){
        try{
            val u=pendingUri?:return
            val name=contentResolver.query(u,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())it.getString(0) else "private_file"}?:"private_file"
            val data=contentResolver.openInputStream(u)?.use{it.readBytes()}?:error("Cannot read file")
            val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,vaultKey())
            val encrypted=cipher.doFinal(data)
            val safe=name.replace(Regex("[^A-Za-z0-9._-]"),"_")
            File(vault,System.currentTimeMillis().toString()+"_"+safe+".vault").writeBytes(cipher.iv+encrypted)
            pendingUri=null;say("फाइल encrypted Private Vault में सुरक्षित हो गई।")
        }catch(e:Exception){say("Vault error: "+e.localizedMessage)}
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
    override fun onRequestPermissionsResult(req:Int,perms:Array<out String>,grants:IntArray){super.onRequestPermissionsResult(req,perms,grants);if(req==34){val action=afterImagePermission;afterImagePermission=null;if(grants.firstOrNull()==android.content.pm.PackageManager.PERMISSION_GRANTED)action?.invoke() else say("Screenshots access permission नहीं मिली।")}else if((req==33 || req==32) && grants.firstOrNull()==android.content.pm.PackageManager.PERMISSION_GRANTED)scanDuplicates() else if(req==33 || req==32)say("Photos permission नहीं मिली।")}
    override fun onInit(code:Int){if(code==TextToSpeech.SUCCESS)tts.language=Locale("hi","IN")}
    override fun onDestroy(){shizukuStatusHandler.removeCallbacks(shizukuStatusRefresh);Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener);speech?.destroy();if(::tts.isInitialized)tts.shutdown();super.onDestroy()}
}

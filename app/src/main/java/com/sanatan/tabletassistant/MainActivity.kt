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
    private val vault by lazy { File(filesDir, "vault").apply { mkdirs() } }
    private val keyAlias = "personal_tablet_vault"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        val scroll = ScrollView(this)
        root = LinearLayout(this).apply { orientation = 1; setPadding(28, 32, 28, 40); setBackgroundColor(0xFF10131B.toInt()) }
        scroll.addView(root)
        root.addView(TextView(this).apply { text = "PERSONAL AI TABLET ASSISTANT"; textSize = 23f; setTextColor(0xFFFFD479.toInt()) })
        root.addView(TextView(this).apply { text = "Xiaomi Pad • Hindi voice • Privacy-first"; textSize = 14f; setTextColor(0xFFCCD2DF.toInt()); setPadding(0,8,0,16) })
        status = TextView(this).apply { text = "नमस्ते! सुविधा चुनें या हिंदी में आदेश दें।"; textSize = 16f; setTextColor(-1); setPadding(0,8,0,16) }
        root.addView(status)
        section("VOICE & DEVICE")
        button("🎙 हिंदी में बोलकर आदेश दें") { listen() }
        button("Accessibility अनुमति सेट करें") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        button("Home / Back / Notifications / Quick Settings") { chooseGlobal() }
        button("Installed apps खोलें / Manage करें") { showApps() }
        button("Home Screen पर app shortcut pin करें") { pinShortcut() }
        section("STORAGE & CLEANUP")
        button("📁 File Manager — folders / downloads / documents") { openFileManager() }
        button("🖼 Photos Manager — Select All / Deselect All / Bulk Delete") { managePhotos() }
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
        root.addView(TextView(this).apply {
            text = "\nAndroid दूसरे apps का private cache चुपचाप साफ करने, बिना पुष्टि uninstall करने या launcher की पूरी home-screen व्यवस्था बदलने नहीं देता। Unused-app सूची के लिए Usage Access चाहिए। Duplicate scan केवल पहचानता है; हटाने से पहले Gallery में review करें।"
            textSize = 12f; setTextColor(0xFFB8C0CE.toInt())
        })
        setContentView(scroll)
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
                    val detail=if(dup.isEmpty()) "कोई exact duplicate नहीं मिली।" else "Groups: "+dup.size+"\nExtra copies: "+extras+"\n\n"+dup.take(30).joinToString("\n\n"){it.joinToString("\n")}
                    AlertDialog.Builder(this).setTitle("Duplicate photo report").setMessage(detail+"\n\nGallery में review करके ही delete करें।")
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
    override fun onRequestPermissionsResult(req:Int,perms:Array<out String>,grants:IntArray){super.onRequestPermissionsResult(req,perms,grants);if((req==33 || req==32) && grants.firstOrNull()==android.content.pm.PackageManager.PERMISSION_GRANTED)scanDuplicates() else if(req==33 || req==32)say("Photos permission नहीं मिली।")}
    override fun onInit(code:Int){if(code==TextToSpeech.SUCCESS)tts.language=Locale("hi","IN")}
    override fun onDestroy(){speech?.destroy();if(::tts.isInitialized)tts.shutdown();super.onDestroy()}
}

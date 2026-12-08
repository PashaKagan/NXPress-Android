package app.nxpress

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.io.File

/** Test shell around the NXPress command line (shipped as libnxpress.so), in the colors of the desktop window. */
class MainActivity : Activity() {
    // the dark palette of the desktop window (frontend/style.css)
    private val bg = Color.parseColor("#101216")
    private val panel = Color.parseColor("#181b21")
    private val raised = Color.parseColor("#1f232a")
    private val line = Color.parseColor("#2c313a")
    private val text = Color.parseColor("#e9ecf1")
    private val muted = Color.parseColor("#98a0ad")
    private val accent = Color.parseColor("#3db7ea")
    private val accentText = Color.parseColor("#061018")
    private val ok = Color.parseColor("#45c27a")
    private val bad = Color.parseColor("#ff6464")

    private lateinit var prefs: SharedPreferences
    private lateinit var inputView: TextView
    private lateinit var keysView: TextView
    private lateinit var outputView: TextView
    private lateinit var levelView: TextView
    private lateinit var levelBar: SeekBar
    private lateinit var accessView: TextView
    private lateinit var accessButton: Button
    private lateinit var log: TextView
    private lateinit var scroll: ScrollView
    private lateinit var compress: Button
    private lateinit var decompress: Button
    private lateinit var stop: Button
    private lateinit var progress: ProgressBar
    @Volatile private var process: Process? = null

    private var input = ""
    private var keys = ""
    private var output = ""
    private var level = 18

    private fun dp(value: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun box(fill: Int, stroke: Int = line, radius: Int = 8) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat(); setStroke(dp(1), stroke)
    }

    private fun button(label: String, filled: Boolean, color: Int = accent, onClick: () -> Unit) = Button(this).apply {
        this.text = label; isAllCaps = false; textSize = 14f; typeface = Typeface.DEFAULT_BOLD
        minHeight = 0; minimumHeight = dp(44); stateListAnimator = null
        setPadding(dp(12), 0, dp(12), 0)
        if (filled) { background = box(color, color); setTextColor(accentText) }
        else { background = box(Color.TRANSPARENT, line); setTextColor(color) }
        setOnClickListener { onClick() }
    }

    private fun card(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = box(panel); setPadding(dp(14), dp(12), dp(14), dp(14))
        views.forEach { addView(it) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
    }

    private fun caption(label: String) = TextView(this).apply {
        this.text = label; setTextColor(muted); textSize = 11.5f; letterSpacing = 0.04f
        setPadding(0, 0, 0, dp(6))
    }

    private fun pathView() = TextView(this).apply {
        setTextColor(text); textSize = 13.5f; setSingleLine(); ellipsize = TextUtils.TruncateAt.MIDDLE
        background = box(raised, line, 6); setPadding(dp(10), dp(11), dp(10), dp(11))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }

    private fun row(path: TextView, vararg buttons: Button) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(path)
        buttons.forEach { b -> addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) }) }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        prefs = getSharedPreferences("nxpress", MODE_PRIVATE)
        val sd = Environment.getExternalStorageDirectory().absolutePath
        input = prefs.getString("input", "$sd/Download") ?: "$sd/Download"
        keys = prefs.getString("keys", "$sd/prod.keys") ?: "$sd/prod.keys"
        output = prefs.getString("output", "$sd/Download/NXPress") ?: "$sd/Download/NXPress"
        level = prefs.getInt("level", 18)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bg); setPadding(dp(14), dp(18), dp(14), dp(10)) }

        // header
        val title = TextView(this).apply {
            this.text = "NXPress"; setTextColor(text); textSize = 24f; typeface = Typeface.DEFAULT_BOLD
        }
        val subtitle = TextView(this).apply { this.text = "NSP and XCI to NSZ and XCZ"; setTextColor(muted); textSize = 12.5f }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(2), 0, 0, dp(12))
            addView(title); addView(subtitle)
        }
        root.addView(header)

        // access
        accessView = TextView(this).apply { textSize = 13f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        accessButton = button("Grant", true) { askAccess() }
        val accessRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(accessView); addView(accessButton)
        }
        root.addView(card(accessRow))

        // files
        inputView = pathView(); keysView = pathView(); outputView = pathView()
        root.addView(card(
            caption("FILES TO WORK ON"),
            row(inputView, button("File", false) { pick(REQ_INPUT_FILE) }, button("Folder", false) { pick(REQ_INPUT_DIR) }),
        ))
        root.addView(card(
            caption("PROD.KEYS"),
            row(keysView, button("Browse", false) { pick(REQ_KEYS) }),
        ))
        root.addView(card(
            caption("OUTPUT FOLDER"),
            row(outputView, button("Browse", false) { pick(REQ_OUTPUT) }),
        ))

        // level
        levelView = TextView(this).apply { setTextColor(accent); textSize = 13f; typeface = Typeface.DEFAULT_BOLD }
        levelBar = SeekBar(this).apply {
            max = 18; progress = level - 1
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) { level = value + 1; showLevel() }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) { prefs.edit().putInt("level", level).apply() }
            })
        }
        val levelHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(caption("COMPRESSION LEVEL").apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
            addView(levelView)
        }
        root.addView(card(levelHead, levelBar))

        // actions
        compress = button("Compress", true) { run("-C") }
        decompress = button("Decompress", false, accent) { run("-D") }
        stop = button("Stop", false, bad) { process?.destroy() }.apply { isEnabled = false; alpha = 0.4f }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val gap = dp(4)
            addView(compress, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f).apply { marginEnd = gap })
            addView(decompress, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f).apply { marginStart = gap; marginEnd = gap })
            addView(stop, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f).apply { marginStart = gap })
        }
        root.addView(actions)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true; visibility = View.INVISIBLE
            indeterminateTintList = android.content.res.ColorStateList.valueOf(accent)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(10); bottomMargin = dp(6) }
        }
        root.addView(progress)

        // log
        log = TextView(this).apply {
            typeface = Typeface.MONOSPACE; textSize = 11f; setTextColor(text); setTextIsSelectable(true)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        scroll = ScrollView(this).apply { background = box(raised); addView(log) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        showAll()
        val ready = File(applicationInfo.nativeLibraryDir, "libnxpress.so").exists()
        append(if (ready) "Ready (${Build.SUPPORTED_ABIS.first()})\n" else "Program missing from this build\n")
    }

    override fun onResume() { super.onResume(); showAccess() }

    private fun showAll() {
        inputView.text = input; keysView.text = keys; outputView.text = output; showLevel(); showAccess()
    }

    private fun showLevel() { levelView.text = "$level" }

    private fun hasAccess() = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    private fun showAccess() {
        val granted = hasAccess()
        accessView.text = if (granted) "All-files access granted" else "All-files access needed to read and write your files"
        accessView.setTextColor(if (granted) ok else muted)
        accessButton.visibility = if (granted) View.GONE else View.VISIBLE
    }

    private fun askAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } else {
            requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
    }

    // pickers

    private fun pick(request: Int) {
        val intent = when (request) {
            REQ_INPUT_DIR, REQ_OUTPUT -> Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            else -> Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }
        }
        startActivityForResult(intent, request)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        val uri = data?.data
        if (result != RESULT_OK || uri == null) return
        val path = pathOf(uri)
        if (path == null) { append("This location cannot be used as a path: $uri\n"); return }
        when (request) {
            REQ_INPUT_FILE, REQ_INPUT_DIR -> { input = path; prefs.edit().putString("input", path).apply() }
            REQ_KEYS -> { keys = path; prefs.edit().putString("keys", path).apply() }
            REQ_OUTPUT -> { output = path; prefs.edit().putString("output", path).apply() }
        }
        showAll()
    }

    /** A file or folder the system picker returned, as the path the program can open (with all-files access). */
    private fun pathOf(uri: Uri): String? {
        val id = try {
            if (DocumentsContract.isTreeUri(uri)) DocumentsContract.getTreeDocumentId(uri) else DocumentsContract.getDocumentId(uri)
        } catch (e: Exception) { return null }
        val authority = uri.authority ?: return null
        if (authority != "com.android.externalstorage.documents") {
            // Downloads provider: raw paths come as "raw:/path"
            return if (id.startsWith("raw:")) id.removePrefix("raw:") else null
        }
        val colon = id.indexOf(':')
        if (colon < 0) return null
        val volume = id.substring(0, colon)
        val rest = id.substring(colon + 1)
        val base = if (volume.equals("primary", true)) Environment.getExternalStorageDirectory().absolutePath else "/storage/$volume"
        return if (rest.isEmpty()) base else "$base/$rest"
    }

    // running

    private fun append(value: String) = runOnUiThread { log.append(value); scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) } }

    private fun busy(on: Boolean) = runOnUiThread {
        compress.isEnabled = !on; decompress.isEnabled = !on
        compress.alpha = if (on) 0.4f else 1f; decompress.alpha = if (on) 0.4f else 1f
        stop.isEnabled = on; stop.alpha = if (on) 1f else 0.4f
        progress.visibility = if (on) View.VISIBLE else View.INVISIBLE
    }

    private fun run(mode: String) {
        if (!hasAccess()) { append("Grant all-files access first.\n"); return }
        val binary = File(applicationInfo.nativeLibraryDir, "libnxpress.so")
        val args = mutableListOf(binary.absolutePath, mode, "--keys", keys, "-o", output, "-l", level.toString(), input)
        busy(true)
        append("\n$ ${args.drop(1).joinToString(" ")}\n")
        Thread {
            val wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nxpress:job")
            wake.acquire(6 * 60 * 60 * 1000L)
            try {
                val builder = ProcessBuilder(args).redirectErrorStream(true)
                builder.environment()["HOME"] = filesDir.absolutePath
                builder.environment()["TMPDIR"] = cacheDir.absolutePath
                val started = builder.start()
                process = started
                started.inputStream.bufferedReader().use { reader ->
                    val buffer = CharArray(2048)
                    while (true) {
                        val read = reader.read(buffer)
                        if (read < 0) break
                        append(String(buffer, 0, read).replace('\r', '\n'))
                    }
                }
                append("\nExit ${started.waitFor()}\n")
            } catch (e: Exception) {
                append("\nFailed: $e\n")
            } finally {
                process = null
                if (wake.isHeld) wake.release()
                busy(false)
            }
        }.start()
    }

    companion object {
        const val REQ_INPUT_FILE = 11
        const val REQ_INPUT_DIR = 12
        const val REQ_KEYS = 13
        const val REQ_OUTPUT = 14
    }
}

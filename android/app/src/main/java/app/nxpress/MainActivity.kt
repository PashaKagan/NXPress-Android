package app.nxpress

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/** Test shell around the NXPress command line (shipped as libnxpress.so). */
class MainActivity : Activity() {
    private lateinit var input: EditText
    private lateinit var keys: EditText
    private lateinit var output: EditText
    private lateinit var level: EditText
    private lateinit var log: TextView
    private lateinit var scroll: ScrollView
    private lateinit var compress: Button
    private lateinit var decompress: Button
    private lateinit var stop: Button
    @Volatile private var process: Process? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 32) }
        fun label(text: String) = TextView(this).apply { this.text = text; textSize = 12f }
        fun field(value: String) = EditText(this).apply {
            setText(value); setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val sd = Environment.getExternalStorageDirectory().absolutePath
        input = field("$sd/Download")
        keys = field("$sd/prod.keys")
        output = field("$sd/Download/NXPress")
        level = field("18").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val perm = Button(this).apply { text = "Grant all-files access"; setOnClickListener { askAccess() } }
        compress = Button(this).apply { text = "Compress"; setOnClickListener { run("-C") } }
        decompress = Button(this).apply { text = "Decompress"; setOnClickListener { run("-D") } }
        stop = Button(this).apply { text = "Stop"; isEnabled = false; setOnClickListener { process?.destroy() } }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(compress, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(decompress, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(stop, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        log = TextView(this).apply { typeface = android.graphics.Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }
        scroll = ScrollView(this).apply { addView(log) }
        root.addView(perm)
        root.addView(label("File or folder (NSP, XCI, NSZ, XCZ)")); root.addView(input)
        root.addView(label("prod.keys")); root.addView(keys)
        root.addView(label("Output folder")); root.addView(output)
        root.addView(label("Level (1-19)")); root.addView(level)
        root.addView(buttons)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        append("NXPress ${File(applicationInfo.nativeLibraryDir, "libnxpress.so").exists().let { if (it) "ready" else "binary missing" }}, ${Build.SUPPORTED_ABIS.joinToString()}\n")
    }

    private fun hasAccess() = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    private fun askAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } else {
            requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
    }

    private fun append(text: String) = runOnUiThread { log.append(text); scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) } }

    private fun busy(on: Boolean) = runOnUiThread {
        compress.isEnabled = !on; decompress.isEnabled = !on; stop.isEnabled = on
    }

    private fun run(mode: String) {
        if (!hasAccess()) { append("Grant all-files access first.\n"); return }
        val binary = File(applicationInfo.nativeLibraryDir, "libnxpress.so")
        val args = mutableListOf(binary.absolutePath, mode,
            "--keys", keys.text.toString(),
            "-o", output.text.toString(),
            "-l", level.text.toString().ifBlank { "18" },
            input.text.toString())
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
                append("\nexit ${started.waitFor()}\n")
            } catch (e: Exception) {
                append("\nfailed: $e\n")
            } finally {
                process = null
                if (wake.isHeld) wake.release()
                busy(false)
            }
        }.start()
    }
}

package app.yt360

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.media.MediaCodecList
import android.os.Build
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.*
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var list: ListView
    private var info: StreamInfo? = null
    private var rows = listOf<VideoStream>()

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) startActivity(
            Intent(this, PlayerActivity::class.java).setData(u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        NewPipe.init(Dl())
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        val p = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(p, p * 2, p, p) }
        input = EditText(this).apply { hint = "Tempel link YouTube 360°"; setSingleLine() }
        val go = Button(this).apply { text = "Cari video"; setOnClickListener { load(input.text.toString().trim()) } }
        val local = Button(this).apply { text = "Putar video 360° dari penyimpanan"; setOnClickListener { pick.launch(arrayOf("video/*")) } }
        status = TextView(this)
        list = ListView(this)
        listOf(input, go, local, status, list).forEach { root.addView(it) }
        setContentView(root)
        list.setOnItemClickListener { _, _, i, _ -> choose(rows[i]) }
        if (intent?.action == Intent.ACTION_SEND)
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { input.setText(it); load(it) }
    }

    // Apakah HP punya dekoder hardware untuk codec + ukuran video ini?
    private fun hwOk(v: VideoStream): Boolean {
        val c = (v.codec ?: "").lowercase()
        val mime = when {
            c.startsWith("avc") -> "video/avc"
            c.startsWith("vp09") || c.startsWith("vp9") -> "video/x-vnd.on2.vp9"
            c.startsWith("av01") -> "video/av01"
            c.startsWith("hev") || c.startsWith("hvc") -> "video/hevc"
            else -> return false
        }
        return try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { ci ->
                if (ci.isEncoder || !ci.isHardwareAccelerated) return@any false
                val t = ci.supportedTypes.firstOrNull { it.equals(mime, true) } ?: return@any false
                ci.getCapabilitiesForType(t).videoCapabilities?.isSizeSupported(v.width, v.height) == true
            }
        } catch (e: Exception) { false }
    }

    private fun cn(c: String?): String {
        val x = (c ?: "").lowercase()
        return when {
            x.startsWith("avc") -> "H.264"
            x.startsWith("vp09") || x.startsWith("vp9") -> "VP9"
            x.startsWith("av01") -> "AV1"
            x.startsWith("hev") || x.startsWith("hvc") -> "H.265"
            else -> x
        }
    }

    private fun load(raw: String) {
        val url = Regex("https?://\\S+").find(raw)?.value ?: raw
        status.text = "Mengambil info..."
        thread {
            try {
                val i = StreamInfo.getInfo(ServiceList.YouTube, url)
                val all = (i.videoOnlyStreams + i.videoStreams).filter { it.format != null }
                    .map { it to hwOk(it) }
                    .sortedWith(compareByDescending<Pair<VideoStream, Boolean>> { it.second }.thenByDescending { it.first.height })
                runOnUiThread {
                    info = i; rows = all.map { it.first }
                    status.text = i.name + "\nPilih yang bertanda ✓ supaya lancar:"
                    list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1,
                        all.map { (v, ok) ->
                            "${v.resolution} • ${v.format!!.suffix} • ${cn(v.codec)} " +
                                (if (ok) "✓ lancar" else "⚠ berat") + (if (v.isVideoOnly) "" else " (ada suara)")
                        })
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Gagal: ${e.message}" }
            }
        }
    }

    private fun audioFor(i: StreamInfo, v: VideoStream): AudioStream? {
        val want = if (v.format?.suffix == "mp4") "m4a" else "webm"
        return i.audioStreams.filter { it.format?.suffix == want }.maxByOrNull { it.averageBitrate }
    }

    private fun choose(v: VideoStream) {
        val i = info ?: return
        val a = if (v.isVideoOnly) audioFor(i, v) else null
        AlertDialog.Builder(this).setTitle(i.name).setItems(arrayOf("▶ Putar 360°", "⬇ Unduh")) { _, w ->
            if (w == 0) startActivity(Intent(this, PlayerActivity::class.java).putExtra("v", v.content).putExtra("a", a?.content))
            else startForegroundService(
                Intent(this, DlService::class.java).putExtra("v", v.content).putExtra("a", a?.content)
                    .putExtra("n", i.name).putExtra("x", v.format!!.suffix)
            )
        }.show()
    }
}

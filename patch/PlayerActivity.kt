package app.yt360

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource

class PlayerActivity : Activity() {
    private lateinit var gl: Sphere360View
    private lateinit var player: ExoPlayer
    private val h = Handler(Looper.getMainLooper())
    private var started = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION

        // Jika dekoder hardware gagal/tidak mendukung, pakai dekoder software
        val rf = DefaultRenderersFactory(this).setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(this, rf).build()
        val v = intent.getStringExtra("v")
        if (v == null) player.setMediaItem(MediaItem.fromUri(intent.data!!)) else {
            val f = DefaultHttpDataSource.Factory().setUserAgent(UA)
            val vs = ProgressiveMediaSource.Factory(f).createMediaSource(MediaItem.fromUri(v))
            val a = intent.getStringExtra("a")
            player.setMediaSource(
                if (a == null) vs else MergingMediaSource(vs, ProgressiveMediaSource.Factory(f).createMediaSource(MediaItem.fromUri(a)))
            )
        }
        player.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                Toast.makeText(this@PlayerActivity, "Gagal memutar: ${e.errorCodeName} ${e.cause?.message ?: ""}", Toast.LENGTH_LONG).show()
            }
            override fun onTracksChanged(t: Tracks) {
                val vid = t.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                if (vid.isNotEmpty() && vid.none { it.isSupported(false) })
                    Toast.makeText(this@PlayerActivity,
                        "Resolusi ini melebihi kemampuan dekoder HP. Memakai dekoder software, bisa patah-patah. Pilih kualitas bertanda ✓ untuk hasil lancar.",
                        Toast.LENGTH_LONG).show()
            }
        })

        gl = Sphere360View(this)
        gl.onSurface = { s ->
            player.setVideoSurface(s)
            if (!started) { started = true; player.prepare(); player.play() }
        }

        val play = Button(this).apply { text = "⏸"; setOnClickListener { if (player.isPlaying) player.pause() else player.play() } }
        val seek = SeekBar(this).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) player.seekTo(p.toLong()) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        val gy = Button(this).apply {
            text = "Gyro: mati"
            setOnClickListener { gl.gyro = !gl.gyro; text = if (gl.gyro) "Gyro: nyala" else "Gyro: mati" }
        }
        val bar = LinearLayout(this).apply {
            setBackgroundColor(0x88000000.toInt()); gravity = Gravity.CENTER_VERTICAL
            addView(play); addView(seek, LinearLayout.LayoutParams(0, -2, 1f)); addView(gy)
        }
        gl.onTap = { bar.visibility = if (bar.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        val root = FrameLayout(this)
        root.addView(gl)
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)

        h.post(object : Runnable {
            override fun run() {
                val d = player.duration
                if (d > 0) { seek.max = d.toInt(); seek.progress = player.currentPosition.toInt() }
                play.text = if (player.isPlaying) "⏸" else "▶"
                h.postDelayed(this, 500)
            }
        })
    }

    override fun onResume() { super.onResume(); gl.onResume() }
    override fun onPause() { super.onPause(); gl.onPause(); player.pause() }
    override fun onDestroy() { super.onDestroy(); h.removeCallbacksAndMessages(null); player.release() }
}

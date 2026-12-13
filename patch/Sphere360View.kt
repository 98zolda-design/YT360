package app.yt360

import android.app.Activity
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Pemutar 360°: panorama / 3D / kubus EAC dipetakan ke bola. Geser = putar, cubit = zoom, tombol di atas = ganti mode. */
class Sphere360View(c: Context) : GLSurfaceView(c), GLSurfaceView.Renderer, SensorEventListener {
    var onSurface: ((Surface) -> Unit)? = null
    var onTap: (() -> Unit)? = null
    var gyro = false
        set(v) { field = v; ref = null; if (v) reg() else sm.unregisterListener(this) }

    private val names = arrayOf("Normal", "3D atas-bawah", "3D kiri-kanan", "Kubus A", "Kubus B", "Mentah")
    @Volatile private var mode = 0
    private var overlay: View? = null
    private val modeBtns = ArrayList<Button>()

    private fun paintButtons() {
        modeBtns.forEachIndexed { i, b ->
            b.setBackgroundColor(if (i == mode) 0xFFFFC107.toInt() else 0xFFDDDDDD.toInt())
            b.setTextColor(0xFF000000.toInt())
        }
    }
    fun setMode(i: Int) { mode = i; post { paintButtons() } }
    fun cycleMode(): String { setMode((mode + 1) % names.size); return names[mode] }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { addOverlay() }
    }

    // Deretan tombol mode di atas layar, dipasang otomatis di induk view ini
    private fun addOverlay() {
        if (overlay != null) return
        val p = parent as? ViewGroup ?: return
        val d = resources.displayMetrics.density
        val pad = (6 * d).toInt()
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(pad, pad, pad, pad) }
        names.forEachIndexed { i, n ->
            val b = Button(context).apply {
                text = n; textSize = 12f; isAllCaps = false; minWidth = 0; minimumWidth = 0
                setOnClickListener { setMode(i) }
            }
            modeBtns.add(b)
            row.addView(b, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, pad, 0) })
        }
        val sv = HorizontalScrollView(context).apply { addView(row); setBackgroundColor(0x66000000) }
        val lp: ViewGroup.LayoutParams =
            if (p is FrameLayout) FrameLayout.LayoutParams(-1, -2, Gravity.TOP) else ViewGroup.LayoutParams(-1, -2)
        p.addView(sv, lp)
        overlay = sv
        paintButtons()
    }

    private val sm = c.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rv: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    @Volatile private var gm = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    @Volatile private var newFrame = false
    private var ref: FloatArray? = null
    private var lastRot = -1
    private var yaw = 0f; private var pitch = 0f; private var fov = 60f; private var aspect = 1f
    private var vw = 1f; private var vh = 1f
    private var tex = 0; private var prog = 0; private var prog2 = 0; private var st: SurfaceTexture? = null
    private var aPos = 0; private var aTex = 0; private var uMvp = 0; private var uSt = 0; private var uScale = 0; private var uOff = 0
    private var a2Pos = 0; private var u2Mvp = 0; private var u2St = 0; private var u2Mode = 0; private var u2Res = 0
    private val stm = FloatArray(16); private val proj = FloatArray(16); private val mvp = FloatArray(16)
    private val t = FloatArray(16); private val view = FloatArray(16)
    private lateinit var vb: FloatBuffer; private lateinit var ib: ShortBuffer; private var nIdx = 0
    private var lx = 0f; private var ly = 0f

    private val sg = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { fov = (fov / d.scaleFactor).coerceIn(30f, 100f); return true }
    })
    private val gd = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onTap?.invoke()
            overlay?.let { it.visibility = if (it.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
            return true
        }
    })

    init {
        setEGLContextClientVersion(2)
        setRenderer(this)
        buildMesh()
    }

    private fun reg() { rv?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) } }
    override fun onResume() { super.onResume(); if (gyro) { ref = null; reg() } }
    override fun onPause() { super.onPause(); sm.unregisterListener(this) }

    private fun buildMesh() {
        val n = 32; val m = 64
        val v = FloatArray((n + 1) * (m + 1) * 5); var k = 0
        for (i in 0..n) {
            val th = PI * i / n
            for (j in 0..m) {
                val ph = 2 * PI * j / m
                v[k++] = (-sin(th) * sin(ph)).toFloat(); v[k++] = cos(th).toFloat(); v[k++] = (sin(th) * cos(ph)).toFloat()
                v[k++] = j.toFloat() / m; v[k++] = 1f - i.toFloat() / n
            }
        }
        val idx = ArrayList<Short>()
        for (i in 0 until n) for (j in 0 until m) {
            val a = i * (m + 1) + j; val b = a + m + 1
            idx += listOf(a, b, a + 1, b, b + 1, a + 1).map { it.toShort() }
        }
        nIdx = idx.size
        vb = ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(v); position(0) }
        ib = ByteBuffer.allocateDirect(nIdx * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply { put(idx.toShortArray()); position(0) }
    }

    private fun sh(type: Int, src: String) = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, src); GLES20.glCompileShader(it) }

    private fun mkProg(vsSrc: String, fsSrc: String): Int {
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, sh(GLES20.GL_VERTEX_SHADER, vsSrc))
        GLES20.glAttachShader(p, sh(GLES20.GL_FRAGMENT_SHADER, fsSrc))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1); GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        return if (ok[0] == 0) 0 else p
    }

    override fun onSurfaceCreated(g: GL10?, c: EGLConfig?) {
        prog = mkProg("""
            uniform mat4 uMvp; uniform mat4 uSt; uniform vec2 uScale; uniform vec2 uOff;
            attribute vec3 aPos; attribute vec2 aTex; varying vec2 vTex;
            void main(){ gl_Position = uMvp*vec4(aPos,1.0); vTex = (uSt*vec4(aTex*uScale+uOff,0.0,1.0)).xy; }""", """
            #extension GL_OES_EGL_image_external : require
            precision mediump float; varying vec2 vTex; uniform samplerExternalOES uTex;
            void main(){ gl_FragColor = texture2D(uTex, vTex); }""")
        aPos = GLES20.glGetAttribLocation(prog, "aPos"); aTex = GLES20.glGetAttribLocation(prog, "aTex")
        uMvp = GLES20.glGetUniformLocation(prog, "uMvp"); uSt = GLES20.glGetUniformLocation(prog, "uSt")
        uScale = GLES20.glGetUniformLocation(prog, "uScale"); uOff = GLES20.glGetUniformLocation(prog, "uOff")

        // Kubus EAC (3x2: kiri/depan/kanan di atas; bawah/belakang/atas di bawah) + mode mentah
        prog2 = mkProg("""
            uniform mat4 uMvp; attribute vec3 aPos; varying vec3 vDir;
            void main(){ gl_Position = uMvp*vec4(aPos,1.0); vDir = aPos; }""", """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec3 vDir;
            uniform samplerExternalOES uTex;
            uniform mat4 uSt;
            uniform float uMode;
            uniform vec2 uRes;
            void main() {
              if (uMode > 1.5) {
                gl_FragColor = texture2D(uTex, (uSt * vec4(gl_FragCoord.xy / uRes, 0.0, 1.0)).xy);
                return;
              }
              vec3 d = vDir;
              vec3 a = abs(d);
              vec2 c = vec2(0.0);
              float col = 1.0; float row = 0.0; float rot = 0.0;
              if (a.z >= a.x && a.z >= a.y) {
                if (d.z < 0.0) { c = vec2(d.x, d.y) / a.z; col = 1.0; row = 0.0; rot = 0.0; }
                else { c = vec2(-d.x, d.y) / a.z; col = 1.0; row = 1.0; rot = -1.0; }
              } else if (a.x >= a.y) {
                if (d.x > 0.0) { c = vec2(d.z, d.y) / a.x; col = 2.0; row = 0.0; rot = 0.0; }
                else { c = vec2(-d.z, d.y) / a.x; col = 0.0; row = 0.0; rot = 0.0; }
              } else {
                if (d.y > 0.0) { c = vec2(d.x, -d.z) / a.y; col = 2.0; row = 1.0; rot = -1.0; }
                else { c = vec2(d.x, -d.z) / a.y; col = 0.0; row = 1.0; rot = 1.0; }
              }
              c = 1.2732395 * atan(c) * 0.996;
              if (uMode > 0.5 && row > 0.5) rot = -rot;
              vec2 s = c;
              if (rot < -0.5) s = vec2(c.y, -c.x);
              else if (rot > 0.5) s = vec2(-c.y, c.x);
              float x = (col + s.x * 0.5 + 0.5) / 3.0;
              float y = ((1.0 - row) + s.y * 0.5 + 0.5) / 2.0;
              gl_FragColor = texture2D(uTex, (uSt * vec4(x, y, 0.0, 1.0)).xy);
            }""")
        if (prog2 != 0) {
            a2Pos = GLES20.glGetAttribLocation(prog2, "aPos")
            u2Mvp = GLES20.glGetUniformLocation(prog2, "uMvp"); u2St = GLES20.glGetUniformLocation(prog2, "uSt")
            u2Mode = GLES20.glGetUniformLocation(prog2, "uMode"); u2Res = GLES20.glGetUniformLocation(prog2, "uRes")
        }

        val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); tex = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        st?.release()
        val s = SurfaceTexture(tex).also { it.setOnFrameAvailableListener { newFrame = true } }
        st = s
        val surface = Surface(s)
        post { onSurface?.invoke(surface) }
    }

    override fun onSurfaceChanged(g: GL10?, w: Int, h: Int) {
        GLES20.glViewport(0, 0, w, h); aspect = w.toFloat() / h; vw = w.toFloat(); vh = h.toFloat()
    }

    override fun onDrawFrame(g: GL10?) {
        if (newFrame) { newFrame = false; st?.updateTexImage(); st?.getTransformMatrix(stm) }
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        Matrix.setIdentityM(t, 0); Matrix.rotateM(t, 0, pitch, 1f, 0f, 0f); Matrix.rotateM(t, 0, yaw, 0f, 1f, 0f)
        if (gyro) Matrix.multiplyMM(view, 0, t, 0, gm, 0) else System.arraycopy(t, 0, view, 0, 16)
        Matrix.perspectiveM(proj, 0, fov, aspect, 0.1f, 10f)
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)
        val m = mode
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        if (m <= 2 || prog2 == 0) {
            GLES20.glUseProgram(prog)
            GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0); GLES20.glUniformMatrix4fv(uSt, 1, false, stm, 0)
            when (m) {
                1 -> { GLES20.glUniform2f(uScale, 1f, 0.5f); GLES20.glUniform2f(uOff, 0f, 0.5f) }   // 3D atas-bawah: mata kiri (atas)
                2 -> { GLES20.glUniform2f(uScale, 0.5f, 1f); GLES20.glUniform2f(uOff, 0f, 0f) }     // 3D kiri-kanan: mata kiri
                else -> { GLES20.glUniform2f(uScale, 1f, 1f); GLES20.glUniform2f(uOff, 0f, 0f) }
            }
            vb.position(0); GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 20, vb); GLES20.glEnableVertexAttribArray(aPos)
            vb.position(3); GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 20, vb); GLES20.glEnableVertexAttribArray(aTex)
        } else {
            GLES20.glUseProgram(prog2)
            GLES20.glUniformMatrix4fv(u2Mvp, 1, false, mvp, 0); GLES20.glUniformMatrix4fv(u2St, 1, false, stm, 0)
            GLES20.glUniform1f(u2Mode, (m - 3).toFloat()); GLES20.glUniform2f(u2Res, vw, vh)
            vb.position(0); GLES20.glVertexAttribPointer(a2Pos, 3, GLES20.GL_FLOAT, false, 20, vb); GLES20.glEnableVertexAttribArray(a2Pos)
        }
        ib.position(0); GLES20.glDrawElements(GLES20.GL_TRIANGLES, nIdx, GLES20.GL_UNSIGNED_SHORT, ib)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        sg.onTouchEvent(e); gd.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> { lx = e.x; ly = e.y }
            MotionEvent.ACTION_MOVE -> if (e.pointerCount == 1 && !sg.isInProgress) {
                val k = fov / height
                yaw -= (e.x - lx) * k; pitch = (pitch - (e.y - ly) * k).coerceIn(-90f, 90f)
                lx = e.x; ly = e.y
            }
        }
        return true
    }

    // Gyro relatif: arah HP saat gyro dinyalakan = arah pandang saat itu
    override fun onSensorChanged(e: SensorEvent) {
        val vals = if (e.values.size > 4) e.values.copyOf(4) else e.values
        val r = FloatArray(16); SensorManager.getRotationMatrixFromVector(r, vals)
        @Suppress("DEPRECATION")
        val rot = (context as Activity).windowManager.defaultDisplay.rotation
        val (ax, ay) = when (rot) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        val d = FloatArray(16); SensorManager.remapCoordinateSystem(r, ax, ay, d)
        if (rot != lastRot) { lastRot = rot; ref = null }
        val r0 = ref ?: d.copyOf().also { ref = it }
        val r0t = FloatArray(16); Matrix.transposeM(r0t, 0, r0, 0)
        val rel = FloatArray(16); Matrix.multiplyMM(rel, 0, d, 0, r0t, 0)
        gm = rel
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}

package com.julianymo.snapline

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Live viewfinder: draws the camera through the recipe LUT, plus grain, shading, zebra and focus peaking. */
class GlPreview @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) :
    GLSurfaceView(ctx, attrs), GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    var onTexture: ((SurfaceTexture) -> Unit)? = null
    /** Average brightness of the raw camera picture (0..1), about three times a second. */
    var onLuma: ((Float) -> Unit)? = null
    /** Clipped fraction (0..1) and a 32-bin brightness histogram, from the same readback. */
    var onStats: ((Float, FloatArray) -> Unit)? = null

    @Volatile var shade = 0f
    @Volatile var grain = 0f
    @Volatile var zebra = true
    @Volatile var peak = false
    @Volatile var peakCol = floatArrayOf(0.23f, 0.89f, 0.48f)
    @Volatile var bufW = 1440
    @Volatile var bufH = 1080
    /** Extra quarter-turns for phones whose camera reports the preview sideways (0..3). */
    @Volatile var rotFix = 0

    private var st: SurfaceTexture? = null
    private var oes = 0
    private var lutTex = 0
    private var prog = 0
    private var lutN = 33
    private val tm = FloatArray(16)
    @Volatile private var lutBuf: ByteBuffer? = null
    @Volatile private var lutDirty = false
    private var hasLut = false
    private var vw = 1
    private var vh = 1
    private var frame = 0
    private lateinit var verts: FloatBuffer
    private var fbo = 0
    private var fboTex = 0
    private val px = ByteBuffer.allocateDirect(32 * 32 * 4).order(ByteOrder.nativeOrder())

    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = false
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setLut(buf: ByteBuffer, n: Int) {
        lutBuf = buf
        lutN = n
        lutDirty = true
        requestRender()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val t = IntArray(2)
        GLES20.glGenTextures(2, t, 0)
        oes = t[0]; lutTex = t[1]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        texParams(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
        texParams(GLES20.GL_TEXTURE_2D)
        hasLut = false
        if (lutBuf != null) lutDirty = true
        prog = link(VS, FS)
        verts = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        verts.put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f))
        verts.position(0)
        val ft = IntArray(1); GLES20.glGenTextures(1, ft, 0); fboTex = ft[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex)
        texParams(GLES20.GL_TEXTURE_2D)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 32, 32, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        val fb = IntArray(1); GLES20.glGenFramebuffers(1, fb, 0); fbo = fb[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTex, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        val s = SurfaceTexture(oes)
        s.setOnFrameAvailableListener(this)
        st?.release()
        st = s
        post { onTexture?.invoke(s) }
    }

    private fun texParams(target: Int) {
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        vw = width; vh = height
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val s = st ?: return
        try { s.updateTexImage() } catch (e: Exception) { return }
        s.getTransformMatrix(tm)
        if (lutDirty) {
            val b = lutBuf
            if (b != null) {
                b.position(0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, lutN * lutN, lutN, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, b)
                hasLut = true
            }
            lutDirty = false
        }
        frame++
        if (frame % 10 == 0 && (onLuma != null || onStats != null)) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glViewport(0, 0, 32, 32)
            draw(false, 32, 32)
            px.position(0)
            GLES20.glReadPixels(0, 0, 32, 32, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, vw, vh)
            var sum = 0f
            var clip = 0
            val hist = FloatArray(32)
            for (i in 0 until 1024) {
                val r = px.get(i * 4).toInt() and 255
                val g = px.get(i * 4 + 1).toInt() and 255
                val bl = px.get(i * 4 + 2).toInt() and 255
                val l = (0.299f * r + 0.587f * g + 0.114f * bl) / 255f
                sum += l
                if (maxOf(r, g, bl) >= 248) clip++
                hist[(l * 31.99f).toInt().coerceIn(0, 31)] += 1f
            }
            val mean = sum / 1024f
            val clipFrac = clip / 1024f
            post { onLuma?.invoke(mean); onStats?.invoke(clipFrac, hist) }
        }
        draw(true, vw, vh)
    }

    private fun draw(full: Boolean, w: Int, h: Int) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(prog)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uCam"), 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uLut"), 1)

        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uTexM"), 1, false, tm, 0)
        val a = Math.toRadians(rotFix * 90.0)
        val c = Math.cos(a).toFloat(); val sn = Math.sin(a).toFloat()
        GLES20.glUniformMatrix2fv(GLES20.glGetUniformLocation(prog, "uRot"), 1, false, floatArrayOf(c, sn, -sn, c), 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uN"), lutN.toFloat())
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uUseLut"), if (hasLut && full) 1f else 0f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uShade"), if (full) shade else 0f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uGrain"), if (full) grain else 0f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uZebra"), if (zebra && full) 1f else 0f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uPeak"), if (peak && full) 1f else 0f)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uPeakCol"), peakCol[0], peakCol[1], peakCol[2])
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uTexel"), 1f / bufW, 1f / bufH)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uView"), w.toFloat(), h.toFloat())
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uTime"), (frame % 97).toFloat())

        val aPos = GLES20.glGetAttribLocation(prog, "aPos")
        val aTex = GLES20.glGetAttribLocation(prog, "aTex")
        verts.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, verts)
        GLES20.glEnableVertexAttribArray(aPos)
        verts.position(2)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, verts)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) { requestRender() }

    private fun compile(type: Int, src: String): Int {
        val sh = GLES20.glCreateShader(type)
        GLES20.glShaderSource(sh, src)
        GLES20.glCompileShader(sh)
        return sh
    }

    private fun link(vs: String, fs: String): Int {
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        return p
    }

    companion object {
        private const val VS = """
attribute vec2 aPos;
attribute vec2 aTex;
uniform mat4 uTexM;
uniform mat2 uRot;
varying vec2 vTex;
void main() {
  gl_Position = vec4(aPos, 0.0, 1.0);
  vec2 t = uRot * (aTex - 0.5) + 0.5;
  vTex = (uTexM * vec4(t, 0.0, 1.0)).xy;
}
"""
        private const val FS = """#extension GL_OES_EGL_image_external : require
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform samplerExternalOES uCam;
uniform sampler2D uLut;
uniform float uN;
uniform float uUseLut;
uniform float uShade;
uniform float uGrain;
uniform float uZebra;
uniform float uPeak;
uniform vec3 uPeakCol;
uniform vec2 uTexel;
uniform vec2 uView;
uniform float uTime;
varying vec2 vTex;

vec3 lut(vec3 c) {
  float n = uN;
  c = clamp(c, 0.0, 1.0);
  float b = c.b * (n - 1.0);
  float b0 = floor(b);
  float b1 = min(b0 + 1.0, n - 1.0);
  float f = b - b0;
  float x = (c.r * (n - 1.0) + 0.5) / (n * n);
  float y = (c.g * (n - 1.0) + 0.5) / n;
  vec3 c0 = texture2D(uLut, vec2(x + b0 / n, y)).rgb;
  vec3 c1 = texture2D(uLut, vec2(x + b1 / n, y)).rgb;
  return mix(c0, c1, f);
}

float rnd(vec2 p) {
  return fract(sin(dot(p, vec2(12.9898, 78.233)) + uTime * 0.731) * 43758.5453);
}

void main() {
  vec3 src = texture2D(uCam, vTex).rgb;
  vec3 c = uUseLut > 0.5 ? lut(src) : src;
  vec2 q = gl_FragCoord.xy / uView - 0.5;
  float d2 = dot(q, q) * 2.0;
  c *= 1.0 - uShade * d2 * 1.6;
  c += (rnd(gl_FragCoord.xy) - 0.5) * uGrain * 2.0;
  if (uPeak > 0.5) {
    vec3 w = vec3(0.299, 0.587, 0.114);
    float l = dot(src, w);
    float lx = dot(texture2D(uCam, vTex + vec2(uTexel.x * 2.0, 0.0)).rgb, w);
    float ly = dot(texture2D(uCam, vTex + vec2(0.0, uTexel.y * 2.0)).rgb, w);
    if (abs(lx - l) + abs(ly - l) > 0.14) c = uPeakCol;
  }
  if (uZebra > 0.5) {
    float m = max(max(src.r, src.g), src.b);
    if (m > 0.97 && mod(gl_FragCoord.x + gl_FragCoord.y, 12.0) < 6.0) c = vec3(0.0);
  }
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""
    }
}

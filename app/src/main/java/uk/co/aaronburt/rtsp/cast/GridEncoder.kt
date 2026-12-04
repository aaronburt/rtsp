package uk.co.aaronburt.rtsp.cast

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import uk.co.aaronburt.rtsp.player.FrameSize

private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
private const val FRAME_RATE = 15
private const val KEY_FRAME_INTERVAL_S = 1
private const val GAP_PX = 4
private const val LABEL_MARGIN_PX = 12
private const val EGL_RECORDABLE_ANDROID = 0x3142
private const val START_TIMEOUT_S = 10L

/** Picture sizes to try, best first, with the bit rate for each. Some phones cannot encode 1080p. */
private val SIZES = listOf(Triple(1920, 1080, 6_000_000), Triple(1280, 720, 3_500_000))

private const val VERTEX_SHADER = """
attribute vec4 aPosition;
attribute vec4 aTexCoord;
uniform mat4 uTexMatrix;
varying vec2 vTexCoord;
void main() {
    gl_Position = aPosition;
    vTexCoord = (uTexMatrix * aTexCoord).xy;
}
"""

private const val VIDEO_FRAGMENT_SHADER = """
#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vTexCoord;
uniform samplerExternalOES sTexture;
void main() {
    gl_FragColor = texture2D(sTexture, vTexCoord);
}
"""

private const val LABEL_FRAGMENT_SHADER = """
precision mediump float;
varying vec2 vTexCoord;
uniform sampler2D sTexture;
void main() {
    gl_FragColor = texture2D(sTexture, vTexCoord);
}
"""

/**
 * Draws several cameras side by side and encodes the result as one H.264 video for [stream], so that a
 * TV, which can only play one video, can show the multiview grid.
 *
 * Each camera's player draws into one of the surfaces [start] returns. A frame of the grid is drawn and
 * encoded [FRAME_RATE] times a second whether or not the cameras have new frames, so the TV keeps playing
 * while a camera reconnects. Decoding every camera and encoding the grid is what makes multiview casting
 * much heavier on battery and CPU than casting one camera, which is only repackaged.
 *
 * All drawing and encoding runs on its own thread.
 */
class GridEncoder(
    private val grid: CastGrid,
    /** Camera names drawn in each tile's corner, null for none. */
    private val labels: List<String?>,
    private val stream: CastStream,
    private val onError: (String) -> Unit,
) {
    private val thread = HandlerThread("cast-grid")
    private lateinit var handler: Handler

    // Everything below belongs to the encoder thread.
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var width = 0
    private var height = 0
    private var videoProgram = 0
    private var labelProgram = 0
    private val tiles = mutableListOf<Tile>()
    private val bufferInfo = MediaCodec.BufferInfo()
    private var nextFrameAt = 0L
    private var stopped = false

    private val quad: FloatBuffer = floatBuffer(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val texCoords: FloatBuffer = floatBuffer(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
    private val labelMatrix = FloatArray(16).also {
        // Bitmaps are uploaded top row first, so flip them the right way up.
        Matrix.setIdentityM(it, 0)
        Matrix.translateM(it, 0, 0f, 1f, 0f)
        Matrix.scaleM(it, 0, 1f, -1f, 1f)
    }

    private class Tile(val texture: Int, val surfaceTexture: SurfaceTexture, val surface: Surface) {
        val matrix = FloatArray(16)
        var fresh = false
        var hasFrame = false
        var size: FrameSize? = null
        var labelTexture = 0
        var labelWidth = 0
        var labelHeight = 0
    }

    private val tick = object : Runnable {
        override fun run() {
            if (stopped) return
            try {
                drawFrame()
                drain()
            } catch (e: Exception) {
                stopped = true
                onError(e.message ?: e.javaClass.simpleName)
                return
            }
            val interval = 1_000L / FRAME_RATE
            val now = SystemClock.uptimeMillis()
            nextFrameAt = if (nextFrameAt + interval < now) now + interval else nextFrameAt + interval
            handler.postAtTime(this, nextFrameAt)
        }
    }

    /** Starts encoding and returns one surface for each tile, in the grid's order. Throws if the phone cannot encode. */
    fun start(): List<Surface> {
        thread.start()
        handler = Handler(thread.looper)
        val setUp = FutureTask { setUp() }
        handler.post(setUp)
        val surfaces = try {
            setUp.get(START_TIMEOUT_S, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
        nextFrameAt = SystemClock.uptimeMillis()
        handler.post(tick)
        return surfaces
    }

    /** Tells the grid a camera's picture size, so it can be drawn without stretching. */
    fun setVideoSize(index: Int, size: FrameSize) {
        handler.post { tiles.getOrNull(index)?.size = size }
    }

    /** Stops encoding. Release the players drawing into the tile surfaces first. */
    fun release() {
        if (!thread.isAlive) return
        handler.post {
            stopped = true
            tearDown()
        }
        thread.quitSafely()
    }

    private fun setUp(): List<Surface> {
        try {
            startCodec()
            startEgl()
            videoProgram = program(VERTEX_SHADER, VIDEO_FRAGMENT_SHADER)
            labelProgram = program(VERTEX_SHADER, LABEL_FRAGMENT_SHADER)
            repeat(grid.columns * grid.rows) { index ->
                val texture = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                val surfaceTexture = SurfaceTexture(texture)
                val tile = Tile(texture, surfaceTexture, Surface(surfaceTexture))
                surfaceTexture.setOnFrameAvailableListener({ tile.fresh = true }, handler)
                labels.getOrNull(index)?.let { makeLabel(tile, it) }
                tiles += tile
            }
            return tiles.map { it.surface }
        } catch (e: Exception) {
            tearDown()
            throw e
        }
    }

    private fun startCodec() {
        var lastError: Exception? = null
        for ((w, h, bitRate) in SIZES) {
            val format = MediaFormat.createVideoFormat(MIME, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, KEY_FRAME_INTERVAL_S)
            }
            val created = MediaCodec.createEncoderByType(MIME)
            try {
                created.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                inputSurface = created.createInputSurface()
                created.start()
                codec = created
                width = w
                height = h
                return
            } catch (e: Exception) {
                lastError = e
                inputSurface?.release()
                inputSurface = null
                created.release()
            }
        }
        throw IllegalStateException("this phone cannot encode video for the TV", lastError)
    }

    private fun startEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL unavailable" }
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) { "no EGL config" }
        context = EGL14.eglCreateContext(
            display,
            configs[0],
            EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
            0,
        )
        check(context != EGL14.EGL_NO_CONTEXT) { "no EGL context" }
        eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], inputSurface, intArrayOf(EGL14.EGL_NONE), 0)
        check(eglSurface != EGL14.EGL_NO_SURFACE) { "no EGL surface" }
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent failed" }
    }

    private fun makeLabel(tile: Tile, text: String) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = height / 36f
            typeface = Typeface.DEFAULT_BOLD
        }
        val padX = paint.textSize * 0.6f
        val padY = paint.textSize * 0.35f
        val labelWidth = (paint.measureText(text) + padX * 2).toInt().coerceAtLeast(1)
        val labelHeight = (paint.fontSpacing + padY * 2).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(labelWidth, labelHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 0, 0, 0) }
        val radius = labelHeight / 4f
        canvas.drawRoundRect(RectF(0f, 0f, labelWidth.toFloat(), labelHeight.toFloat()), radius, radius, background)
        canvas.drawText(text, padX, padY - paint.ascent(), paint)
        val texture = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        // Premultiplied alpha, as Android bitmaps are, so blend with GL_ONE.
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        bitmap.recycle()
        tile.labelTexture = texture
        tile.labelWidth = labelWidth
        tile.labelHeight = labelHeight
    }

    private fun drawFrame() {
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        tiles.forEachIndexed { index, tile ->
            if (tile.fresh) {
                tile.fresh = false
                tile.surfaceTexture.updateTexImage()
                tile.surfaceTexture.getTransformMatrix(tile.matrix)
                tile.hasFrame = true
            }
            val cell = GridGeometry.cell(index, grid.columns, grid.rows, width, height, GAP_PX)
            // A dark cell shows where a camera goes while it connects, or if it is offline.
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
            scissor(cell)
            GLES20.glClearColor(0.07f, 0.07f, 0.08f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            if (tile.hasFrame) {
                val size = tile.size
                val video = GridGeometry.fit(cell, size?.width ?: 0, size?.height ?: 0, size?.pixelRatio ?: 1f)
                viewport(video)
                draw(videoProgram, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tile.texture, tile.matrix)
            }
            if (tile.labelTexture != 0 && index < labels.size) {
                val label = PixelRect(
                    cell.x + LABEL_MARGIN_PX,
                    cell.y + LABEL_MARGIN_PX,
                    tile.labelWidth.coerceAtMost(cell.width - LABEL_MARGIN_PX * 2),
                    tile.labelHeight.coerceAtMost(cell.height - LABEL_MARGIN_PX * 2),
                )
                if (label.width > 0 && label.height > 0) {
                    GLES20.glEnable(GLES20.GL_BLEND)
                    GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                    viewport(label)
                    draw(labelProgram, GLES20.GL_TEXTURE_2D, tile.labelTexture, labelMatrix)
                    GLES20.glDisable(GLES20.GL_BLEND)
                }
            }
        }
        EGLExt.eglPresentationTimeANDROID(display, eglSurface, System.nanoTime())
        EGL14.eglSwapBuffers(display, eglSurface)
    }

    // GL measures from the bottom left; the grid from the top left.
    private fun viewport(rect: PixelRect) = GLES20.glViewport(rect.x, height - rect.y - rect.height, rect.width, rect.height)

    private fun scissor(rect: PixelRect) = GLES20.glScissor(rect.x, height - rect.y - rect.height, rect.width, rect.height)

    private fun draw(program: Int, target: Int, texture: Int, matrix: FloatArray) {
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, texture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "sTexture"), 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTexMatrix"), 1, false, matrix, 0)
        val position = GLES20.glGetAttribLocation(program, "aPosition")
        val coord = GLES20.glGetAttribLocation(program, "aTexCoord")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glEnableVertexAttribArray(coord)
        GLES20.glVertexAttribPointer(coord, 2, GLES20.GL_FLOAT, false, 0, texCoords)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(position)
        GLES20.glDisableVertexAttribArray(coord)
    }

    /** Hands everything the encoder has finished to [stream]. */
    private fun drain() {
        val encoder = codec ?: return
        while (true) {
            val index = encoder.dequeueOutputBuffer(bufferInfo, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = encoder.outputFormat
                    val parameterSets = listOf("csd-0", "csd-1").mapNotNull { key ->
                        format.getByteBuffer(key)?.let { buffer -> ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) } }
                    }
                    stream.setFormat(VideoCodec.H264, parameterSets)
                }
                index >= 0 -> {
                    val buffer = encoder.getOutputBuffer(index)
                    val config = bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buffer != null && !config && bufferInfo.size > 0) {
                        buffer.position(bufferInfo.offset)
                        buffer.limit(bufferInfo.offset + bufferInfo.size)
                        val bytes = ByteArray(bufferInfo.size)
                        buffer.get(bytes)
                        val keyFrame = bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        stream.frame(bytes, bufferInfo.presentationTimeUs, keyFrame)
                    }
                    encoder.releaseOutputBuffer(index, false)
                }
            }
        }
    }

    private fun tearDown() {
        tiles.forEach { tile ->
            tile.surface.release()
            tile.surfaceTexture.release()
            if (display != EGL14.EGL_NO_DISPLAY) {
                GLES20.glDeleteTextures(2, intArrayOf(tile.texture, tile.labelTexture), 0)
            }
        }
        tiles.clear()
        if (display != EGL14.EGL_NO_DISPLAY) {
            if (videoProgram != 0) GLES20.glDeleteProgram(videoProgram)
            if (labelProgram != 0) GLES20.glDeleteProgram(labelProgram)
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
        }
        display = EGL14.EGL_NO_DISPLAY
        context = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
        codec?.let { encoder ->
            runCatching { encoder.stop() }
            encoder.release()
        }
        codec = null
        inputSurface?.release()
        inputSurface = null
    }

    private fun program(vertexSource: String, fragmentSource: String): Int {
        val vertex = shader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragment = shader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertex)
        GLES20.glAttachShader(program, fragment)
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        GLES20.glDeleteShader(vertex)
        GLES20.glDeleteShader(fragment)
        if (linked[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw IllegalStateException("could not link shaders: $log")
        }
        return program
    }

    private fun shader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("could not compile shader: $log")
        }
        return shader
    }

    private fun floatBuffer(vararg values: Float): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(values)
            position(0)
        }
}

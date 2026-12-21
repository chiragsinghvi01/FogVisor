package com.fogvisor.app

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class FogRenderer(
    private val onSurfaceReady: (Surface) -> Unit,
    private val requestRender: () -> Unit
) : GLSurfaceView.Renderer {

    @Volatile var dehazeStrength: Float = 0.65f
    @Volatile var lowLightBoost: Float = 0.30f
    @Volatile var splitScreen: Boolean = false

    @Volatile private var pendingCaptureCallback: ((Bitmap) -> Unit)? = null

    private var viewportWidth = 1080
    private var viewportHeight = 1920
    private var textureId = 0
    private var programId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private val stMatrix = FloatArray(16)

    private val vertexData = floatArrayOf(
        -1f, -1f, 0f, 0f,
         1f, -1f, 1f, 0f,
        -1f,  1f, 0f, 1f,
         1f,  1f, 1f, 1f
    )

    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(vertexData.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .put(vertexData).apply { position(0) }

    fun captureNextFrame(callback: (Bitmap) -> Unit) {
        pendingCaptureCallback = callback
        requestRender()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        programId = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        textureId = textures[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE
        )

        surfaceTexture = SurfaceTexture(textureId).apply {
            setOnFrameAvailableListener { requestRender() }
        }
        onSurfaceReady(Surface(surfaceTexture))
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width
        viewportHeight = height
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = surfaceTexture ?: return
        st.updateTexImage()
        st.getTransformMatrix(stMatrix)

        GLES30.glUseProgram(programId)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(programId, "uSTMatrix"),
            1, false, stMatrix, 0
        )
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uDehaze"), dehazeStrength)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uBoost"), lowLightBoost)
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(programId, "uSplit"),
            if (splitScreen) 1 else 0
        )

        vertexBuffer.position(0)
        val posLoc = GLES30.glGetAttribLocation(programId, "aPosition")
        GLES30.glEnableVertexAttribArray(posLoc)
        GLES30.glVertexAttribPointer(posLoc, 2, GLES30.GL_FLOAT, false, 16, vertexBuffer)

        vertexBuffer.position(2)
        val texLoc = GLES30.glGetAttribLocation(programId, "aTexCoord")
        GLES30.glEnableVertexAttribArray(texLoc)
        GLES30.glVertexAttribPointer(texLoc, 2, GLES30.GL_FLOAT, false, 16, vertexBuffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        val callback = pendingCaptureCallback
        if (callback != null) {
            pendingCaptureCallback = null
            val bitmap = readPixelsToBitmap(viewportWidth, viewportHeight)
            callback(bitmap)
        }
    }

    private fun readPixelsToBitmap(w: Int, h: Int): Bitmap {
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        val pixels = IntArray(w * h)
        buf.asIntBuffer().get(pixels)

        // Flip vertically from OpenGL bottom-left origin to Android top-left
        val flipped = IntArray(w * h)
        for (y in 0 until h) {
            val srcOffset = y * w
            val dstOffset = (h - 1 - y) * w
            for (x in 0 until w) {
                val rgba = pixels[srcOffset + x]
                val r = rgba and 0xFF
                val g = (rgba ushr 8) and 0xFF
                val b = (rgba ushr 16) and 0xFF
                val a = (rgba ushr 24) and 0xFF
                flipped[dstOffset + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(flipped, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun createProgram(vSrc: String, fSrc: String): Int {
        fun compile(type: Int, src: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, src)
            GLES30.glCompileShader(shader)
            return shader
        }
        return GLES30.glCreateProgram().also {
            GLES30.glAttachShader(it, compile(GLES30.GL_VERTEX_SHADER, vSrc))
            GLES30.glAttachShader(it, compile(GLES30.GL_FRAGMENT_SHADER, fSrc))
            GLES30.glLinkProgram(it)
        }
    }

    companion object {
        private const val VERTEX_SHADER = """
            #version 300 es
            in vec4 aPosition;
            in vec2 aTexCoord;
            uniform mat4 uSTMatrix;
            out vec2 vTexCoord;
            out vec2 vScreenCoord;
            void main() {
                gl_Position = aPosition;
                vScreenCoord = aTexCoord;
                vTexCoord = (uSTMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision mediump float;

            in vec2 vTexCoord;
            in vec2 vScreenCoord;
            uniform samplerExternalOES sTexture;
            uniform float uDehaze;
            uniform float uBoost;
            uniform int uSplit;
            out vec4 fragColor;

            void main() {
                vec3 orig = texture(sTexture, vTexCoord).rgb;

                // Split-screen comparison (Left = Raw | Right = FogVisor)
                if (uSplit == 1) {
                    if (abs(vScreenCoord.x - 0.5) < 0.0025) {
                        fragColor = vec4(1.0, 0.835, 0.0, 1.0); // One UI Yellow divider
                        return;
                    }
                    if (vScreenCoord.x < 0.5) {
                        fragColor = vec4(orig, 1.0);
                        return;
                    }
                }

                if (uDehaze <= 0.01 && uBoost <= 0.01) {
                    fragColor = vec4(orig, 1.0);
                    return;
                }

                // 1. Local neighborhood average for haze estimation & unsharp mask
                vec2 px = vec2(0.0025, 0.0025);
                vec3 blur = (
                    texture(sTexture, vTexCoord + vec2( px.x,  px.y)).rgb +
                    texture(sTexture, vTexCoord + vec2(-px.x,  px.y)).rgb +
                    texture(sTexture, vTexCoord + vec2( px.x, -px.y)).rgb +
                    texture(sTexture, vTexCoord + vec2(-px.x, -px.y)).rgb
                ) * 0.25;

                // 2. Dark Channel Prior approximation (strips bright fog veil)
                float darkChannel = min(min(blur.r, blur.g), blur.b);
                float atmosphericLight = 0.92;
                float transmission = max(1.0 - (uDehaze * 0.85 * darkChannel / atmosphericLight), 0.22);
                vec3 dehazed = (orig - atmosphericLight) / transmission + atmosphericLight;
                dehazed = clamp(dehazed, 0.0, 1.0);

                // 3. Low-light shadow lift (preserves bright headlights)
                float luma = dot(dehazed, vec3(0.299, 0.587, 0.114));
                float lift = uBoost * (1.0 - luma) * (1.0 - luma) * 0.58;
                vec3 boosted = clamp(dehazed + vec3(lift), 0.0, 1.0);

                // 4. Edge sharpening for lane markings, guardrails, and tail lights
                vec3 sharpened = clamp(boosted + (orig - blur) * (0.48 * uDehaze), 0.0, 1.0);

                // 5. Contrast & saturation recovery
                float finalLuma = dot(sharpened, vec3(0.299, 0.587, 0.114));
                vec3 finalColor = mix(vec3(finalLuma), sharpened, 1.0 + 0.28 * uDehaze);

                fragColor = vec4(clamp(finalColor, 0.0, 1.0), 1.0);
            }
        """
    }
}

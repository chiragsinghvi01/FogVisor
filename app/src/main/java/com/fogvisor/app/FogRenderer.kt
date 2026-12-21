package com.fogvisor.app

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.min

class FogRenderer(
    private val onSurfaceTextureReady: (SurfaceTexture) -> Unit,
    private val requestRender: () -> Unit
) : GLSurfaceView.Renderer {

    @Volatile var dehazeStrength: Float = 0.65f
    @Volatile var lowLightBoost: Float = 0.25f
    @Volatile var contrastBoost: Float = 0.15f
    @Volatile var splitScreen: Boolean = false
    @Volatile var fitInsideViewport: Boolean = false // true for 3:4 letterbox, false for full-bleed center-crop

    @Volatile private var cameraWidth: Int = 1920
    @Volatile private var cameraHeight: Int = 1080
    @Volatile private var viewportWidth: Int = 1080
    @Volatile private var viewportHeight: Int = 2340

    private var textureId = 0
    private var programId = 0
    @Volatile private var surfaceTexture: SurfaceTexture? = null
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

    fun setCameraInputSize(width: Int, height: Int) {
        cameraWidth = width
        cameraHeight = height
        requestRender()
    }

    fun getCurrentSurfaceTexture(): SurfaceTexture? = surfaceTexture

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

        val st = SurfaceTexture(textureId).apply {
            setOnFrameAvailableListener { requestRender() }
        }
        surfaceTexture = st
        onSurfaceTextureReady(st)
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

        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        // Compute distortion-free aspect ratio scale (portrait display vs rotated camera sensor)
        val rotCamW = min(cameraWidth, cameraHeight).toFloat()
        val rotCamH = max(cameraWidth, cameraHeight).toFloat()
        val camAspect = if (rotCamH > 0f) rotCamW / rotCamH else 0.75f
        val viewAspect = if (viewportHeight > 0) viewportWidth.toFloat() / viewportHeight.toFloat() else 0.46f

        val scaleX: Float
        val scaleY: Float
        if (fitInsideViewport) {
            // Fit inside (like One UI 3:4 viewfinder with clean black bars)
            if (camAspect > viewAspect) {
                scaleX = 1.0f
                scaleY = viewAspect / camAspect
            } else {
                scaleX = camAspect / viewAspect
                scaleY = 1.0f
            }
        } else {
            // Center-crop (like One UI Full / 9:16 viewfinder)
            if (camAspect > viewAspect) {
                scaleX = camAspect / viewAspect
                scaleY = 1.0f
            } else {
                scaleX = 1.0f
                scaleY = viewAspect / camAspect
            }
        }

        GLES30.glUseProgram(programId)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(programId, "uSTMatrix"),
            1, false, stMatrix, 0
        )
        GLES30.glUniform2f(GLES30.glGetUniformLocation(programId, "uScale"), scaleX, scaleY)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uDehaze"), dehazeStrength)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uBoost"), lowLightBoost)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uContrast"), contrastBoost)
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
            uniform vec2 uScale;
            out vec2 vTexCoord;
            out vec2 vScreenCoord;
            void main() {
                gl_Position = vec4(aPosition.x * uScale.x, aPosition.y * uScale.y, 0.0, 1.0);
                vScreenCoord = aTexCoord;
                vTexCoord = (uSTMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;

            in vec2 vTexCoord;
            in vec2 vScreenCoord;
            uniform samplerExternalOES sTexture;
            uniform float uDehaze;
            uniform float uBoost;
            uniform float uContrast;
            uniform int uSplit;
            out vec4 fragColor;

            void main() {
                vec3 orig = texture(sTexture, vTexCoord).rgb;

                // Split-screen comparison (Left = Native | Right = FogVisor)
                if (uSplit == 1) {
                    if (abs(vScreenCoord.x - 0.5) < 0.002) {
                        fragColor = vec4(1.0, 0.835, 0.0, 1.0);
                        return;
                    }
                    if (vScreenCoord.x < 0.5) {
                        fragColor = vec4(orig, 1.0);
                        return;
                    }
                }

                if (uDehaze <= 0.01 && uBoost <= 0.01 && uContrast <= 0.01) {
                    fragColor = vec4(orig, 1.0);
                    return;
                }

                // Local blur for haze estimation & unsharp mask
                vec2 px = vec2(0.0018, 0.0018);
                vec3 blur = (
                    texture(sTexture, vTexCoord + vec2( px.x,  px.y)).rgb +
                    texture(sTexture, vTexCoord + vec2(-px.x,  px.y)).rgb +
                    texture(sTexture, vTexCoord + vec2( px.x, -px.y)).rgb +
                    texture(sTexture, vTexCoord + vec2(-px.x, -px.y)).rgb
                ) * 0.25;

                // Dark Channel Prior dehazing
                float darkChannel = min(min(blur.r, blur.g), blur.b);
                float atmosphericLight = 0.93;
                float transmission = max(1.0 - (uDehaze * 0.84 * darkChannel / atmosphericLight), 0.24);
                vec3 dehazed = clamp((orig - atmosphericLight) / transmission + atmosphericLight, 0.0, 1.0);

                // Low-light shadow lift (protects oncoming headlight highlights)
                float luma = dot(dehazed, vec3(0.299, 0.587, 0.114));
                float lift = uBoost * (1.0 - luma) * (1.0 - luma) * 0.55;
                vec3 boosted = clamp(dehazed + vec3(lift), 0.0, 1.0);

                // Subtle contrast curve
                vec3 contrasted = clamp((boosted - 0.5) * (1.0 + uContrast * 0.5) + 0.5, 0.0, 1.0);

                // Fine edge sharpening
                vec3 sharpened = clamp(contrasted + (orig - blur) * (0.45 * uDehaze), 0.0, 1.0);

                // Saturation recovery
                float finalLuma = dot(sharpened, vec3(0.299, 0.587, 0.114));
                vec3 finalColor = mix(vec3(finalLuma), sharpened, 1.0 + 0.24 * uDehaze);

                fragColor = vec4(clamp(finalColor, 0.0, 1.0), 1.0);
            }
        """
    }
}

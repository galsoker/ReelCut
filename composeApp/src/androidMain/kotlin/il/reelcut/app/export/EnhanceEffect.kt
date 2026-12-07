package il.reelcut.app.export

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/**
 * Video enhance on the GPU (preview and export): edge-aware denoise, unsharp-mask sharpening and
 * low-light lift (shadows brightened with a gamma curve, highlights kept).
 */
@OptIn(UnstableApi::class)
class EnhanceEffect(private val sharpen: Float, private val denoise: Float, private val lowLight: Float) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = Program(useHdr)

    private inner class Program(useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
        private val program = GlProgram(VERTEX, FRAGMENT).apply {
            setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
        private var w = 1; private var h = 1

        override fun configure(inputWidth: Int, inputHeight: Int): Size { w = inputWidth; h = inputHeight; return Size(inputWidth, inputHeight) }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            program.setFloatsUniform("uTexel", floatArrayOf(1f / w, 1f / h))
            program.setFloatUniform("uSharpen", sharpen)
            program.setFloatUniform("uDenoise", denoise)
            program.setFloatUniform("uLowLight", lowLight)
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }

        override fun release() { super.release(); program.delete() }
    }

    private companion object {
        const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTex;
void main() { gl_Position = aFramePosition; vTex = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5); }
"""
        const val FRAGMENT = """
precision mediump float;
uniform sampler2D uTexSampler;
uniform vec2 uTexel;
uniform float uSharpen;
uniform float uDenoise;
uniform float uLowLight;
varying vec2 vTex;
void main() {
  vec3 c = texture2D(uTexSampler, vTex).rgb;
  vec3 s = c;
  s += texture2D(uTexSampler, vTex + vec2(uTexel.x, 0.0)).rgb;
  s += texture2D(uTexSampler, vTex - vec2(uTexel.x, 0.0)).rgb;
  s += texture2D(uTexSampler, vTex + vec2(0.0, uTexel.y)).rgb;
  s += texture2D(uTexSampler, vTex - vec2(0.0, uTexel.y)).rgb;
  s += texture2D(uTexSampler, vTex + uTexel).rgb;
  s += texture2D(uTexSampler, vTex - uTexel).rgb;
  s += texture2D(uTexSampler, vTex + vec2(uTexel.x, -uTexel.y)).rgb;
  s += texture2D(uTexSampler, vTex + vec2(-uTexel.x, uTexel.y)).rgb;
  vec3 blur = s / 9.0;
  float d = length(c - blur);
  vec3 o = mix(c, blur, uDenoise * (1.0 - smoothstep(0.03, 0.15, d)));
  o = o + uSharpen * 1.4 * (o - blur);
  float g = 1.0 - 0.45 * uLowLight;
  o = pow(max(o, vec3(0.0)), vec3(g));
  gl_FragColor = vec4(clamp(o, 0.0, 1.0), 1.0);
}
"""
    }
}

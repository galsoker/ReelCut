package il.reelcut.app.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer

/** MODNet (Apache-2.0) portrait matting through ONNX Runtime; input/output names are read from the model. */
class OnnxMatting(model: File, threads: Int) : Matting {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val session = env.createSession(model.absolutePath, opts)
    private val inputName = session.inputNames.first()

    override fun alpha(chw: FloatArray, w: Int, h: Int): FloatArray {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), longArrayOf(1, 3, h.toLong(), w.toLong())).use { t ->
            session.run(mapOf(inputName to t)).use { r ->
                val out = (r.get(0) as OnnxTensor).floatBuffer
                return FloatArray(out.remaining()).also { out.get(it) }
            }
        }
    }

    override fun close() { session.close(); opts.close() }
}

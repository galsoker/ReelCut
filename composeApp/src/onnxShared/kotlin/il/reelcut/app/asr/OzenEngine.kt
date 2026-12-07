package il.reelcut.app.asr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Ozen-v1 (Hebrew, 60.7M params) on ONNX Runtime: int8 encoder + KV-cached merged decoder, greedy decoding.
 * Same file is compiled for Android (onnxruntime-android) and desktop (onnxruntime).
 */
class OzenEngine(dir: File, threads: Int) : FastAsrEngine {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val enc = env.createSession(File(dir, "encoder.int8.onnx").absolutePath, opts)
    private val dec = env.createSession(File(dir, "decoder.int8.onnx").absolutePath, opts)
    /** Optional: decoder that returns cross-attention of the upper layers, for word timing. */
    private val align = File(dir, "align.int8.onnx").takeIf { it.exists() }?.let { env.createSession(it.absolutePath, opts) }
    override val tokenizer = ByteLevelTokenizer(File(dir, "tokenizer.json"))
    /** Prints the top-5 tokens of the first steps (CI equivalence check). */
    var debugSteps = 0

    private val gen = Json.parseToJsonElement(File(dir, "generation_config.json").readText()).jsonObject
    private val startId = gen["decoder_start_token_id"]?.jsonPrimitive?.int ?: 1
    private val eosId = gen["eos_token_id"]?.jsonPrimitive?.int ?: 2
    private val suppress: Set<Int> = (gen["suppress_tokens"]?.jsonArray?.map { it.jsonPrimitive.int } ?: emptyList()).toSet() + tokenizer.specialIds - eosId
    private val encInput = enc.inputNames.first()
    private val pastNames = dec.inputNames.filter { it.startsWith("past_key_values") }
    private val heads: Long
    private val headDim: Long

    init {
        val shape = (dec.inputInfo[pastNames.first()]!!.info as TensorInfo).shape
        heads = shape[1].takeIf { it > 0 } ?: 8
        headDim = shape[3].takeIf { it > 0 } ?: 64
    }

    private fun present(past: String) = past.replace("past_key_values", "present")

    override fun decode(mel: FloatArray, maxTokens: Int): List<Int> = run(mel, maxTokens, -1).first

    override fun decodeAligned(mel: FloatArray, maxTokens: Int, audioFrames: Int): Pair<List<Int>, IntArray?> = run(mel, maxTokens, audioFrames)

    override fun forceAlign(mel: FloatArray, tokens: List<Int>, audioFrames: Int): IntArray? {
        if (align == null || tokens.isEmpty()) return null
        OnnxTensor.createTensor(env, FloatBuffer.wrap(mel), longArrayOf(1, 80, 3000)).use { feats ->
            enc.run(mapOf(encInput to feats)).use { encOut ->
                return alignTokens(tokens, encOut.get(0) as OnnxTensor, audioFrames)
            }
        }
    }

    private fun run(mel: FloatArray, maxTokens: Int, audioFrames: Int): Pair<List<Int>, IntArray?> {
        val tokens = ArrayList<Int>()
        var starts: IntArray? = null
        OnnxTensor.createTensor(env, FloatBuffer.wrap(mel), longArrayOf(1, 80, 3000)).use { feats ->
            enc.run(mapOf(encInput to feats)).use { encOut ->
                val hidden = encOut.get(0) as OnnxTensor
                val empties = pastNames.associateWith { OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(1, heads, 0, headDim)) }
                var first: OrtSession.Result? = null   // keeps the encoder K/V of step 0
                var last: OrtSession.Result? = null    // keeps the decoder K/V of the previous step
                var input = longArrayOf(startId.toLong())
                try {
                    for (step in 0 until maxTokens) {
                        val ids = OnnxTensor.createTensor(env, LongBuffer.wrap(input), longArrayOf(1, input.size.toLong()))
                        val useCache = OnnxTensor.createTensor(env, booleanArrayOf(step > 0))
                        val feed = HashMap<String, OnnxTensor>()
                        feed["input_ids"] = ids
                        feed["encoder_hidden_states"] = hidden
                        feed["use_cache_branch"] = useCache
                        for (n in pastNames) feed[n] = when {
                            step == 0 -> empties.getValue(n)
                            n.contains(".encoder.") -> first!!.get(present(n)).get() as OnnxTensor
                            else -> last!!.get(present(n)).get() as OnnxTensor
                        }
                        val res = dec.run(feed.filterKeys { it in dec.inputNames })
                        ids.close(); useCache.close()
                        val logits = (res.get("logits").get() as OnnxTensor)
                        val vocab = logits.info.shape[2].toInt()
                        val buf = logits.floatBuffer
                        val base = (input.size - 1) * vocab
                        var best = -1; var bestV = Float.NEGATIVE_INFINITY
                        for (k in 0 until vocab) {
                            if (k in suppress) continue
                            val v = buf.get(base + k)
                            if (v > bestV) { bestV = v; best = k }
                        }
                        if (step < debugSteps) {
                            val top = (0 until vocab).sortedByDescending { buf.get(base + it) }.take(5)
                            println("KOTLIN step $step top5: " + top.joinToString { "$it:%.3f".format(buf.get(base + it)) })
                        }
                        if (step == 0) first = res else if (last !== first) last?.close()
                        last = res
                        if (best == eosId || best < 0) break
                        tokens.add(best)
                        if (looping(tokens)) break
                        input = longArrayOf(best.toLong())
                    }
                } finally {
                    if (last !== first) last?.close()
                    first?.close()
                    empties.values.forEach { it.close() }
                }
                if (audioFrames > 0 && align != null && tokens.isNotEmpty()) starts = runCatching { alignTokens(tokens, hidden, audioFrames) }.getOrNull()
            }
        }
        return tokens to starts
    }

    private fun alignTokens(tokens: List<Int>, hidden: OnnxTensor, audioFrames: Int): IntArray {
        val seq = LongArray(tokens.size + 2)
        seq[0] = startId.toLong(); tokens.forEachIndexed { i, t -> seq[i + 1] = t.toLong() }; seq[seq.size - 1] = eosId.toLong()
        OnnxTensor.createTensor(env, LongBuffer.wrap(seq), longArrayOf(1, seq.size.toLong())).use { ids ->
            align!!.run(mapOf("input_ids" to ids, "encoder_hidden_states" to hidden)).use { res ->
                val t = res.get(0) as OnnxTensor
                val shape = t.info.shape   // [heads, rows, frames]
                val buf = t.floatBuffer
                val arr = FloatArray(buf.remaining()); buf.get(arr)
                return Alignment.rowStarts(arr, shape[0].toInt(), shape[1].toInt(), shape[2].toInt(), audioFrames)
            }
        }
    }

    /** Stops a decoder stuck repeating the same phrase (a known failure on noise/music). */
    private fun looping(t: List<Int>): Boolean {
        for (n in 1..8) {
            if (t.size < n * 4) break
            val tail = t.subList(t.size - n, t.size)
            if ((1..3).all { r -> t.subList(t.size - n * (r + 1), t.size - n * r) == tail }) return true
        }
        return false
    }

    override fun close() { align?.close(); dec.close(); enc.close(); opts.close() }
}

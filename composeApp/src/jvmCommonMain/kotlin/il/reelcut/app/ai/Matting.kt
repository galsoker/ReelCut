package il.reelcut.app.ai

/** Person matting: RGB in, alpha (0..1, 1 = person) out, same size. */
interface Matting {
    /** @param chw planar RGB in -1..1, size 3·w·h; w and h multiples of 32 */
    fun alpha(chw: FloatArray, w: Int, h: Int): FloatArray
    fun close()
}

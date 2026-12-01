package pt.ul.fc.ppc.parallelbench.core

/**
 * Filtro gaussiano 5x5, aritmética inteira, igual em TODAS as abordagens.
 *
 * - Pesos: produto externo de [1, 4, 6, 4, 1] (soma = 256), ou seja
 *   w(x, y) = k[x] * k[y]. Aplicado em 2D direto (25 amostras por píxel),
 *   não em versão separável, para corresponder à descrição do plano.
 * - Margens: "clamp to edge" (replica o píxel da borda).
 * - Arredondamento: (soma + 128) >> 8, por canal (A, R, G, B).
 *
 * A função é pura e determinística: o mesmo input dá sempre o mesmo output,
 * independentemente da thread que a executa. Isso permite validar todas as
 * abordagens contra uma referência sequencial.
 */
object GaussianBlur {
    private val K = intArrayOf(1, 4, 6, 4, 1)

    /** Aplica o filtro a [src] e escreve o resultado em [dst] (tamanho w*h). */
    fun apply(src: Image, dst: IntArray) {
        val w = src.width
        val h = src.height
        val p = src.argb
        require(dst.size == w * h) { "dst com tamanho errado" }
        for (y in 0 until h) {
            for (x in 0 until w) {
                var a = 0
                var r = 0
                var g = 0
                var b = 0
                for (ky in -2..2) {
                    val yy = clampInt(y + ky, 0, h - 1)
                    val wy = K[ky + 2]
                    val row = yy * w
                    for (kx in -2..2) {
                        val xx = clampInt(x + kx, 0, w - 1)
                        val wt = wy * K[kx + 2]
                        val c = p[row + xx]
                        a += (c ushr 24) * wt
                        r += ((c shr 16) and 0xFF) * wt
                        g += ((c shr 8) and 0xFF) * wt
                        b += (c and 0xFF) * wt
                    }
                }
                dst[y * w + x] = (((a + 128) shr 8) shl 24) or
                    (((r + 128) shr 8) shl 16) or
                    (((g + 128) shr 8) shl 8) or
                    ((b + 128) shr 8)
            }
        }
    }

    /** Conveniência: devolve uma nova imagem filtrada. */
    fun apply(src: Image): Image {
        val out = IntArray(src.width * src.height)
        apply(src, out)
        return Image(src.width, src.height, out)
    }

    /**
     * Implementação de referência, propositadamente diferente (canais separados,
     * aritmética Long, coerceIn). Só usada para diagnóstico no self-check.
     */
    fun applySlowReference(src: Image): IntArray {
        val w = src.width; val h = src.height
        val out = IntArray(w * h)
        val shifts = intArrayOf(24, 16, 8, 0)
        for (y in 0 until h) for (x in 0 until w) {
            var px = 0
            for (s in shifts) {
                var acc = 0L
                for (dy in -2..2) for (dx in -2..2) {
                    val yy = (y + dy).coerceIn(0, h - 1)
                    val xx = (x + dx).coerceIn(0, w - 1)
                    val ch = ((src.argb[yy * w + xx].toLong() and 0xFFFFFFFFL) shr s) and 0xFFL
                    acc += ch * K[dy + 2] * K[dx + 2]
                }
                px = px or ((((acc + 128) shr 8).toInt() and 0xFF) shl s)
            }
            out[y * w + x] = px
        }
        return out
    }

    /** Descreve as diferenças entre duas imagens (para diagnóstico). */
    fun describeDiff(w: Int, a: IntArray, b: IntArray): String {
        var n = 0; var first = -1
        for (i in a.indices) if (a[i] != b[i]) { n++; if (first < 0) first = i }
        if (n == 0) return "0 px diferentes"
        return "$n px diferentes; 1.º em (x=${first % w},y=${first / w}): " +
            "0x%08X vs 0x%08X".format(a[first], b[first])
    }

    private fun clampInt(v: Int, lo: Int, hi: Int): Int = if (v < lo) lo else if (v > hi) hi else v
}

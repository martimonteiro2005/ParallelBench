package pt.ul.fc.ppc.parallelbench.core

import java.io.File
import java.io.FileOutputStream
import java.util.Random
import java.util.zip.CRC32

/**
 * Geração determinística de dados de entrada (fora do intervalo medido).
 * A mesma seed produz sempre os mesmos dados, em qualquer dispositivo.
 */
object DataGen {

    /**
     * Imagem sintética opaca: gradientes suaves + formas + ruído.
     * Nota (ameaça à validade): não é uma fotografia real; o custo do filtro
     * não depende do conteúdo, mas o custo de JPEG decode/encode depende.
     */
    fun syntheticImage(width: Int, height: Int, seed: Long): Image {
        val rnd = Random(seed)
        val px = IntArray(width * height)
        val cx = rnd.nextInt(width)
        val cy = rnd.nextInt(height)
        val radius = (minOf(width, height) / 4) + rnd.nextInt(minOf(width, height) / 4 + 1)
        val phase = rnd.nextInt(256)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var r = (x * 255 / maxOf(1, width - 1) + phase) and 0xFF
                var g = (y * 255 / maxOf(1, height - 1))
                var b = ((x + y) * 255 / maxOf(1, width + height - 2))
                val dx = x - cx
                val dy = y - cy
                if (dx * dx + dy * dy < radius * radius) {
                    r = 255 - r; b = 255 - b
                }
                if (((x / 32) + (y / 32)) % 7 == 0) g = 255 - g
                val n = rnd.nextInt(41) - 20 // ruído +-20
                r = (r + n).coerceIn(0, 255)
                g = (g + n).coerceIn(0, 255)
                b = (b + n).coerceIn(0, 255)
                px[y * width + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Image(width, height, px)
    }

    /** Escreve um ficheiro com [size] bytes pseudoaleatórios; devolve o CRC32. */
    fun randomFile(file: File, size: Long, seed: Long): Long {
        val rnd = Random(seed)
        val crc = CRC32()
        val buf = ByteArray(64 * 1024)
        FileOutputStream(file).use { out ->
            var left = size
            while (left > 0) {
                val n = minOf(left, buf.size.toLong()).toInt()
                rnd.nextBytes(buf)
                out.write(buf, 0, n)
                crc.update(buf, 0, n)
                left -= n
            }
        }
        return crc.value
    }

    fun crc32(file: File): Long {
        val crc = CRC32()
        val buf = ByteArray(64 * 1024)
        file.inputStream().use { ins ->
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                crc.update(buf, 0, n)
            }
        }
        return crc.value
    }

    fun crc32(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value

    fun crc32(ints: IntArray): Long {
        val crc = CRC32()
        val tmp = ByteArray(4)
        for (v in ints) {
            tmp[0] = (v ushr 24).toByte(); tmp[1] = (v ushr 16).toByte()
            tmp[2] = (v ushr 8).toByte(); tmp[3] = v.toByte()
            crc.update(tmp)
        }
        return crc.value
    }

    /**
     * Impressão digital de um IntArray (FNV-1a 64 bits), só com aritmética simples.
     * Substitui crc32(IntArray) na validação: no Galaxy A32 (release) a referência
     * calculada no início deixou de coincidir com saídas que estavam corretas píxel a píxel,
     * o que aponta para o CRC32 (suspeita: intrínseco do JIT em blocos de 4 bytes).
     * O self-check mede a estabilidade dos dois (ver "CRC32 ... estável").
     */
    fun hashInts(ints: IntArray): Long {
        var h = -0x340d631b7bdddcdbL // offset basis 0xcbf29ce484222325
        for (v in ints) {
            var x = v
            for (k in 0 until 4) {
                h = h xor (x and 0xFF).toLong()
                h *= 0x100000001b3L
                x = x ushr 8
            }
        }
        return h
    }

    /** Apaga o conteúdo de um diretório (não recursivo em profundidade > 1 é suficiente aqui). */
    fun clearDir(dir: File) {
        dir.listFiles()?.forEach { if (it.isDirectory) it.deleteRecursively() else it.delete() }
        dir.mkdirs()
    }
}

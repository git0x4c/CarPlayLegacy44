package com.shilapi.xcertplay.legacy

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.shilapi.xcertplay.compat.CharsetsCompat

/**
 * Compact, zero-dependency ISO/IEC 18004 QR Code encoder (Byte mode, Error Correction Level L,
 * Versions 1..5, up to 106 UTF-8 bytes) for offline head units.
 *
 * Versions 1..5 at EC Level L each consist of a single Reed-Solomon block and need no version
 * information block, keeping method count tiny for Android 4.3/4.4 Dalvik single-DEX budgets.
 */
internal object OfflineQrCode {
    data class Matrix(val size: Int, val version: Int, val modules: BooleanArray) {
        fun get(x: Int, y: Int): Boolean = modules[y * size + x]
    }

    private data class VersionSpec(
        val version: Int,
        val size: Int,
        val dataCodewords: Int,
        val ecCodewords: Int,
        val maxBytePayload: Int,
        val alignCenter: Int?,
    )

    private val SPECS = listOf(
        VersionSpec(version = 1, size = 21, dataCodewords = 19, ecCodewords = 7, maxBytePayload = 17, alignCenter = null),
        VersionSpec(version = 2, size = 25, dataCodewords = 34, ecCodewords = 10, maxBytePayload = 32, alignCenter = 18),
        VersionSpec(version = 3, size = 29, dataCodewords = 55, ecCodewords = 15, maxBytePayload = 53, alignCenter = 22),
        VersionSpec(version = 4, size = 33, dataCodewords = 80, ecCodewords = 20, maxBytePayload = 78, alignCenter = 26),
        VersionSpec(version = 5, size = 37, dataCodewords = 108, ecCodewords = 26, maxBytePayload = 106, alignCenter = 30),
    )

    // Precomputed ISO/IEC 18004 format information strings (EC Level L = 01, masks 0..7)
    // already XORed with 0x5412. Bit 14 is MSB.
    private val FORMAT_INFO_L = intArrayOf(
        0x77C4, // mask 0
        0x72F3, // mask 1
        0x7DAA, // mask 2
        0x789D, // mask 3
        0x662F, // mask 4
        0x6318, // mask 5
        0x6C41, // mask 6
        0x6976, // mask 7
    )

    fun encode(text: String): Matrix {
        val payload = text.toByteArray(CharsetsCompat.UTF_8)
        val spec = SPECS.firstOrNull { payload.size <= it.maxBytePayload }
            ?: throw IllegalArgumentException("QR payload too long (${payload.size} bytes, max 106)")

        val dataCodewords = encodeDataCodewords(payload, spec.dataCodewords)
        val ecCodewords = reedSolomonRemainder(dataCodewords, spec.ecCodewords)
        val allCodewords = ByteArray(dataCodewords.size + ecCodewords.size)
        dataCodewords.copyInto(allCodewords, 0)
        ecCodewords.copyInto(allCodewords, dataCodewords.size)

        val size = spec.size
        val baseModules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)
        drawFunctionPatterns(spec, baseModules, isFunction)
        placeCodewords(size, allCodewords, baseModules, isFunction)

        var bestMask = 0
        var bestScore = Int.MAX_VALUE
        var bestModules = BooleanArray(size * size)
        for (mask in 0..7) {
            val candidate = baseModules.copyOf()
            applyMask(size, mask, candidate, isFunction)
            drawFormatBits(size, FORMAT_INFO_L[mask], candidate)
            val score = penaltyScore(size, candidate)
            if (score < bestScore) {
                bestScore = score
                bestMask = mask
                bestModules = candidate
            }
        }
        return Matrix(size = size, version = spec.version, modules = bestModules)
    }

    fun renderBitmap(text: String, pixelSize: Int = 360, quietZoneModules: Int = 4): Bitmap {
        val matrix = encode(text)
        val totalModules = matrix.size + quietZoneModules * 2
        val modulePx = (pixelSize / totalModules).coerceAtLeast(2)
        val actualSize = totalModules * modulePx
        val bitmap = Bitmap.createBitmap(actualSize, actualSize, Bitmap.Config.RGB_565)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.FILL
            isAntiAlias = false
        }
        for (y in 0 until matrix.size) {
            val top = ((y + quietZoneModules) * modulePx).toFloat()
            val bottom = top + modulePx
            for (x in 0 until matrix.size) {
                if (matrix.get(x, y)) {
                    val left = ((x + quietZoneModules) * modulePx).toFloat()
                    canvas.drawRect(left, top, left + modulePx, bottom, paint)
                }
            }
        }
        return bitmap
    }

    private fun encodeDataCodewords(payload: ByteArray, capacity: Int): ByteArray {
        val bits = BooleanArray(capacity * 8)
        var bitPos = 0
        fun appendBits(value: Int, count: Int) {
            for (i in (count - 1) downTo 0) {
                if (bitPos < bits.size) {
                    bits[bitPos++] = ((value ushr i) and 1) != 0
                }
            }
        }
        // Mode indicator: Byte mode = 0100
        appendBits(0b0100, 4)
        // Character count indicator (Versions 1..9 Byte mode = 8 bits)
        appendBits(payload.size, 8)
        for (b in payload) {
            appendBits(b.toInt() and 0xFF, 8)
        }
        // Terminator (up to 4 zero bits)
        val terminator = minOf(4, bits.size - bitPos)
        appendBits(0, terminator)
        // Byte alignment padding
        while (bitPos % 8 != 0) bits[bitPos++] = false

        val out = ByteArray(capacity)
        val filledBytes = bitPos / 8
        for (i in 0 until filledBytes) {
            var v = 0
            for (b in 0 until 8) {
                v = (v shl 1) or (if (bits[i * 8 + b]) 1 else 0)
            }
            out[i] = v.toByte()
        }
        // Pad codewords alternating 0xEC, 0x11
        var padIndex = 0
        for (i in filledBytes until capacity) {
            out[i] = if (padIndex++ % 2 == 0) 0xEC.toByte() else 0x11.toByte()
        }
        return out
    }

    internal fun reedSolomonRemainder(data: ByteArray, degree: Int): ByteArray {
        val gen = rsGeneratorPoly(degree)
        val rem = IntArray(degree)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            System.arraycopy(rem, 1, rem, 0, degree - 1)
            rem[degree - 1] = 0
            if (factor != 0) {
                for (i in 0 until degree) {
                    rem[i] = rem[i] xor gfMul(gen[i], factor)
                }
            }
        }
        return ByteArray(degree) { rem[it].toByte() }
    }

    private fun rsGeneratorPoly(degree: Int): IntArray {
        // Monic polynomial stored without leading 1 coefficient (length = degree).
        var poly = IntArray(degree)
        poly[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                poly[j] = gfMul(poly[j], root)
                if (j + 1 < degree) poly[j] = poly[j] xor poly[j + 1]
            }
            root = gfMul(root, 2)
        }
        return poly
    }

    private fun gfMul(a: Int, b: Int): Int {
        var x = a and 0xFF
        var y = b and 0xFF
        var r = 0
        for (i in 0 until 8) {
            if ((y and 1) != 0) r = r xor x
            val hi = x and 0x80
            x = (x shl 1) and 0xFF
            if (hi != 0) x = x xor 0x1D
            y = y ushr 1
        }
        return r
    }

    private fun drawFunctionPatterns(spec: VersionSpec, modules: BooleanArray, isFunction: BooleanArray) {
        val size = spec.size
        fun setFunc(x: Int, y: Int, dark: Boolean) {
            if (x in 0 until size && y in 0 until size) {
                modules[y * size + x] = dark
                isFunction[y * size + x] = true
            }
        }

        // Finder patterns + 1-module white separator
        fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    val dark = dist != 2 && dist != 4
                    setFunc(cx + dx, cy + dy, dark)
                }
            }
        }
        drawFinder(3, 3)
        drawFinder(size - 4, 3)
        drawFinder(3, size - 4)

        // Alignment pattern (Versions 2..5 have a single alignment pattern at (alignCenter, alignCenter))
        spec.alignCenter?.let { c ->
            for (dy in -2..2) {
                for (dx in -2..2) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    setFunc(c + dx, c + dy, dist != 1)
                }
            }
        }

        // Timing patterns
        for (i in 0 until size) {
            if (!isFunction[6 * size + i]) setFunc(i, 6, i % 2 == 0)
            if (!isFunction[i * size + 6]) setFunc(6, i, i % 2 == 0)
        }

        // Reserve format information areas + fixed dark module at (8, size - 8)
        for (i in 0..8) {
            if (i != 6) {
                if (!isFunction[8 * size + i]) setFunc(i, 8, false)
                if (!isFunction[i * size + 8]) setFunc(8, i, false)
            }
        }
        for (i in 0..7) {
            setFunc(size - 1 - i, 8, false)
            if (i < 7) setFunc(8, size - 1 - i, false)
        }
        setFunc(8, size - 8, true)
    }

    private fun placeCodewords(size: Int, codewords: ByteArray, modules: BooleanArray, isFunction: BooleanArray) {
        var bitIndex = 0
        val totalBits = codewords.size * 8
        var right = size - 1
        var upward = true
        while (right >= 1) {
            if (right == 6) right = 5 // skip vertical timing column
            for (step in 0 until size) {
                val y = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val x = right - dx
                    if (!isFunction[y * size + x]) {
                        val dark = if (bitIndex < totalBits) {
                            val byteVal = codewords[bitIndex ushr 3].toInt() and 0xFF
                            ((byteVal ushr (7 - (bitIndex and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[y * size + x] = dark
                        bitIndex++
                    }
                }
            }
            upward = !upward
            right -= 2
        }
    }

    private fun applyMask(size: Int, mask: Int, modules: BooleanArray, isFunction: BooleanArray) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (isFunction[y * size + x]) continue
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (y / 2 + x / 3) % 2 == 0
                    5 -> (x * y) % 2 + (x * y) % 3 == 0
                    6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                    else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                }
                if (invert) modules[y * size + x] = !modules[y * size + x]
            }
        }
    }

    private fun drawFormatBits(size: Int, formatBits: Int, modules: BooleanArray) {
        fun bit(pos: Int): Boolean = ((formatBits ushr pos) and 1) != 0

        // Copy 1: around top-left finder
        for (i in 0..5) modules[8 * size + i] = bit(14 - i)
        modules[8 * size + 7] = bit(8)
        modules[8 * size + 8] = bit(7)
        modules[7 * size + 8] = bit(6)
        for (i in 0..5) modules[(5 - i) * size + 8] = bit(5 - i)

        // Copy 2: bottom-left & top-right
        for (i in 0..6) modules[(size - 1 - i) * size + 8] = bit(14 - i)
        for (i in 0..7) modules[8 * size + (size - 8 + i)] = bit(7 - i)
    }

    private fun penaltyScore(size: Int, modules: BooleanArray): Int {
        var penalty = 0
        // Rule 1: runs of 5+ same-colored modules in rows & columns
        for (y in 0 until size) {
            var runColor = modules[y * size]
            var runLen = 1
            for (x in 1 until size) {
                val c = modules[y * size + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        for (x in 0 until size) {
            var runColor = modules[x]
            var runLen = 1
            for (y in 1 until size) {
                val c = modules[y * size + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        // Rule 2: 2x2 blocks of same color
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = modules[y * size + x]
                if (c == modules[y * size + x + 1] &&
                    c == modules[(y + 1) * size + x] &&
                    c == modules[(y + 1) * size + x + 1]
                ) {
                    penalty += 3
                }
            }
        }
        // Rule 4: dark module balance
        var darkCount = 0
        for (m in modules) if (m) darkCount++
        val pct = (darkCount * 100) / modules.size
        penalty += (kotlin.math.abs(pct - 50) / 5) * 10
        return penalty
    }
}

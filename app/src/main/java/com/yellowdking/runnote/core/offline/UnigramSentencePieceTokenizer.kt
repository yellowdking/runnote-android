package com.yellowdking.runnote.core.offline

import com.yellowdking.runnote.data.RunNoteJson
import java.io.File
import java.text.Normalizer
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class MtModelMeta(
    val type: String,
    val eosId: Int = 0,
    val padId: Int = 0,
    val decoderStartId: Int = 0,
    val unkId: Int = 1,
    val depth: Int = 4,
    val dim: Int = 384,
)

class UnigramSentencePieceTokenizer(
    private val pieceScores: Map<String, Float>,
    private val vocab: Map<String, Int>,
    private val idToTargetPiece: Map<Int, String>,
    val eosId: Int = 0,
    val padId: Int = 0,
    val unkId: Int = 1,
) {
    private val maxPieceLen: Int = pieceScores.keys.maxOfOrNull { it.length }?.coerceAtLeast(1) ?: 16

    fun encodeToPieces(text: String): List<String> {
        val normalized = Normalizer.normalize(text.trim(), Normalizer.Form.NFKC)
        if (normalized.isEmpty()) return emptyList()
        val words = normalized.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val spText = buildString(normalized.length + words.size) {
            for (w in words) append('\u2581').append(w)
        }
        return viterbiSegment(spText)
    }

    fun encode(text: String): LongArray {
        val pieces = encodeToPieces(text)
        if (pieces.isEmpty()) return longArrayOf(eosId.toLong())
        return LongArray(pieces.size + 1) { idx ->
            if (idx < pieces.size) (vocab[pieces[idx]] ?: unkId).toLong() else eosId.toLong()
        }
    }

    fun detokenize(tokenIds: Iterable<Int>): String {
        val sb = StringBuilder()
        for (id in tokenIds) {
            if (id == eosId || id == padId || id == unkId) continue
            val piece = idToTargetPiece[id] ?: continue
            if (piece != "</s>" && piece != "<pad>" && piece != "<unk>") sb.append(piece)
        }
        return sb.toString().replace('\u2581', ' ').trim()
    }

    private fun viterbiSegment(spText: String): List<String> {
        val n = spText.length
        if (n == 0) return emptyList()
        val bestScore = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }.also { it[0] = 0f }
        val bestPrev = IntArray(n + 1) { -1 }
        val bestPiece = arrayOfNulls<String>(n + 1)
        for (i in 0 until n) {
            val base = bestScore[i]
            if (base == Float.NEGATIVE_INFINITY) continue
            for (end in (i + 1)..minOf(n, i + maxPieceLen)) {
                if (end < n && Character.isHighSurrogate(spText[end - 1]) && Character.isLowSurrogate(spText[end])) continue
                val sub = spText.substring(i, end)
                val sc = pieceScores[sub] ?: continue
                if (base + sc > bestScore[end]) {
                    bestScore[end] = base + sc
                    bestPrev[end] = i
                    bestPiece[end] = sub
                }
            }
            val step = if (i + 1 < n && Character.isHighSurrogate(spText[i]) && Character.isLowSurrogate(spText[i + 1])) 2 else 1
            val singleEnd = i + step
            val single = spText.substring(i, singleEnd)
            if (!pieceScores.containsKey(single) && base + UNK_CHAR_PENALTY > bestScore[singleEnd]) {
                bestScore[singleEnd] = base + UNK_CHAR_PENALTY
                bestPrev[singleEnd] = i
                bestPiece[singleEnd] = single
            }
        }
        val out = ArrayList<String>()
        var cur = n
        while (cur > 0) {
            val prev = bestPrev[cur]
            val piece = bestPiece[cur]
            if (prev < 0 || piece == null) {
                out.add(spText.substring(cur - 1, cur))
                cur -= 1
            } else {
                out.add(piece)
                cur = prev
            }
        }
        out.reverse()
        return out
    }

    companion object {
        private const val UNK_CHAR_PENALTY: Float = -20.0f
        private val WHITESPACE_REGEX = Regex("\\s+")

        fun fromDirectory(dir: File, meta: MtModelMeta): UnigramSentencePieceTokenizer {
            val pieceScores = HashMap<String, Float>(32_768)
            File(dir, "source.tsv").useLines(Charsets.UTF_8) { lines ->
                for (raw in lines) {
                    val line = raw.trimEnd('\r', '\n')
                    val tab = line.lastIndexOf('\t')
                    if (tab <= 0) continue
                    val score = line.substring(tab + 1).trim().toFloatOrNull() ?: continue
                    pieceScores[line.substring(0, tab)] = score
                }
            }
            val vocabObj = RunNoteJson.parseToJsonElement(File(dir, "vocab.json").readText(Charsets.UTF_8)).jsonObject
            val vocab = HashMap<String, Int>(vocabObj.size * 4 / 3 + 1)
            for ((piece, el) in vocabObj) el.jsonPrimitive.intOrNull?.let { vocab[piece] = it }

            val targetObj = RunNoteJson.parseToJsonElement(File(dir, "target_vocab.json").readText(Charsets.UTF_8)).jsonObject
            val idToTarget = HashMap<Int, String>(targetObj.size * 4 / 3 + 1)
            for ((piece, el) in targetObj) el.jsonPrimitive.intOrNull?.let { id -> idToTarget.putIfAbsent(id, piece) }
            return UnigramSentencePieceTokenizer(pieceScores, vocab, idToTarget, meta.eosId, meta.padId, meta.unkId)
        }
    }
}

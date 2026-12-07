package com.yellowdking.runnote.core.offline

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.data.RunNoteJson
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

object OfflineMtEngine {
    const val MT_ASSET_ROOT: String = "offline_mt"
    const val MAX_NEW_TOKENS: Int = 160
    private const val EXTRACT_MARKER: String = ".extracted_v431"
    val ALL_PAIRS: List<String> = listOf("mul-en", "en-zh", "en-ja", "en-ko")
    private val REQUIRED_PAIR_FILES: List<String> = listOf(
        "encoder.onnx", "decoder.onnx", "source.tsv", "vocab.json", "target_vocab.json", "meta.json",
    )

    private class LoadedPairModel(
        val meta: MtModelMeta,
        val tokenizer: UnigramSentencePieceTokenizer,
        val encoderSession: OrtSession,
        val decoderSession: OrtSession,
    ) {
        val runMutex = Mutex()
        val encoderInputNames: Set<String> = encoderSession.inputNames
        val decoderInputNames: Set<String> = decoderSession.inputNames
        val pastInputSpecs: List<Pair<String, LongArray>> = decoderSession.inputInfo
            .filter { it.key.startsWith("past_key_values.") }
            .map { (name, nodeInfo) ->
                val raw = (nodeInfo.info as? TensorInfo)?.shape
                val fallbackDim = if (name.startsWith("past_key_values.${meta.depth}.")) 1L else meta.dim.toLong()
                val initShape = if (raw != null && raw.size == 4) {
                    longArrayOf(
                        if (raw[0] > 0) raw[0] else 1L,
                        if (raw[1] > 0) raw[1] else 1L,
                        0L,
                        if (raw[3] > 0) raw[3] else fallbackDim,
                    )
                } else {
                    longArrayOf(1L, 1L, 0L, fallbackDim)
                }
                name to initShape
            }
    }

    private val loadMutex = Mutex()
    private val loadedModels = ConcurrentHashMap<String, LoadedPairModel>()

    fun normalizeLang(langCode: String): String? = when (langCode.trim().lowercase()) {
        "zh", "zh-cn", "zh-tw", "zh-hans", "zh-hant" -> "zh"
        "en", "en-us", "en-gb" -> "en"
        "ja", "jp" -> "ja"
        "ko", "kr" -> "ko"
        else -> null
    }

    fun hasBundledAssets(context: Context? = null, overrideModelsRootDir: File? = null): Boolean {
        resolveLocalRootDir(overrideModelsRootDir)?.let { root ->
            if (ALL_PAIRS.all { isPairDirComplete(File(root, it)) }) return true
        }
        val ctx = OfflineAiEngine.resolveContext(context) ?: return false
        val extractedRoot = File(ctx.filesDir, MT_ASSET_ROOT)
        if (ALL_PAIRS.all { isPairDirComplete(File(extractedRoot, it)) }) return true
        return try {
            ALL_PAIRS.all { pair ->
                val names = ctx.assets.list("$MT_ASSET_ROOT/$pair")?.toSet().orEmpty()
                REQUIRED_PAIR_FILES.all { it in names }
            }
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun warmUp(context: Context? = null, overrideModelsRootDir: File? = null): Boolean = withContext(Dispatchers.IO) {
        try {
            for (pair in ALL_PAIRS) getOrLoadPairModel(pair, context, overrideModelsRootDir)
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagLogger.record("OFFLINE-MT-WARMUP-ERR", "本地翻译初始化失败", t.message.orEmpty())
            false
        }
    }

    suspend fun isReady(context: Context? = null, overrideModelsRootDir: File? = null): Boolean =
        if (ALL_PAIRS.all { loadedModels.containsKey(it) }) true else warmUp(context, overrideModelsRootDir)

    suspend fun translateSentence(
        context: Context? = null,
        text: String,
        sourceLang: String,
        targetLang: String,
        overrideModelsRootDir: File? = null,
    ): String = withContext(Dispatchers.IO) {
        val clean = text.trim()
        if (clean.isEmpty()) return@withContext ""
        val src = normalizeLang(sourceLang) ?: "zh"
        val tgt = normalizeLang(targetLang) ?: error("不支持的目标语言")
        if (src == tgt) return@withContext clean
        when {
            tgt == "en" -> translateDirectPair("mul-en", clean, context, overrideModelsRootDir)
            src == "en" -> translateDirectPair("en-$tgt", clean, context, overrideModelsRootDir)
            else -> {
                val pivotEn = translateDirectPair("mul-en", clean, context, overrideModelsRootDir)
                if (pivotEn.isBlank()) "" else translateDirectPair("en-$tgt", pivotEn, context, overrideModelsRootDir)
            }
        }
    }

    private suspend fun translateDirectPair(pair: String, text: String, context: Context?, overrideRoot: File?): String {
        val model = getOrLoadPairModel(pair, context, overrideRoot)
        val env = OrtEnvironment.getEnvironment()
        val srcIds = model.tokenizer.encode(text)
        return model.runMutex.withLock { runEncoderAndDecode(env, model, srcIds) }
    }

    private fun runEncoderAndDecode(env: OrtEnvironment, model: LoadedPairModel, srcIds: LongArray): String {
        val srcLen = srcIds.size
        val maskArr = LongArray(srcLen) { 1L }
        val maxSteps = minOf(MAX_NEW_TOKENS, srcLen * 3 + 16)
        OnnxTensor.createTensor(env, LongBuffer.wrap(srcIds), longArrayOf(1L, srcLen.toLong())).use { inputIdsTensor ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(maskArr), longArrayOf(1L, srcLen.toLong())).use { maskTensor ->
                val encInputs = HashMap<String, OnnxTensor>(2).apply {
                    put("input_ids", inputIdsTensor)
                    if ("attention_mask" in model.encoderInputNames) put("attention_mask", maskTensor)
                }
                model.encoderSession.run(encInputs).use { encResult ->
                    val encHidden = (encResult.get("last_hidden_state").orElse(null) ?: encResult.get(0)) as OnnxTensor
                    val generated = if (model.meta.type == "marian_nonmerged") {
                        decodeMarianSteps(env, model, encHidden, maskTensor, maxSteps)
                    } else {
                        decodeBergamotSteps(env, model, encHidden, maskTensor, maxSteps)
                    }
                    return model.tokenizer.detokenize(generated)
                }
            }
        }
    }

    private fun decodeMarianSteps(
        env: OrtEnvironment, model: LoadedPairModel, encHidden: OnnxTensor, maskTensor: OnnxTensor, maxSteps: Int,
    ): List<Int> {
        val prefixIds = ArrayList<Long>(maxSteps + 1).apply { add(model.meta.decoderStartId.toLong()) }
        val generated = ArrayList<Int>(maxSteps)
        for (step in 0 until maxSteps) {
            val curArr = LongArray(prefixIds.size) { prefixIds[it] }
            val nextId = OnnxTensor.createTensor(env, LongBuffer.wrap(curArr), longArrayOf(1L, curArr.size.toLong())).use { decIn ->
                val decInputs = HashMap<String, OnnxTensor>(4).apply {
                    put("input_ids", decIn)
                    if ("encoder_hidden_states" in model.decoderInputNames) put("encoder_hidden_states", encHidden)
                    if ("encoder_attention_mask" in model.decoderInputNames) put("encoder_attention_mask", maskTensor)
                }
                model.decoderSession.run(decInputs, setOf("logits")).use { decResult ->
                    pickNextToken((decResult.get("logits").orElse(null) ?: decResult.get(0)) as OnnxTensor, generated, model.meta)
                }
            }
            if (nextId == model.meta.eosId) break
            generated.add(nextId)
            prefixIds.add(nextId.toLong())
        }
        return generated
    }

    private fun decodeBergamotSteps(
        env: OrtEnvironment, model: LoadedPairModel, encHidden: OnnxTensor, maskTensor: OnnxTensor, maxSteps: Int,
    ): List<Int> {
        val generated = ArrayList<Int>(maxSteps)
        val pastTensors = LinkedHashMap<String, OnnxTensor>(model.pastInputSpecs.size)
        try {
            for ((inName, initShape) in model.pastInputSpecs) {
                val emptyBuf = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder()).asFloatBuffer()
                pastTensors[inName] = OnnxTensor.createTensor(env, emptyBuf, initShape)
            }
            var curToken = model.meta.decoderStartId.toLong()
            for (step in 0 until maxSteps) {
                val nextId = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(curToken)), longArrayOf(1L, 1L)).use { decIn ->
                    val decInputs = HashMap<String, OnnxTensor>(pastTensors.size + 4).apply {
                        put("input_ids", decIn)
                        if ("encoder_hidden_states" in model.decoderInputNames) put("encoder_hidden_states", encHidden)
                        if ("encoder_attention_mask" in model.decoderInputNames) put("encoder_attention_mask", maskTensor)
                        putAll(pastTensors)
                    }
                    fun executeStep(useCacheFlag: Boolean): Int {
                        val ucb = createUseCacheTensor(env, model.decoderSession, useCacheFlag)
                        try {
                            if (ucb != null) decInputs["use_cache_branch"] = ucb
                            model.decoderSession.run(decInputs).use { decResult ->
                                val logits = (decResult.get("logits").orElse(null) ?: decResult.get(0)) as OnnxTensor
                                val chosen = pickNextToken(logits, generated, model.meta)
                                if (chosen != model.meta.eosId) {
                                    val nextPast = LinkedHashMap<String, OnnxTensor>(model.pastInputSpecs.size)
                                    try {
                                        for ((inName, _) in model.pastInputSpecs) {
                                            val outName = "present." + inName.removePrefix("past_key_values.")
                                            val pVal = decResult.get(outName).orElse(null) as? OnnxTensor
                                            if (pVal != null && pVal.floatBuffer.remaining() > 0) {
                                                nextPast[inName] = cloneFloatTensor(env, pVal)
                                            }
                                        }
                                    } catch (t: Throwable) {
                                        nextPast.values.forEach { runCatching { it.close() } }
                                        throw t
                                    }
                                    for ((inName, fresh) in nextPast) {
                                        pastTensors.put(inName, fresh)?.let { old -> runCatching { old.close() } }
                                    }
                                }
                                return chosen
                            }
                        } finally {
                            runCatching { ucb?.close() }
                        }
                    }
                    if (step == 0 && "use_cache_branch" in model.decoderInputNames) {
                        try { executeStep(false) } catch (_: Throwable) { executeStep(true) }
                    } else {
                        executeStep(true)
                    }
                }
                if (nextId == model.meta.eosId) break
                generated.add(nextId)
                curToken = nextId.toLong()
            }
        } finally {
            pastTensors.values.forEach { runCatching { it.close() } }
        }
        return generated
    }

    private fun pickNextToken(logitsTensor: OnnxTensor, generated: List<Int>, meta: MtModelMeta): Int {
        val shape = logitsTensor.info.shape
        val vocabSize = shape.last().toInt()
        val seqSteps = if (shape.size >= 3) shape[1].toInt().coerceAtLeast(1) else 1
        val fb = logitsTensor.floatBuffer
        val logits = FloatArray(vocabSize)
        (fb as java.nio.Buffer).position((seqSteps - 1) * vocabSize)
        fb.get(logits, 0, vocabSize)

        if (meta.padId in logits.indices) logits[meta.padId] = Float.NEGATIVE_INFINITY
        if (meta.unkId in logits.indices) logits[meta.unkId] = Float.NEGATIVE_INFINITY
        if (generated.isEmpty() && meta.eosId in logits.indices) logits[meta.eosId] = Float.NEGATIVE_INFINITY

        if (generated.size >= 2) {
            val p1 = generated[generated.size - 2]
            val p2 = generated[generated.size - 1]
            if (p1 == p2 && p2 in logits.indices) logits[p2] = Float.NEGATIVE_INFINITY
            for (i in 0..(generated.size - 3)) {
                if (generated[i] == p1 && generated[i + 1] == p2) {
                    val banned = generated[i + 2]
                    if (banned in logits.indices) logits[banned] = Float.NEGATIVE_INFINITY
                }
            }
        }
        var bestId = meta.eosId
        var bestVal = Float.NEGATIVE_INFINITY
        for (id in logits.indices) {
            if (logits[id] > bestVal) {
                bestVal = logits[id]
                bestId = id
            }
        }
        return bestId
    }

    private fun cloneFloatTensor(env: OrtEnvironment, src: OnnxTensor): OnnxTensor {
        val srcBuf = src.floatBuffer
        val direct = ByteBuffer.allocateDirect(srcBuf.remaining() * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        direct.put(srcBuf)
        (direct as java.nio.Buffer).rewind()
        return OnnxTensor.createTensor(env, direct, src.info.shape)
    }

    private fun createUseCacheTensor(env: OrtEnvironment, session: OrtSession, useCache: Boolean): OnnxTensor? {
        if ("use_cache_branch" !in session.inputNames) return null
        val rank = (session.inputInfo["use_cache_branch"]?.info as? TensorInfo)?.shape?.size ?: 1
        val payload: Any = when (rank) {
            0 -> java.lang.Boolean.valueOf(useCache)
            2 -> arrayOf(booleanArrayOf(useCache))
            else -> booleanArrayOf(useCache)
        }
        return OnnxTensor.createTensor(env, payload)
    }

    private suspend fun getOrLoadPairModel(pair: String, context: Context?, overrideRoot: File?): LoadedPairModel {
        loadedModels[pair]?.let { return it }
        return loadMutex.withLock {
            loadedModels[pair]?.let { return@withLock it }
            val pairDir = ensurePairDirOnDisk(pair, context, overrideRoot)
            val meta = parseMetaJson(File(pairDir, "meta.json"))
            val tokenizer = UnigramSentencePieceTokenizer.fromDirectory(pairDir, meta)
            val env = OrtEnvironment.getEnvironment()
            val loaded = OrtSession.SessionOptions().use { opts ->
                opts.setIntraOpNumThreads(2)
                opts.setInterOpNumThreads(1)
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                val enc = env.createSession(File(pairDir, "encoder.onnx").absolutePath, opts)
                val dec = try {
                    env.createSession(File(pairDir, "decoder.onnx").absolutePath, opts)
                } catch (t: Throwable) {
                    runCatching { enc.close() }
                    throw t
                }
                LoadedPairModel(meta, tokenizer, enc, dec)
            }
            loadedModels[pair] = loaded
            loaded
        }
    }

    private fun parseMetaJson(metaFile: File): MtModelMeta {
        val obj = RunNoteJson.parseToJsonElement(metaFile.readText(Charsets.UTF_8)).jsonObject
        val padId = obj["padId"]?.jsonPrimitive?.intOrNull ?: 0
        return MtModelMeta(
            type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "bergamot_ssru",
            eosId = obj["eosId"]?.jsonPrimitive?.intOrNull ?: 0,
            padId = padId,
            decoderStartId = obj["decoderStartId"]?.jsonPrimitive?.intOrNull ?: padId,
            unkId = obj["unkId"]?.jsonPrimitive?.intOrNull ?: 1,
            depth = obj["depth"]?.jsonPrimitive?.intOrNull ?: 4,
            dim = obj["dim"]?.jsonPrimitive?.intOrNull ?: 384,
        )
    }

    private fun resolveLocalRootDir(overrideRoot: File?): File? {
        if (overrideRoot != null && overrideRoot.isDirectory) return overrideRoot
        return listOf(File("src/main/assets/$MT_ASSET_ROOT"), File("app/src/main/assets/$MT_ASSET_ROOT"))
            .firstOrNull { dir -> dir.isDirectory && ALL_PAIRS.all { isPairDirComplete(File(dir, it)) } }
    }

    private fun isPairDirComplete(pairDir: File): Boolean =
        pairDir.isDirectory && REQUIRED_PAIR_FILES.all { File(pairDir, it).let { f -> f.isFile && f.length() > 0L } }

    private fun ensurePairDirOnDisk(pair: String, context: Context?, overrideRoot: File?): File {
        if (overrideRoot != null) {
            val dir = File(overrideRoot, pair)
            check(isPairDirComplete(dir)) { "本地翻译模型不完整: $pair" }
            return dir
        }
        resolveLocalRootDir(null)?.let { localRoot ->
            val dir = File(localRoot, pair)
            if (isPairDirComplete(dir)) return dir
        }
        val ctx = OfflineAiEngine.resolveContext(context) ?: error("离线翻译引擎未就绪")
        val targetDir = File(File(ctx.filesDir, MT_ASSET_ROOT), pair)
        val marker = File(targetDir, EXTRACT_MARKER)
        if (marker.isFile && isPairDirComplete(targetDir)) return targetDir
        targetDir.mkdirs()
        val buf = ByteArray(65_536)
        for (fileName in REQUIRED_PAIR_FILES) {
            val dest = File(targetDir, fileName)
            if (marker.isFile && dest.isFile && dest.length() > 0L) continue
            val tmp = File(targetDir, "$fileName.tmp")
            ctx.assets.open("$MT_ASSET_ROOT/$pair/$fileName").use { input ->
                FileOutputStream(tmp).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            if (dest.exists()) dest.delete()
            check(tmp.renameTo(dest)) { "提取离线翻译模型失败: $pair/$fileName" }
        }
        marker.writeText("4.3.1", Charsets.UTF_8)
        return targetDir
    }
}

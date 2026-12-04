package com.yellowdking.runnote.sync

import com.yellowdking.synctool.client.ActiveRoomSession
import com.yellowdking.synctool.client.DeliveryMode
import com.yellowdking.synctool.client.HsM1Wire
import com.yellowdking.synctool.client.PairBindWire
import com.yellowdking.synctool.client.PairOptions
import com.yellowdking.synctool.client.PipeCtrlWire
import com.yellowdking.synctool.client.ReceiveOptions
import com.yellowdking.synctool.client.RoomJoinResp
import com.yellowdking.synctool.client.RoomM1Probe
import com.yellowdking.synctool.client.RoomMessageWire
import com.yellowdking.synctool.client.SendResult
import com.yellowdking.synctool.client.SyncClient
import com.yellowdking.synctool.client.buildLocalPairBind
import com.yellowdking.synctool.client.claimInFlightMsgId
import com.yellowdking.synctool.client.closeRoomBestEffort
import com.yellowdking.synctool.client.decodeAndOpenPeerPairBind
import com.yellowdking.synctool.client.deleteRelayDepositTokenBestEffort
import com.yellowdking.synctool.client.joinRoom
import com.yellowdking.synctool.client.openAndVerifySealedHeader
import com.yellowdking.synctool.client.parseRoomInput
import com.yellowdking.synctool.client.postRoomMessage
import com.yellowdking.synctool.client.prepareParcel
import com.yellowdking.synctool.client.pullAndVerifyBlobs
import com.yellowdking.synctool.client.pullAndVerifyManifest
import com.yellowdking.synctool.client.releaseInFlightMsgId
import com.yellowdking.synctool.client.runInitiatorHandshake
import com.yellowdking.synctool.client.runResponderHandshake
import com.yellowdking.synctool.client.streamPipeChunk
import com.yellowdking.synctool.client.uploadAllPipeParts
import com.yellowdking.synctool.client.verifyAndSavePeerBind
import com.yellowdking.synctool.client.verifyOneshotPipeAck
import com.yellowdking.synctool.client.verifyPeerBindCardOnly
import com.yellowdking.synctool.client.waitForPeerRoomMessage
import com.yellowdking.synctool.crypto.CryptoException
import com.yellowdking.synctool.crypto.Handshake
import com.yellowdking.synctool.crypto.KeysAndAuth
import com.yellowdking.synctool.crypto.SealedHeader
import com.yellowdking.synctool.crypto.SealedHeaderOpenResult
import com.yellowdking.synctool.envelope.DeviceCard
import com.yellowdking.synctool.envelope.DirectRoomInitPayload
import com.yellowdking.synctool.envelope.ErrorCode
import com.yellowdking.synctool.envelope.Manifest
import com.yellowdking.synctool.envelope.ManifestCodec
import com.yellowdking.synctool.envelope.PairBindPayload
import com.yellowdking.synctool.envelope.ParcelInput
import com.yellowdking.synctool.envelope.PartLayout
import com.yellowdking.synctool.envelope.PipeAckPayload
import com.yellowdking.synctool.envelope.PipeStartPayload
import com.yellowdking.synctool.envelope.ReceivedParcel
import com.yellowdking.synctool.envelope.SyncError
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive

sealed class RoomJoinOutcome {
    data class Paired(val card: DeviceCard) : RoomJoinOutcome()
    data class Received(val parcel: ReceivedParcel) : RoomJoinOutcome()
}

internal fun wrapSasInputWithRetry(
    onSasInput: (suspend () -> String)?,
    onSasRetry: ((remainingAttempts: Int) -> Unit)?,
): (suspend () -> String)? {
    if (onSasInput == null) return null
    var callCount = 0
    return {
        callCount++
        if (callCount > 1) {
            onSasRetry?.invoke((4 - callCount).coerceAtLeast(1))
        }
        onSasInput()
    }
}

internal fun parseRoomInputCompat(pairInput: String): Pair<String, ByteArray> {
    val trimmed = pairInput.trim()
    val normalized = if (trimmed.lowercase().startsWith("synctool://oneshot")) {
        "synctool://pair" + trimmed.substring("synctool://oneshot".length)
    } else {
        trimmed
    }
    return parseRoomInput(normalized)
}

private fun isRoomCancelThrowable(t: Throwable): Boolean =
    t is CancellationException || (t is SyncError && t.code == ErrorCode.ERR_CANCELLED)

internal suspend fun SyncClient.waitForPeerOrCancelRoom(
    roomId: String,
    roomToken: String,
    expectedFrom: String,
    sinceSeq: Int,
): Pair<RoomMessageWire, Int> {
    return try {
        waitForPeerRoomMessage(roomId, roomToken, expectedFrom, sinceSeq)
    } catch (t: Throwable) {
        if (isRoomCancelThrowable(t)) {
            closeRoomBestEffort(roomId, roomToken, "cancelled")
        }
        throw t
    }
}

internal suspend fun SyncClient.joinAndReadRawM1CancelSafe(roomId: String): Pair<RoomJoinResp, ByteArray> {
    var joined = joinRoom(roomId)
    if (joined.messages.isEmpty()) {
        val (m1Wire, nextSeq) = waitForPeerOrCancelRoom(roomId, joined.receiverToken, "sender", joined.seq)
        joined = joined.copy(seq = nextSeq, messages = listOf(m1Wire))
    }
    val rawM1 = try {
        KeysAndAuth.b64uDecode(joined.messages[0].msgB64)
    } catch (_: Exception) {
        closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
        throw SyncError(ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED, rawMessage = "decode M1 base64url")
    }
    return joined to rawM1
}

internal suspend fun SyncClient.initiateDeviceBindCancelSafe(
    options: PairOptions,
    onSasRetry: ((remainingAttempts: Int) -> Unit)? = null,
): DeviceCard = withActiveCall {
    val st = ensureInitialized()
    val effOptions = options.copy(onSASInput = wrapSasInputWithRetry(options.onSASInput, onSasRetry))
    val sess = runInitiatorHandshake(st, Handshake.PURPOSE_PAIR, effOptions)
    var registeredTokenId = ""
    var bindSucceeded = false
    try {
        val localBind = buildLocalPairBind(st, effOptions.label)
        registeredTokenId = localBind.inboundTokenId

        val myJson = ManifestCodec.json.encodeToString(PairBindPayload.serializer(), localBind.payload)
            .toByteArray(StandardCharsets.UTF_8)
        val ctA = try {
            Handshake.sealPairBind(sess.hs.sessionKey, sess.hs.prk, sess.hs.th, isInitiator = true, plaintext = myJson)
        } finally {
            KeysAndAuth.zeroBytes(myJson)
        }
        val frameA = ManifestCodec.json.encodeToString(
            PairBindWire.serializer(),
            PairBindWire(ct = KeysAndAuth.b64uEncode(ctA)),
        ).toByteArray(StandardCharsets.UTF_8)

        sess.lastSeq = postRoomMessage(sess.roomId, sess.token, "handshake", frameA)

        val (peerMsg, _) = waitForPeerOrCancelRoom(sess.roomId, sess.token, "receiver", sess.lastSeq)
        val peerBind = decodeAndOpenPeerPairBind(sess, peerMsg, fromInitiator = false)
        val card = verifyAndSavePeerBind(st, peerBind, localBind.inboundTokenId, localBind.inboundTokenHash)
        bindSucceeded = true
        closeRoomBestEffort(sess.roomId, sess.token, "completed")
        card
    } finally {
        sess.hs.zero()
        if (!bindSucceeded && registeredTokenId.isNotEmpty()) {
            deleteRelayDepositTokenBestEffort(st, registeredTokenId)
        }
    }
}

private suspend fun SyncClient.completeResponderBindCancelSafe(
    st: SyncClient.InitializedState,
    joined: RoomJoinResp,
    m1: HsM1Wire,
    oob: ByteArray,
    options: PairOptions,
): DeviceCard {
    val sess = runResponderHandshake(joined, m1, oob, options.onSASDisplay, options.onSASConfirm)
    var registeredTokenId = ""
    var bindSucceeded = false
    try {
        val (peerMsg, nextSeq) = waitForPeerOrCancelRoom(sess.roomId, sess.token, "sender", sess.lastSeq)
        sess.lastSeq = nextSeq
        val peerBind = decodeAndOpenPeerPairBind(sess, peerMsg, fromInitiator = true)
        verifyPeerBindCardOnly(peerBind, sess.roomId, sess.token)

        val localBind = buildLocalPairBind(st, options.label)
        registeredTokenId = localBind.inboundTokenId

        val myJson = ManifestCodec.json.encodeToString(PairBindPayload.serializer(), localBind.payload)
            .toByteArray(StandardCharsets.UTF_8)
        val ctB = try {
            Handshake.sealPairBind(sess.hs.sessionKey, sess.hs.prk, sess.hs.th, isInitiator = false, plaintext = myJson)
        } finally {
            KeysAndAuth.zeroBytes(myJson)
        }
        val frameB = ManifestCodec.json.encodeToString(
            PairBindWire.serializer(),
            PairBindWire(ct = KeysAndAuth.b64uEncode(ctB)),
        ).toByteArray(StandardCharsets.UTF_8)

        postRoomMessage(sess.roomId, sess.token, "handshake", frameB)
        val card = verifyAndSavePeerBind(st, peerBind, localBind.inboundTokenId, localBind.inboundTokenHash)
        bindSucceeded = true
        return card
    } finally {
        sess.hs.zero()
        if (!bindSucceeded && registeredTokenId.isNotEmpty()) {
            deleteRelayDepositTokenBestEffort(st, registeredTokenId)
        }
    }
}

internal suspend fun SyncClient.acceptDeviceBindCancelSafe(
    pairInput: String,
    options: PairOptions = PairOptions(),
): DeviceCard = withActiveCall {
    val st = ensureInitialized()
    val (roomId, oob) = parseRoomInputCompat(pairInput)
    try {
        val (joined, rawM1) = joinAndReadRawM1CancelSafe(roomId)
        val m1 = try {
            ManifestCodec.json.decodeFromString(HsM1Wire.serializer(), String(rawM1, StandardCharsets.UTF_8))
        } catch (_: Exception) {
            closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
            throw SyncError(ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED, rawMessage = "invalid M1 json")
        }
        if (m1.protoV != 1) {
            closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
            val code = if (m1.protoV > 1) ErrorCode.ERR_UNSUPPORTED_VERSION else ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED
            throw SyncError(code, rawMessage = "invalid M1 proto_v ${m1.protoV}")
        }
        if (m1.purpose != Handshake.PURPOSE_PAIR) {
            closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
            throw SyncError(ErrorCode.ERR_INVALID_STATE, rawMessage = "room purpose is not pair")
        }
        completeResponderBindCancelSafe(st, joined, m1, oob, options)
    } finally {
        KeysAndAuth.zeroBytes(oob)
    }
}

internal suspend fun SyncClient.startOneShotSendCancelSafe(
    parcel: ParcelInput,
    options: PairOptions = PairOptions(),
    onSasRetry: ((remainingAttempts: Int) -> Unit)? = null,
): SendResult = withActiveCall {
    val st = ensureInitialized()
    val caps = capabilities()
    val blocksPerChunk = caps.streaming.blocksPerChunk.takeIf { it > 0 } ?: 16
    val prep = prepareParcel(st, parcel, blocksPerChunk)
    try {
        val effOptions = options.copy(onSASInput = wrapSasInputWithRetry(options.onSASInput, onSasRetry))
        val sess: ActiveRoomSession = runInitiatorHandshake(st, Handshake.PURPOSE_ONESHOT, effOptions)
        val (p0Key, p0Np) = Handshake.deriveOneshotPart0Keys(sess.hs.sessionKey, prep.msgIdRaw)
        val (ctrlKey, ctrlNp) = Handshake.derivePipeCtrlKeys(sess.hs.th, sess.hs.sessionKey)
        try {
            val startCmd = ManifestCodec.json.encodeToString(
                PipeStartPayload.serializer(),
                PipeStartPayload(msgId = prep.msgId, blocksPerChunk = blocksPerChunk, parts = prep.parts),
            ).toByteArray(StandardCharsets.UTF_8)
            val startCt = Handshake.sealPipeCtrl(ctrlKey, ctrlNp, sess.hs.th, 0L, startCmd)
            val ctrlFrame = ManifestCodec.json.encodeToString(
                PipeCtrlWire.serializer(),
                PipeCtrlWire(ctrlSeq = 0L, ct = KeysAndAuth.b64uEncode(startCt)),
            ).toByteArray(StandardCharsets.UTF_8)
            sess.lastSeq = postRoomMessage(sess.roomId, sess.token, "control", ctrlFrame)

            try {
                uploadAllPipeParts(sess.pipeId, sess.token, prep, p0Key, p0Np, blocksPerChunk, effOptions.onProgress)
            } catch (t: Throwable) {
                closeRoomBestEffort(sess.roomId, sess.token, "cancelled")
                throw t
            }

            val (ackWire, _) = waitForPeerOrCancelRoom(sess.roomId, sess.token, "receiver", sess.lastSeq)
            verifyOneshotPipeAck(sess, ctrlKey, ctrlNp, ackWire, prep.msgId)
            closeRoomBestEffort(sess.roomId, sess.token, "completed")
            SendResult(mode = DeliveryMode.PIPE, msgId = prep.msgId, roomId = sess.roomId, totalBytes = prep.totalEnc)
        } finally {
            KeysAndAuth.zeroBytes(p0Key, p0Np, ctrlKey, ctrlNp)
            sess.hs.zero()
        }
    } finally {
        prep.zero()
    }
}

private suspend fun SyncClient.downloadPipeParcelWithPreview(
    st: SyncClient.InitializedState,
    pipeId: String,
    recvToken: String,
    msgIdRaw16: ByteArray,
    msgIdHex: String,
    p0Key32: ByteArray,
    p0Np7: ByteArray,
    opened: SealedHeaderOpenResult?,
    parts: List<PartLayout>,
    blocksPerChunk: Int,
    options: ReceiveOptions,
    onManifestReady: ((Manifest) -> Unit)?,
): ReceivedParcel {
    val partMap = parts.associateBy { it.partId }
    if (parts.size != partMap.size) {
        throw SyncError(ErrorCode.ERR_MANIFEST_INVALID, rawMessage = "duplicate part_id in pipe parts")
    }
    val totalBytes = parts.sumOf { it.totalBytes }
    val p0Layout = partMap[0]
        ?: throw SyncError(ErrorCode.ERR_MANIFEST_INVALID, rawMessage = "missing part_id=0 layout")
    if (p0Layout.chunkCount <= 0) {
        throw SyncError(ErrorCode.ERR_MANIFEST_INVALID, rawMessage = "invalid part_id=0 chunk_count")
    }

    suspend fun getPipeChunkBytes(txIdx: Int): ByteArray {
        val out = ByteArrayOutputStream()
        streamPipeChunk(pipeId, recvToken, 0, txIdx) { buf, len ->
            out.write(buf, 0, len)
        }
        return out.toByteArray()
    }

    val (manifest, _) = pullAndVerifyManifest(
        msgIdRaw16, msgIdHex, p0Key32, p0Np7, p0Layout, opened, ::getPipeChunkBytes,
    )

    if (parts.size != 1 + manifest.blobs.size || partMap.size != 1 + manifest.blobs.size) {
        throw SyncError(
            code = ErrorCode.ERR_MANIFEST_INVALID,
            rawMessage = "pipe parts count (${parts.size}) does not match 1 + manifest.blobs.size (${1 + manifest.blobs.size})",
        )
    }

    if (!options.appId.isNullOrEmpty() && manifest.appId != options.appId) {
        throw SyncError(
            code = ErrorCode.ERR_MANIFEST_INVALID,
            rawMessage = "parcel app_id ${manifest.appId} does not match expected ${options.appId}",
        )
    }

    onManifestReady?.invoke(manifest)

    val receivedBlobs = pullAndVerifyBlobs(
        st = st, itemId = "", expiresAt = 0L, msgIdRaw16 = msgIdRaw16, manifest = manifest,
        partMap = partMap, totalBytes = totalBytes, initialDoneBytes = p0Layout.totalBytes,
        mode = DeliveryMode.PIPE,
        blocksPerChunk = blocksPerChunk,
        streamChunkToSink = { partId, txIdx, sink -> streamPipeChunk(pipeId, recvToken, partId, txIdx, sink) },
        onProgress = options.onProgress,
    )

    return ReceivedParcel(manifest = manifest, blobs = receivedBlobs)
}

private suspend fun SyncClient.receiveOneShotJoinedWithPreview(
    st: SyncClient.InitializedState,
    joined: RoomJoinResp,
    m1: HsM1Wire,
    oob: ByteArray,
    options: ReceiveOptions,
    onManifestReady: ((Manifest) -> Unit)?,
): ReceivedParcel {
    val sess = runResponderHandshake(joined, m1, oob, options.onSASDisplay, options.onSASConfirm)
    val (ctrlKey, ctrlNp) = Handshake.derivePipeCtrlKeys(sess.hs.th, sess.hs.sessionKey)
    try {
        val (startWire, nextSeq) = waitForPeerOrCancelRoom(sess.roomId, sess.token, "sender", sess.lastSeq)
        sess.lastSeq = nextSeq

        val cw = try {
            val raw = KeysAndAuth.b64uDecode(startWire.msgB64)
            ManifestCodec.json.decodeFromString(PipeCtrlWire.serializer(), String(raw, StandardCharsets.UTF_8))
        } catch (_: Exception) {
            closeRoomBestEffort(sess.roomId, sess.token, "verify_failed")
            throw SyncError(ErrorCode.ERR_CRYPTO_DECRYPT_FAILED, rawMessage = "decode pipe_start")
        }
        val ctBytes = try {
            KeysAndAuth.b64uDecode(cw.ct)
        } catch (_: Exception) {
            closeRoomBestEffort(sess.roomId, sess.token, "verify_failed")
            throw SyncError(ErrorCode.ERR_CRYPTO_DECRYPT_FAILED, rawMessage = "decode pipe_start ct")
        }
        val ptStart = try {
            Handshake.openPipeCtrlVerified(
                ctrlKey, ctrlNp, sess.hs.th, cw.ctrlSeq,
                fromInitiator = true, lastSeenSeq = -1L, ciphertext = ctBytes,
            )
        } catch (e: CryptoException) {
            closeRoomBestEffort(sess.roomId, sess.token, "verify_failed")
            throw SyncError(ErrorCode.ERR_CRYPTO_DECRYPT_FAILED, rawMessage = "decrypt pipe_start", rawCause = e)
        }
        val startCmd = try {
            ManifestCodec.json.decodeFromString(PipeStartPayload.serializer(), String(ptStart, StandardCharsets.UTF_8))
        } catch (_: Exception) {
            closeRoomBestEffort(sess.roomId, sess.token, "verify_failed")
            throw SyncError(ErrorCode.ERR_CRYPTO_DECRYPT_FAILED, rawMessage = "parse pipe_start JSON")
        }
        if (startCmd.op != "pipe_start" || !KeysAndAuth.isLowerHex(startCmd.msgId, 32) || startCmd.blocksPerChunk <= 0) {
            closeRoomBestEffort(sess.roomId, sess.token, "verify_failed")
            throw SyncError(ErrorCode.ERR_MANIFEST_INVALID, rawMessage = "invalid pipe_start payload")
        }

        val msgIdRaw = KeysAndAuth.fromHex(startCmd.msgId)
        val (p0Key, p0Np) = Handshake.deriveOneshotPart0Keys(sess.hs.sessionKey, msgIdRaw)
        try {
            val parcel = try {
                downloadPipeParcelWithPreview(
                    st, sess.pipeId, sess.token, msgIdRaw, startCmd.msgId,
                    p0Key, p0Np, opened = null, parts = startCmd.parts,
                    blocksPerChunk = startCmd.blocksPerChunk, options = options, onManifestReady = onManifestReady,
                )
            } catch (t: Throwable) {
                closeRoomBestEffort(sess.roomId, sess.token, "cancelled")
                throw t
            }

            val ackCmd = ManifestCodec.json.encodeToString(PipeAckPayload.serializer(), PipeAckPayload(msgId = startCmd.msgId))
                .toByteArray(StandardCharsets.UTF_8)
            val ackCt = Handshake.sealPipeCtrl(ctrlKey, ctrlNp, sess.hs.th, 1L, ackCmd)
            val ackFrame = ManifestCodec.json.encodeToString(
                PipeCtrlWire.serializer(),
                PipeCtrlWire(ctrlSeq = 1L, ct = KeysAndAuth.b64uEncode(ackCt)),
            ).toByteArray(StandardCharsets.UTF_8)
            postRoomMessage(sess.roomId, sess.token, "control", ackFrame)
            return parcel
        } finally {
            KeysAndAuth.zeroBytes(p0Key, p0Np)
        }
    } finally {
        KeysAndAuth.zeroBytes(ctrlKey, ctrlNp)
        sess.hs.zero()
    }
}

private suspend fun SyncClient.receiveDirectJoinedWithPreview(
    st: SyncClient.InitializedState,
    joined: RoomJoinResp,
    initPayload: DirectRoomInitPayload,
    options: ReceiveOptions,
    onManifestReady: ((Manifest) -> Unit)?,
): ReceivedParcel {
    val roomId = joined.roomId
    val token = joined.receiverToken
    if (initPayload.blocksPerChunk <= 0) {
        closeRoomBestEffort(roomId, token, "verify_failed")
        throw SyncError(ErrorCode.ERR_MANIFEST_INVALID, rawMessage = "invalid direct blocks_per_chunk")
    }
    val hdrBytes = try {
        KeysAndAuth.b64uDecode(initPayload.sealedHeader)
    } catch (_: Exception) {
        closeRoomBestEffort(roomId, token, "verify_failed")
        throw SyncError(ErrorCode.ERR_CRYPTO_SIGNATURE_INVALID, rawMessage = "invalid sealed_header base64url")
    }
    if (hdrBytes.size != SealedHeader.SEALED_HEADER_SIZE) {
        closeRoomBestEffort(roomId, token, "verify_failed")
        throw SyncError(ErrorCode.ERR_CRYPTO_SIGNATURE_INVALID, rawMessage = "invalid sealed_header length")
    }

    val opened = try {
        openAndVerifySealedHeader(st, hdrBytes)
    } catch (t: Throwable) {
        closeRoomBestEffort(roomId, token, "verify_failed")
        throw t
    }

    var claimed = false
    try {
        claimInFlightMsgId(opened.msgId)
        claimed = true
        if (keyStore.hasSeenMsgId(opened.msgId)) {
            throw SyncError(
                code = ErrorCode.ERR_MSG_REPLAY_DETECTED,
                rawMessage = "msg_id already processed (replay rejected)",
                rawDetails = mapOf("msg_id" to JsonPrimitive(opened.msgId)),
            )
        }
        val parcel = try {
            downloadPipeParcelWithPreview(
                st, joined.pipeId, token, opened.msgIdRaw, opened.msgId,
                opened.part0Key, opened.part0NoncePrefix, opened, initPayload.parts,
                blocksPerChunk = initPayload.blocksPerChunk, options = options, onManifestReady = onManifestReady,
            )
        } catch (se: SyncError) {
            val reason = if (se.isSecurityAlert || se.isAuthError) "verify_failed" else "cancelled"
            closeRoomBestEffort(roomId, token, reason)
            throw se
        } catch (t: Throwable) {
            closeRoomBestEffort(roomId, token, "cancelled")
            throw t
        }

        keyStore.markSeenMsgId(opened.msgId, opened.createdAt, System.currentTimeMillis() / 1000L)
        val ackMac = SealedHeader.computeDirectAckMac(opened.part0Key, opened.msgIdRaw)
        val ackBytes = ManifestCodec.json.encodeToString(
            PipeAckPayload.serializer(),
            PipeAckPayload(msgId = opened.msgId, ackMac = KeysAndAuth.b64uEncode(ackMac)),
        ).toByteArray(StandardCharsets.UTF_8)
        KeysAndAuth.zeroBytes(ackMac)
        postRoomMessage(roomId, token, "control", ackBytes)
        return parcel
    } finally {
        if (claimed) releaseInFlightMsgId(opened.msgId)
        opened.zero()
    }
}

internal suspend fun SyncClient.receiveOneShotWithPreview(
    pairInput: String,
    options: ReceiveOptions = ReceiveOptions(),
    onManifestReady: ((Manifest) -> Unit)? = null,
): ReceivedParcel = withActiveCall {
    val st = ensureInitialized()
    val (roomId, oob) = parseRoomInputCompat(pairInput)
    try {
        val (joined, rawM1) = joinAndReadRawM1CancelSafe(roomId)
        val probe = try {
            ManifestCodec.json.decodeFromString(RoomM1Probe.serializer(), String(rawM1, StandardCharsets.UTF_8))
        } catch (_: Exception) {
            closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
            throw SyncError(ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED, rawMessage = "invalid room M1 frame")
        }
        if (probe.protoV != 1) {
            closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
            val code = if (probe.protoV > 1) ErrorCode.ERR_UNSUPPORTED_VERSION else ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED
            throw SyncError(code, rawMessage = "unsupported room M1 proto_v ${probe.protoV}")
        }
        if (probe.mode == Handshake.MODE_DIRECT && probe.purpose == Handshake.PURPOSE_DIRECT) {
            val initPayload = try {
                ManifestCodec.json.decodeFromString(DirectRoomInitPayload.serializer(), String(rawM1, StandardCharsets.UTF_8))
            } catch (_: Exception) {
                closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
                throw SyncError(ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED, rawMessage = "invalid direct M1 payload")
            }
            return@withActiveCall receiveDirectJoinedWithPreview(st, joined, initPayload, options, onManifestReady)
        }
        val m1 = try {
            ManifestCodec.json.decodeFromString(HsM1Wire.serializer(), String(rawM1, StandardCharsets.UTF_8))
        } catch (_: Exception) {
            closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
            throw SyncError(ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED, rawMessage = "invalid handshake M1")
        }
        if (m1.purpose != Handshake.PURPOSE_ONESHOT) {
            closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
            throw SyncError(ErrorCode.ERR_INVALID_STATE, rawMessage = "unexpected room purpose for receive")
        }
        receiveOneShotJoinedWithPreview(st, joined, m1, oob, options, onManifestReady)
    } finally {
        KeysAndAuth.zeroBytes(oob)
    }
}

internal suspend fun SyncClient.acceptAnyRoom(
    pairInput: String,
    pairOptions: PairOptions = PairOptions(),
    receiveOptions: ReceiveOptions = ReceiveOptions(),
    onManifestReady: ((Manifest) -> Unit)? = null,
): RoomJoinOutcome = withActiveCall {
    val st = ensureInitialized()
    val (roomId, oob) = parseRoomInputCompat(pairInput)
    try {
        val (joined, rawM1) = joinAndReadRawM1CancelSafe(roomId)
        val probe = try {
            ManifestCodec.json.decodeFromString(RoomM1Probe.serializer(), String(rawM1, StandardCharsets.UTF_8))
        } catch (_: Exception) {
            closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
            throw SyncError(ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED, rawMessage = "invalid room M1 frame")
        }
        if (probe.protoV != 1) {
            closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
            val code = if (probe.protoV > 1) ErrorCode.ERR_UNSUPPORTED_VERSION else ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED
            throw SyncError(code, rawMessage = "unsupported room M1 proto_v ${probe.protoV}")
        }

        if (probe.mode == Handshake.MODE_DIRECT && probe.purpose == Handshake.PURPOSE_DIRECT) {
            val initPayload = try {
                ManifestCodec.json.decodeFromString(DirectRoomInitPayload.serializer(), String(rawM1, StandardCharsets.UTF_8))
            } catch (_: Exception) {
                closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
                throw SyncError(ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED, rawMessage = "invalid direct M1 payload")
            }
            val parcel = receiveDirectJoinedWithPreview(st, joined, initPayload, receiveOptions, onManifestReady)
            return@withActiveCall RoomJoinOutcome.Received(parcel)
        }

        val m1 = try {
            ManifestCodec.json.decodeFromString(HsM1Wire.serializer(), String(rawM1, StandardCharsets.UTF_8))
        } catch (_: Exception) {
            closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
            throw SyncError(ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED, rawMessage = "invalid handshake M1")
        }

        when (m1.purpose) {
            Handshake.PURPOSE_PAIR -> {
                val card = completeResponderBindCancelSafe(st, joined, m1, oob, pairOptions)
                RoomJoinOutcome.Paired(card)
            }
            Handshake.PURPOSE_ONESHOT -> {
                val mergedRecvOpts = receiveOptions.copy(
                    onSASDisplay = receiveOptions.onSASDisplay ?: pairOptions.onSASDisplay,
                    onSASConfirm = receiveOptions.onSASConfirm ?: pairOptions.onSASConfirm,
                )
                val parcel = receiveOneShotJoinedWithPreview(st, joined, m1, oob, mergedRecvOpts, onManifestReady)
                RoomJoinOutcome.Received(parcel)
            }
            else -> {
                closeRoomBestEffort(roomId, joined.receiverToken, "verify_failed")
                throw SyncError(ErrorCode.ERR_INVALID_STATE, rawMessage = "unsupported room purpose ${m1.purpose}")
            }
        }
    } finally {
        KeysAndAuth.zeroBytes(oob)
    }
}

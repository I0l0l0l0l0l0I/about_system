package com.v2ray.ang

import com.google.gson.JsonParser
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object CryptoPhotoKey {

    // Единый мастер-секрет (256 бит). Точно такой же используется в Telegram Serverless боте.
    private const val MASTER_SECRET_HEX =
        "9c3f7a12e8b405d92a6e4f1b7c8d30a5e2f94b1c6d7a803f5b2e9c1d4a7f6083"

    private const val CHUNK_TYPE = "abSy"
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )
    private val MAGIC = byteArrayOf('A'.code.toByte(), 'S'.code.toByte(), 'Y'.code.toByte(), '1'.code.toByte())

    data class DecodedKey(
        val configForImport: String,
        val profileName: String
    )

    fun extractAndDecrypt(pngBytes: ByteArray): Result<DecodedKey> {
        return runCatching {
            require(pngBytes.size > 8 && pngBytes.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE)) {
                "Файл не является PNG-изображением"
            }

            val payload = findChunkPayload(pngBytes, CHUNK_TYPE)
                ?: error("В картинке нет зашифрованного ключа")

            // Формат: MAGIC (4) + IV (16) + CIPHERTEXT (>=1) + HMAC-SHA256 (32)
            require(payload.size > 4 + 16 + 32) {
                "Повреждённый формат ключа"
            }

            val magic = payload.copyOfRange(0, 4)
            require(magic.contentEquals(MAGIC)) {
                "Неподдерживаемая версия ключа"
            }

            val iv = payload.copyOfRange(4, 20)
            val macStart = payload.size - 32
            val ciphertext = payload.copyOfRange(20, macStart)
            val actualMac = payload.copyOfRange(macStart, payload.size)

            val masterKey = hexToBytes(MASTER_SECRET_HEX)
            val encKey = deriveSubKey(masterKey, "ENC")
            val macKey = deriveSubKey(masterKey, "MAC")

            val macInput = payload.copyOfRange(0, macStart)
            val expectedMac = hmacSha256(macKey, macInput)
            require(MessageDigest.isEqual(expectedMac, actualMac)) {
                "Неверный ключ или повреждённый файл"
            }

            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(encKey, "AES"), IvParameterSpec(iv))
            val plainBytes = cipher.doFinal(ciphertext)
            val rawText = String(plainBytes, Charsets.UTF_8).trim()
            require(rawText.isNotEmpty()) { "Пустой конфиг внутри ключа" }

            val importText = if (rawText.startsWith("{")) "[$rawText]" else rawText
            val remarks = extractRemarks(rawText)

            DecodedKey(
                configForImport = importText,
                profileName = remarks
            )
        }
    }

    private fun findChunkPayload(png: ByteArray, targetType: String): ByteArray? {
        var offset = 8
        while (offset + 12 <= png.size) {
            val length = ByteBuffer.wrap(png, offset, 4)
                .order(ByteOrder.BIG_ENDIAN)
                .int
            if (length < 0) return null

            val dataStart = offset + 8
            val dataEndLong = dataStart.toLong() + length.toLong()
            val nextChunkLong = dataEndLong + 4L
            if (nextChunkLong > png.size.toLong()) return null

            val chunkType = String(png, offset + 4, 4, Charsets.US_ASCII)
            if (chunkType == targetType) {
                return png.copyOfRange(dataStart, dataEndLong.toInt())
            }
            if (chunkType == "IEND") {
                return null
            }
            offset = nextChunkLong.toInt()
        }
        return null
    }

    private fun extractRemarks(rawText: String): String {
        return try {
            val elem = JsonParser.parseString(rawText)
            val obj = when {
                elem.isJsonObject -> elem.asJsonObject
                elem.isJsonArray && elem.asJsonArray.size() > 0 && elem.asJsonArray[0].isJsonObject ->
                    elem.asJsonArray[0].asJsonObject
                else -> null
            }
            obj?.get("remarks")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                ?: "Профиль"
        } catch (_: Exception) {
            "Профиль"
        }
    }

    private fun deriveSubKey(master: ByteArray, label: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(master)
        digest.update(label.toByteArray(Charsets.UTF_8))
        return digest.digest()
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun hexToBytes(hex: String): ByteArray {
        val result = ByteArray(hex.length / 2)
        for (i in result.indices) {
            val index = i * 2
            result[i] = hex.substring(index, index + 2).toInt(16).toByte()
        }
        return result
    }
}
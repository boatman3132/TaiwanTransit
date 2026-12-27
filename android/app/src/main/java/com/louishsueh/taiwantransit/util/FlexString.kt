package com.louishsueh.taiwantransit.util

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.math.floor

/** 可容忍數字或字串的 JSON 欄位（開放資料欄位型別常不一致）。 */
@Serializable(with = FlexStringSerializer::class)
data class FlexString(val value: String = "") {
    val int: Int?
        get() {
            val text = value.trim()
            return text.toIntOrNull()
                // JSON 數字寫成 5.0 時也當整數
                ?: if ('.' in text) text.toDoubleOrNull()?.takeIf { it == floor(it) && it in -2e9..2e9 }?.toInt() else null
        }
    val double: Double? get() = value.trim().toDoubleOrNull()
}

/** 解析設定是 lenient，數字、布林值也能直接讀成字串 */
object FlexStringSerializer : KSerializer<FlexString> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("FlexString", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): FlexString = FlexString(decoder.decodeString())
    override fun serialize(encoder: Encoder, value: FlexString) = encoder.encodeString(value.value)
}

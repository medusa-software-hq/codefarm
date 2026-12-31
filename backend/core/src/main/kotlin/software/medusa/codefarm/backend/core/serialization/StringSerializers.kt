package software.medusa.codefarm.backend.core.serialization

import java.time.Instant
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Writes a [UUID] as its usual text. */
internal object UuidSerializer : KSerializer<UUID> {
  override val descriptor =
      PrimitiveSerialDescriptor("software.medusa.codefarm.Uuid", PrimitiveKind.STRING)

  override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.toString())

  override fun deserialize(decoder: Decoder): UUID = UUID.fromString(decoder.decodeString())
}

/** Writes an [Instant] in ISO 8601. */
internal object InstantSerializer : KSerializer<Instant> {
  override val descriptor =
      PrimitiveSerialDescriptor("software.medusa.codefarm.Instant", PrimitiveKind.STRING)

  override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())

  override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}

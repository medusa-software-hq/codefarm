package software.medusa.codefarm.backend.core

import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** A [UUID] as its usual string form. */
object UuidSerializer : KSerializer<UUID> {
  override val descriptor = PrimitiveSerialDescriptor("java.util.UUID", PrimitiveKind.STRING)

  override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.toString())

  override fun deserialize(decoder: Decoder): UUID = UUID.fromString(decoder.decodeString())
}

/** A new random ID's value, for the IDs below. */
fun newUuid(): UUID = UUID.randomUUID()

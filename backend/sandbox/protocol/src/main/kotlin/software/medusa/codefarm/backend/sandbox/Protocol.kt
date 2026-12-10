package software.medusa.codefarm.backend.sandbox

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import io.micronaut.serde.annotation.Serdeable

/**
 * What the worker asks of a sandbox's daemon. The daemon dials out to the worker, asking for the
 * next command and answering each with a [CommandResult]; nothing dials into the sandbox. Paths are
 * relative to the sandbox's workspace, unless absolute.
 */
@Serdeable
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes(
    JsonSubTypes.Type(value = Run::class, name = "run"),
    JsonSubTypes.Type(value = ReadFile::class, name = "read-file"),
    JsonSubTypes.Type(value = WriteFile::class, name = "write-file"),
    JsonSubTypes.Type(value = Receive::class, name = "receive"),
    JsonSubTypes.Type(value = Send::class, name = "send"),
)
sealed interface Command {
  val id: Long
}

/** Runs [command] with Bash in [directory], answering its exit code and what it printed. */
@Serdeable
data class Run(
    override val id: Long,
    val command: String,
    val directory: String,
    val timeoutSeconds: Long,
) : Command

/** Answers the file's content as its output. */
@Serdeable data class ReadFile(override val id: Long, val path: String) : Command

/** Writes the file, and the folders it's in, replacing it if it exists. */
@Serdeable
data class WriteFile(override val id: Long, val path: String, val content: String) : Command

/** Downloads the command's blob from the worker into the file at [path], e.g. a Git bundle. */
@Serdeable data class Receive(override val id: Long, val path: String) : Command

/** Uploads the file at [path] to the worker, as the command's blob. */
@Serdeable data class Send(override val id: Long, val path: String) : Command

/** How a command went: failed with [error], or done, with what it printed or read as [output]. */
@Serdeable
data class CommandResult(
    val output: String = "",
    /** A [Run]'s exit code; none if it timed out. */
    val exitCode: Int? = null,
    val error: String? = null,
)

/**
 * Where the daemon reaches the worker, under its sandbox URL, with its sandbox's token as a bearer
 * token, which names the sandbox.
 */
data object SandboxApi {
  const val prefix = "/impl/sandbox"

  /** `GET`: the next command, or 204 if none came for a while. */
  const val next = "$prefix/commands/next"

  /** `POST`: the [CommandResult] of the command. */
  fun result(commandId: Long) = "$prefix/commands/$commandId/result"

  /** `GET` for a [Receive], `PUT` for a [Send]: the command's blob. */
  fun blob(commandId: Long) = "$prefix/commands/$commandId/blob"
}

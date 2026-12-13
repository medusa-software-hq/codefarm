package software.medusa.codefarm.backend.common

import java.nio.file.Files
import java.nio.file.Path

/**
 * What a deployable is started with, read from its environment. Required, with no defaults: a
 * process started without one is misconfigured, and should fail to start rather than run on a
 * guess.
 */
fun requiredEnv(name: String): String =
    checkNotNull(System.getenv(name)?.takeIf { it.isNotBlank() }) { "$name is not set" }

/** The content of the file the environment variable [name] names, e.g. a mounted secret. */
fun requiredFileFromEnv(name: String): String = Files.readString(Path.of(requiredEnv(name))).trim()

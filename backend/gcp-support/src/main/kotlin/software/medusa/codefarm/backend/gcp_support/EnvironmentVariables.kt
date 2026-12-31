package software.medusa.codefarm.backend.gcp_support

/**
 * What the environment variable [name] is set to. It has no default: a process started without it
 * is misconfigured, and should fail to start rather than run on a guess.
 */
fun requiredEnvironmentVariable(name: String): String =
    checkNotNull(System.getenv(name)?.takeIf { it.isNotBlank() }) { "$name isn't set." }

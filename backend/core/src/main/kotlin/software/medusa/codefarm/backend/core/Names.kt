package software.medusa.codefarm.backend.core

import kotlinx.serialization.Serializable

/** A GitHub repository, as `owner/name`. */
@Serializable
@JvmInline
value class RepositoryName(val value: String) {
  init {
    require(pattern.matches(value)) { "Not owner/name: $value" }
  }

  companion object {
    private val pattern = Regex("^[A-Za-z0-9-]+/[A-Za-z0-9._-]+$")

    /** The name, if [value] is one. */
    fun parse(value: String): RepositoryName? =
        value.trim().takeIf { pattern.matches(it) }?.let(::RepositoryName)
  }
}

/** A Git commit's full SHA-1. */
@Serializable
@JvmInline
value class CommitHash(val value: String) {
  init {
    require(pattern.matches(value)) { "Not a commit hash: $value" }
  }

  private companion object {
    val pattern = Regex("^[0-9a-f]{40}$")
  }
}

/** What a reviewer, AI or human, asks the agent to change. */
@Serializable @JvmInline value class Feedback(val text: String)

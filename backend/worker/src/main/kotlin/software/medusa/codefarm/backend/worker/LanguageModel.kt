package software.medusa.codefarm.backend.worker

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

/** What answers inquiries. */
fun interface LanguageModel {
  /** Answers [question]; throws [LanguageModelException] if it can't. */
  suspend fun answer(question: String): String
}

class LanguageModelException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Stands in for a real model until there's one, taking its time to seem like heavy work. It
 * misbehaves on request, to show how the worker copes: it throws on questions with "fail" in them,
 * and never answers those with "hang".
 */
data object FakeLanguageModel : LanguageModel {
  private val thinkingTime = 10.seconds

  override suspend fun answer(question: String): String {
    if (question.contains("hang", ignoreCase = true)) awaitCancellation()
    delay(thinkingTime)
    if (question.contains("fail", ignoreCase = true)) {
      throw LanguageModelException("The fake model failed, as the question asked it to.")
    }
    return "Sunny, with a light breeze. (The fake model says this to everything.)"
  }
}

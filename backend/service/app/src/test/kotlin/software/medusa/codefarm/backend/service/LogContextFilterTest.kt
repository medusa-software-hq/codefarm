package software.medusa.codefarm.backend.service

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import org.slf4j.LoggerFactory
import software.medusa.codefarm.backend.common.callerEmailKey
import software.medusa.codefarm.backend.common.traceIdKey

/** Logs while handling a request, for the test to see what context the log gets. */
@Controller("/impl/api/logging")
class LoggingController {
  private val logger = LoggerFactory.getLogger(LoggingController::class.java)

  @Get
  fun log() {
    logger.info("Handling")
  }
}

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LogContextFilterTest {
  private val service = TestService(FixedCallerSource(localCaller))

  private val client
    get() = service.client

  @AfterAll fun stopService() = service.close()

  private val logger = LoggerFactory.getLogger(LoggingController::class.java) as Logger
  private val appender = ListAppender<ILoggingEvent>()

  @BeforeTest
  fun attachAppender() {
    appender.list.clear()
    appender.start()
    logger.addAppender(appender)
  }

  @AfterTest
  fun detachAppender() {
    logger.detachAppender(appender)
  }

  private fun logContextOf(request: HttpRequest<Any>): Map<String, String> {
    client.toBlocking().exchange(request, String::class.java)

    return appender.list.single().mdcPropertyMap
  }

  @Test
  fun `names the request's trace and caller in its logs`() {
    val logContext =
        logContextOf(
            HttpRequest.GET<Any>("/impl/api/logging")
                .header("traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"),
        )

    assertEquals(
        mapOf(
            traceIdKey to "0af7651916cd43dd8448eb211c80319c",
            callerEmailKey to localCaller.email,
        ),
        logContext,
    )
  }

  @Test
  fun `leaves out a malformed trace`() {
    val logContext =
        logContextOf(
            HttpRequest.GET<Any>("/impl/api/logging").header("traceparent", "00-not-a-trace-01"),
        )

    assertEquals(mapOf(callerEmailKey to localCaller.email), logContext)
  }
}

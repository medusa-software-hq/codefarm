package software.medusa.codefarm.backend.service

import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Produces

/** What the load balancer's health checks and Kubernetes' probes ask; open to anyone. */
@Controller("/healthz")
class HealthController {
  @Get @Produces(MediaType.TEXT_PLAIN) fun health(): String = "ok"
}

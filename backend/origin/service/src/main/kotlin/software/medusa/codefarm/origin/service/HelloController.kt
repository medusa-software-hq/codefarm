package software.medusa.codefarm.origin.service

import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Produces

@Controller("/impl/api")
class HelloController {
  @Get("/hello")
  @Produces(MediaType.TEXT_PLAIN)
  fun hello(request: HttpRequest<*>): String =
      "Hello, ${request.caller?.email}, from Codefarm's origin"
}

package software.medusa.codefarm.backend.web_api

import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import kotlinx.serialization.Serializable
import software.medusa.codefarm.backend.core.ApiKeyId
import software.medusa.codefarm.backend.domain_logic.ApiKeyDump
import software.medusa.codefarm.backend.domain_logic.ApiKeyService
import software.medusa.codefarm.backend.domain_logic.CreateApiKeyOutcome
import software.medusa.codefarm.backend.domain_logic.RevokeApiKeyOutcome

@Serializable class DumpApiKeysRequest

@Serializable data class DumpApiKeysResponse(val apiKeyDumps: List<ApiKeyDump>)

@Serializable data class CreateApiKeyRequest(val name: String)

/** The key itself is in the answer this once; only its hash is kept. */
@Serializable data class CreateApiKeyResponse(val id: ApiKeyId, val key: String)

@Serializable data class RevokeApiKeyRequest(val id: ApiKeyId)

@Serializable class RevokeApiKeyResponse

fun Route.apiKeyMethods(service: ApiKeyService) {
  rpc("dumpApiKeys") { caller, _: DumpApiKeysRequest ->
    ok(DumpApiKeysResponse(service.dumpApiKeys(caller)))
  }

  rpc("createApiKey") { caller, request: CreateApiKeyRequest ->
    when (val outcome = service.createApiKey(caller, request.name)) {
      is CreateApiKeyOutcome.Created -> ok(CreateApiKeyResponse(outcome.id, outcome.key))
      CreateApiKeyOutcome.BlankName ->
          error(HttpStatusCode.BadRequest, "blank_name", "Name the key after what it's for.")
    }
  }

  rpc("revokeApiKey") { caller, request: RevokeApiKeyRequest ->
    when (service.revokeApiKey(caller, request.id)) {
      RevokeApiKeyOutcome.Revoked -> ok(RevokeApiKeyResponse())
      RevokeApiKeyOutcome.NoSuchApiKey ->
          error(HttpStatusCode.NotFound, "no_such_api_key", "There is no such API key.")
    }
  }
}

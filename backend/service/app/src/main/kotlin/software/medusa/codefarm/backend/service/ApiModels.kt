package software.medusa.codefarm.backend.service

import software.medusa.codefarm.backend.service.api.models.Cycle
import software.medusa.codefarm.backend.service.api.models.CycleState
import software.medusa.codefarm.backend.service.api.models.CycleSummary
import software.medusa.codefarm.backend.service.api.models.Job
import software.medusa.codefarm.backend.service.api.models.JobKind
import software.medusa.codefarm.backend.service.api.models.JobState
import software.medusa.codefarm.backend.service.api.models.ListedRepository
import software.medusa.codefarm.backend.service.api.models.Message
import software.medusa.codefarm.backend.service.api.models.Stage
import software.medusa.codefarm.backend.service.api.models.Task
import software.medusa.codefarm.backend.service.api.models.TaskLink
import software.medusa.codefarm.backend.service.api.models.TaskNode
import software.medusa.codefarm.backend.service.api.models.TaskRepository
import software.medusa.codefarm.backend.service.api.models.ToolCall
import software.medusa.codefarm.backend.service.api.models.ToolCallFunction
import software.medusa.codefarm.backend.storage.ChatMessage
import software.medusa.codefarm.backend.storage.CycleSummary as StoredCycleSummary
import software.medusa.codefarm.backend.storage.CycleView
import software.medusa.codefarm.backend.storage.JobView
import software.medusa.codefarm.backend.storage.Repository
import software.medusa.codefarm.backend.storage.TaskLink as StoredTaskLink
import software.medusa.codefarm.backend.storage.TaskNode as StoredTaskNode
import software.medusa.codefarm.backend.storage.TaskRepository as StoredTaskRepository
import software.medusa.codefarm.backend.storage.TaskView
import software.medusa.codefarm.backend.storage.ToolCall as StoredToolCall

// What the storage keeps, as the API's OpenAPI document shows it. The stores name states by
// strings, which the document lists: one it doesn't is a bug, so it fails the request

/** The generated enum [E]'s constant for [value], which it writes as its string. */
private inline fun <reified E : Enum<E>> apiValue(value: String): E =
    checkNotNull(enumValues<E>().firstOrNull { it.toString() == value }) {
      "The API doesn't know the ${E::class.simpleName} $value"
    }

internal fun Repository.toApi() = ListedRepository(name)

internal fun StoredCycleSummary.toApi() =
    CycleSummary(id, number, apiValue<CycleState>(state), tasks, published)

internal fun StoredTaskNode.toApi() =
    TaskNode(id, title, apiValue<Stage>(stage), state?.let { apiValue<JobState>(it) }, dependsOn)

internal fun CycleView.toApi() =
    Cycle(id, number, apiValue<CycleState>(state), tasks.map { it.toApi() })

internal fun StoredTaskLink.toApi() = TaskLink(id, title, apiValue<Stage>(stage))

internal fun StoredTaskRepository.toApi() = TaskRepository(name, title, description, pullRequestUrl)

internal fun StoredToolCall.toApi() =
    ToolCall(id, ToolCallFunction(function.name, function.arguments), type)

internal fun ChatMessage.toApi() = Message(role, content, toolCalls?.map { it.toApi() }, toolCallId)

internal fun JobView.toApi() =
    Job(
        apiValue<JobKind>(kind),
        apiValue<JobState>(state),
        partial,
        step,
        error,
        approved,
        messages.map { it.toApi() },
    )

internal fun TaskView.toApi() =
    Task(
        id = id,
        title = title,
        description = description,
        branch = branch,
        aiReview = aiReview,
        humanReview = humanReview,
        stage = apiValue<Stage>(stage),
        repositories = repositories.map { it.toApi() },
        dependsOn = dependsOn.map { it.toApi() },
        dependents = dependents.map { it.toApi() },
        jobs = jobs.map { it.toApi() },
    )

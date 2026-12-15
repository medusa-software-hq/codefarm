package software.medusa.codefarm.backend.storage

import java.time.Instant
import software.medusa.codefarm.backend.core.CommitHash
import software.medusa.codefarm.backend.core.CycleId
import software.medusa.codefarm.backend.core.RepositoryId
import software.medusa.codefarm.backend.core.RepositoryName
import software.medusa.codefarm.backend.core.TaskId
import software.medusa.codefarm.backend.core.newUuid
import software.medusa.codefarm.backend.storage.jooq.Tables.REPOSITORIES
import software.medusa.codefarm.backend.storage.jooq.Tables.TASKS
import software.medusa.codefarm.backend.storage.jooq.Tables.TASK_DEPENDENCIES
import software.medusa.codefarm.backend.storage.jooq.Tables.TASK_REPOSITORIES

/** A task's pull request, once the agent opened it. */
data class StoredPullRequest(
    val number: Int,
    val title: String,
    val description: String,
    val lastPushedCommit: CommitHash?,
    val publishedAt: Instant?,
)

/** One of a task's repositories, in order, with its pull request there, if any. */
data class StoredTaskRepository(
    val id: RepositoryId,
    val name: RepositoryName,
    val pullRequest: StoredPullRequest?,
)

/** A task, as stored, with its edges into the graph and its repositories. */
data class StoredTask(
    val id: TaskId,
    val cycleId: CycleId,
    val title: String,
    val spec: String,
    val branch: String,
    val createdAt: Instant,
    /** The tasks it depends on. */
    val dependsOn: List<TaskId>,
    val repositories: List<StoredTaskRepository>,
) {
  /**
   * Whether its pull requests were published, which is what dependent tasks wait for. A repository
   * the work didn't change has none.
   */
  val isPublished: Boolean
    get() =
        repositories.any { it.pullRequest != null } &&
            repositories.all { it.pullRequest == null || it.pullRequest.publishedAt != null }
}

/** What a person writes for a task. */
data class StoredTaskDefinition(
    val title: String,
    val spec: String,
    /** In order. */
    val repositories: List<RepositoryId>,
)

/** Tasks, their graph and their repositories. */
class TaskStore {
  /** The cycle's tasks, in the order they were added. */
  fun listTasks(tx: ReadTransaction, id: CycleId): List<StoredTask> {
    val tasks =
        tx.dsl
            .selectFrom(TASKS)
            .where(TASKS.CYCLE_ID.eq(id.value))
            .orderBy(TASKS.CREATED_AT, TASKS.ID)
            .fetch()

    val dependencies =
        tx.dsl
            .select(TASK_DEPENDENCIES.TASK_ID, TASK_DEPENDENCIES.DEPENDS_ON_ID)
            .from(TASK_DEPENDENCIES)
            .join(TASKS)
            .on(TASKS.ID.eq(TASK_DEPENDENCIES.TASK_ID))
            .where(TASKS.CYCLE_ID.eq(id.value))
            .orderBy(TASK_DEPENDENCIES.DEPENDS_ON_ID)
            .fetch()
            .groupBy({ it.value1() }, { TaskId(it.value2()) })

    val repositories = listTaskRepositories(tx, id)

    return tasks.map {
      StoredTask(
          id = TaskId(it.id),
          cycleId = CycleId(it.cycleId),
          title = it.title,
          spec = it.spec,
          branch = it.branch,
          createdAt = it.createdAt.toInstant(),
          dependsOn = dependencies[it.id].orEmpty(),
          repositories = repositories[it.id].orEmpty(),
      )
    }
  }

  /** The repositories of the cycle's tasks, in order, by task. */
  private fun listTaskRepositories(tx: ReadTransaction, id: CycleId) =
      tx.dsl
          .select(TASK_REPOSITORIES.asterisk(), REPOSITORIES.NAME)
          .from(TASK_REPOSITORIES)
          .join(REPOSITORIES)
          .on(REPOSITORIES.ID.eq(TASK_REPOSITORIES.REPOSITORY_ID))
          .join(TASKS)
          .on(TASKS.ID.eq(TASK_REPOSITORIES.TASK_ID))
          .where(TASKS.CYCLE_ID.eq(id.value))
          .orderBy(TASK_REPOSITORIES.POSITION)
          .fetch()
          .groupBy(
              { it.get(TASK_REPOSITORIES.TASK_ID) },
              {
                StoredTaskRepository(
                    id = RepositoryId(it.get(TASK_REPOSITORIES.REPOSITORY_ID)),
                    name = RepositoryName(it.get(REPOSITORIES.NAME)),
                    pullRequest =
                        it.get(TASK_REPOSITORIES.PR_NUMBER)?.let { number ->
                          StoredPullRequest(
                              number = number,
                              title = it.get(TASK_REPOSITORIES.PR_TITLE),
                              description = it.get(TASK_REPOSITORIES.PR_DESCRIPTION),
                              lastPushedCommit =
                                  it.get(TASK_REPOSITORIES.LAST_PUSHED_COMMIT)?.let(::CommitHash),
                              publishedAt = it.get(TASK_REPOSITORIES.PUBLISHED_AT)?.toInstant(),
                          )
                        },
                )
              },
          )

  /** Adds a task to the cycle, working on its branch. */
  fun insertTask(
      tx: Transaction,
      cycle: CycleId,
      definition: StoredTaskDefinition,
      branch: (TaskId) -> String,
  ): TaskId {
    val id = TaskId(newUuid())
    tx.dsl
        .insertInto(TASKS)
        .set(TASKS.ID, id.value)
        .set(TASKS.CYCLE_ID, cycle.value)
        .set(TASKS.TITLE, definition.title)
        .set(TASKS.SPEC, definition.spec)
        .set(TASKS.BRANCH, branch(id))
        .execute()
    insertRepositories(tx, id, definition.repositories)
    return id
  }

  /** Changes what the person wrote for a task that hasn't started. */
  fun updateTask(tx: Transaction, id: TaskId, definition: StoredTaskDefinition) {
    tx.dsl
        .update(TASKS)
        .set(TASKS.TITLE, definition.title)
        .set(TASKS.SPEC, definition.spec)
        .where(TASKS.ID.eq(id.value))
        .execute()
    tx.dsl.deleteFrom(TASK_REPOSITORIES).where(TASK_REPOSITORIES.TASK_ID.eq(id.value)).execute()
    insertRepositories(tx, id, definition.repositories)
  }

  /** Deletes a task, with its edges into the graph. */
  fun deleteTask(tx: Transaction, id: TaskId) {
    tx.dsl.deleteFrom(TASKS).where(TASKS.ID.eq(id.value)).execute()
  }

  /** Sets the tasks [id] depends on. */
  fun setDependencies(tx: Transaction, id: TaskId, dependsOn: Collection<TaskId>) {
    tx.dsl.deleteFrom(TASK_DEPENDENCIES).where(TASK_DEPENDENCIES.TASK_ID.eq(id.value)).execute()
    for (dependency in dependsOn) {
      tx.dsl
          .insertInto(TASK_DEPENDENCIES)
          .set(TASK_DEPENDENCIES.TASK_ID, id.value)
          .set(TASK_DEPENDENCIES.DEPENDS_ON_ID, dependency.value)
          .execute()
    }
  }

  private fun insertRepositories(tx: Transaction, id: TaskId, repositories: List<RepositoryId>) {
    repositories.forEachIndexed { position, repository ->
      tx.dsl
          .insertInto(TASK_REPOSITORIES)
          .set(TASK_REPOSITORIES.TASK_ID, id.value)
          .set(TASK_REPOSITORIES.REPOSITORY_ID, repository.value)
          .set(TASK_REPOSITORIES.POSITION, position)
          .execute()
    }
  }

  /** Records the task's pull request in the repository, as the agent opened or updated it. */
  fun setPullRequest(
      tx: Transaction,
      task: TaskId,
      repository: RepositoryId,
      number: Int,
      title: String,
      description: String,
  ) {
    tx.dsl
        .update(TASK_REPOSITORIES)
        .set(TASK_REPOSITORIES.PR_NUMBER, number)
        .set(TASK_REPOSITORIES.PR_TITLE, title)
        .set(TASK_REPOSITORIES.PR_DESCRIPTION, description)
        .where(
            TASK_REPOSITORIES.TASK_ID.eq(task.value),
            TASK_REPOSITORIES.REPOSITORY_ID.eq(repository.value),
        )
        .execute()
  }

  /** Records the commit last pushed to the task's branch in the repository. */
  fun setLastPushedCommit(
      tx: Transaction,
      task: TaskId,
      repository: RepositoryId,
      commit: CommitHash,
  ) {
    tx.dsl
        .update(TASK_REPOSITORIES)
        .set(TASK_REPOSITORIES.LAST_PUSHED_COMMIT, commit.value)
        .where(
            TASK_REPOSITORIES.TASK_ID.eq(task.value),
            TASK_REPOSITORIES.REPOSITORY_ID.eq(repository.value),
        )
        .execute()
  }

  /** Records that the task's pull requests are out of draft, now. */
  fun markPublished(tx: Transaction, task: TaskId) {
    tx.dsl
        .update(TASK_REPOSITORIES)
        .set(TASK_REPOSITORIES.PUBLISHED_AT, java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC))
        .where(
            TASK_REPOSITORIES.TASK_ID.eq(task.value),
            TASK_REPOSITORIES.PR_NUMBER.isNotNull,
            TASK_REPOSITORIES.PUBLISHED_AT.isNull,
        )
        .execute()
  }
}

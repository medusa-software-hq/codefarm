package software.medusa.codefarm.backend.gcp_support

/**
 * What a production entry point is started with, read from its environment. Required, with no
 * defaults: a process started without one is misconfigured, and should fail to start rather than
 * run on a guess.
 */
fun requiredEnv(name: String): String =
    checkNotNull(System.getenv(name)?.takeIf { it.isNotBlank() }) { "$name isn't set" }

/** The secrets of the project `CODEFARM_SECRETS_PROJECT` names. */
fun clusterSecrets(): GoogleSecrets = GoogleSecrets(requiredEnv("CODEFARM_SECRETS_PROJECT"))

/** Where the database is, and as whom to connect. */
data class ClusterDatabase(val jdbcUrl: String, val user: String, val password: String) {
  override fun toString() = "ClusterDatabase($jdbcUrl, $user)"
}

/**
 * The database in the cluster: its host, database and role are plain configuration, from
 * `CODEFARM_DATABASE_HOST`, `CODEFARM_DATABASE_NAME` and `CODEFARM_DATABASE_USER`; only the role's
 * password is secret, the `database-password` secret of [secrets].
 */
fun clusterDatabase(secrets: GoogleSecrets = clusterSecrets()): ClusterDatabase =
    ClusterDatabase(
        "jdbc:postgresql://${requiredEnv("CODEFARM_DATABASE_HOST")}/" +
            "${requiredEnv("CODEFARM_DATABASE_NAME")}?sslmode=require",
        requiredEnv("CODEFARM_DATABASE_USER"),
        secrets.read("database-password"),
    )

/**
 * The signals between this pod and the others, over Pub/Sub in the project `GOOGLE_CLOUD_PROJECT`
 * names, as the pod `HOSTNAME` names.
 */
fun clusterChannel(hearing: Hearing): PubSubChannel =
    PubSubChannel(requiredEnv("GOOGLE_CLOUD_PROJECT"), requiredEnv("HOSTNAME"), hearing)

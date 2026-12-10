-- Codefarm keeps a list of the repositories its tasks may work on, rather than reading them from
-- each task's description. Each task picks some of them.

-- A repository on GitHub, as `owner/name`, which Codefarm's GitHub token reaches
CREATE TABLE repositories (
  name text PRIMARY KEY,
  created_at timestamptz NOT NULL DEFAULT now()
);

-- GitHub's names ignore case, so a repository is listed once however it's written
CREATE UNIQUE INDEX repositories_by_lowercase_name ON repositories (lower(name));

-- The repositories tasks so far work on are listed, as their first task wrote each
INSERT INTO repositories (name)
SELECT DISTINCT ON (lower(repository)) repository FROM task_repositories
ORDER BY lower(repository), task_id, position;

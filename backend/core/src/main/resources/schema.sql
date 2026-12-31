-- The database's schema as it is now, to read and to generate jOOQ's code from. Production gets it
-- from the migrations in backend/migration, whose tests check that the two match: each change is
-- written in both.

-- A question, with a single answer. Temporary: it stands in for heavy work that needs a worker
CREATE TABLE inquiries (
    id          uuid PRIMARY KEY,
    question    text        NOT NULL,
    asked_at    timestamptz NOT NULL DEFAULT now(),

    -- The result: one of them once it's finished, neither before
    answer      text,
    failed_at   timestamptz,

    -- The work: which try holds it, until when unless renewed, and how many tries there were
    lease_id    uuid,
    lease_until timestamptz,
    try_count   integer     NOT NULL DEFAULT 0,

    CONSTRAINT inquiries_one_result CHECK (num_nonnulls(answer, failed_at) <= 1),
    CONSTRAINT inquiries_whole_lease CHECK ((lease_id IS NULL) = (lease_until IS NULL)),
    CONSTRAINT inquiries_finished_unleased
        CHECK (num_nonnulls(answer, failed_at) = 0 OR lease_id IS NULL)
);

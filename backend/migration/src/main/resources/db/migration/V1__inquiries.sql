CREATE TABLE inquiries (
    id          uuid PRIMARY KEY,
    question    text        NOT NULL,
    asked_at    timestamptz NOT NULL DEFAULT now(),
    answer      text,
    failed_at   timestamptz,
    lease_id    uuid,
    lease_until timestamptz,
    try_count   integer     NOT NULL DEFAULT 0,
    CONSTRAINT inquiries_one_result CHECK (num_nonnulls(answer, failed_at) <= 1),
    CONSTRAINT inquiries_whole_lease CHECK ((lease_id IS NULL) = (lease_until IS NULL)),
    CONSTRAINT inquiries_finished_unleased
        CHECK (num_nonnulls(answer, failed_at) = 0 OR lease_id IS NULL)
);

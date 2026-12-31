CREATE TABLE inquiries (
    id          uuid PRIMARY KEY,
    question    text        NOT NULL,
    asked_at    timestamptz NOT NULL DEFAULT now(),
    answer      text,
    failure     text,
    lease_id    uuid,
    lease_until timestamptz,
    try_count   integer     NOT NULL DEFAULT 0,
    CONSTRAINT inquiries_one_result CHECK (num_nonnulls(answer, failure) <= 1),
    CONSTRAINT inquiries_whole_lease CHECK ((lease_id IS NULL) = (lease_until IS NULL)),
    CONSTRAINT inquiries_finished_unleased
        CHECK (num_nonnulls(answer, failure) = 0 OR lease_id IS NULL)
);

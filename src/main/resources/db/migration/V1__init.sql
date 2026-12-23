CREATE TABLE member_cache (
    member_id   UUID PRIMARY KEY,
    full_name   VARCHAR(150) NOT NULL,
    avatar_url  VARCHAR(500),
    is_active   BOOLEAN NOT NULL,
    version     INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE processed_events (
    event_id      UUID PRIMARY KEY,
    event_type    VARCHAR(100) NOT NULL,
    processed_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE channels (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    kind         VARCHAR(20) NOT NULL CHECK (kind IN ('PROJECT', 'TASK', 'DM')),
    project_id   UUID,
    task_id      UUID,
    task_key     VARCHAR(30),
    name         VARCHAR(100),
    dm_pair_key  VARCHAR(80) UNIQUE,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (kind <> 'PROJECT' OR name IS NOT NULL),
    CHECK (kind <> 'TASK' OR task_key IS NOT NULL),
    CHECK (kind <> 'DM' OR dm_pair_key IS NOT NULL)
);
CREATE UNIQUE INDEX channels_project_name ON channels (name) WHERE kind = 'PROJECT';
CREATE UNIQUE INDEX channels_task_key ON channels (task_key) WHERE kind = 'TASK';

CREATE TABLE channel_members (
    channel_id            UUID NOT NULL REFERENCES channels (id) ON DELETE CASCADE,
    member_id             UUID NOT NULL,
    last_read_message_id  BIGINT NOT NULL DEFAULT 0,
    roles                 VARCHAR(40) NOT NULL DEFAULT '',   -- project roles, only used for project rooms
    joined_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (channel_id, member_id)
);
CREATE INDEX channel_members_member ON channel_members (member_id);

CREATE TABLE messages (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    channel_id    UUID NOT NULL REFERENCES channels (id) ON DELETE CASCADE,
    author_id     UUID NOT NULL,
    body          TEXT NOT NULL CHECK (length(body) BETWEEN 1 AND 4000),
    reply_to_id   BIGINT REFERENCES messages (id) ON DELETE SET NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    edited_at     TIMESTAMPTZ
);
CREATE INDEX messages_channel ON messages (channel_id, id);

CREATE TABLE message_mentions (
    message_id  BIGINT NOT NULL REFERENCES messages (id) ON DELETE CASCADE,
    member_id   UUID NOT NULL,
    PRIMARY KEY (message_id, member_id)
);

CREATE TABLE message_task_links (
    message_id  BIGINT NOT NULL REFERENCES messages (id) ON DELETE CASCADE,
    task_key    VARCHAR(30) NOT NULL,
    PRIMARY KEY (message_id, task_key)
);
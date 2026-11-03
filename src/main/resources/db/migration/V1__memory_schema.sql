-- 记忆模块 schema：长期记忆单表 + 用户偏好表
-- 仅由 Flyway 管理；应用启动时不再执行 DDL

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS memory_record (
  id BIGSERIAL PRIMARY KEY,
  record_type VARCHAR(16) NOT NULL,
  memory_type VARCHAR(16),
  scope VARCHAR(16),
  owner_key VARCHAR(128),
  memory_key VARCHAR(256),
  task_id VARCHAR(128),
  conversation_id VARCHAR(128),
  goal TEXT,
  value TEXT,
  summary TEXT,
  outcome VARCHAR(16),
  confidence DOUBLE PRECISION,
  source VARCHAR(32),
  evidence JSONB,
  artifact_refs JSONB,
  decision_factors JSONB,
  status VARCHAR(16) NOT NULL,
  version INT NOT NULL DEFAULT 1,
  valid_from TIMESTAMPTZ,
  updated_at TIMESTAMPTZ,
  deleted_at TIMESTAMPTZ,
  expires_at TIMESTAMPTZ,
  embedding vector(1024),
  action VARCHAR(16),
  memory_id BIGINT,
  candidate_id VARCHAR(128),
  old_value TEXT,
  new_value TEXT,
  reason TEXT,
  actor VARCHAR(64),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_record_semantic
ON memory_record (scope, owner_key, memory_key)
WHERE record_type='SEMANTIC' AND status='ACTIVE';

CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_record_episodic
ON memory_record (task_id)
WHERE record_type='EPISODIC' AND status='ACTIVE';

CREATE INDEX IF NOT EXISTS idx_memory_record_query
ON memory_record (record_type, status, scope, updated_at);

CREATE INDEX IF NOT EXISTS idx_memory_record_audit
ON memory_record (memory_type, memory_id, created_at)
WHERE record_type='AUDIT';

CREATE INDEX IF NOT EXISTS idx_memory_record_embedding_hnsw
ON memory_record USING hnsw (embedding vector_cosine_ops)
WHERE record_type IN ('SEMANTIC','EPISODIC') AND status='ACTIVE' AND embedding IS NOT NULL;

CREATE TABLE IF NOT EXISTS user_preference (
  id BIGSERIAL PRIMARY KEY,
  scope VARCHAR(16) NOT NULL,
  owner_key VARCHAR(128) NOT NULL,
  pref_key VARCHAR(128) NOT NULL,
  pref_value TEXT NOT NULL,
  confidence DOUBLE PRECISION,
  source VARCHAR(32) NOT NULL,
  evidence JSONB,
  version INT NOT NULL DEFAULT 1,
  status VARCHAR(16) NOT NULL,
  valid_from TIMESTAMPTZ,
  updated_at TIMESTAMPTZ,
  deleted_at TIMESTAMPTZ
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_user_preference_active
ON user_preference (scope, owner_key, pref_key)
WHERE status='ACTIVE';

CREATE INDEX IF NOT EXISTS idx_user_preference_query
ON user_preference (owner_key, status, scope, pref_key);

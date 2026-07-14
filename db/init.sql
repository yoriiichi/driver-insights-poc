CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- ============ Semantic catalog ============
CREATE TABLE module (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name TEXT NOT NULL UNIQUE,
    description TEXT NOT NULL
);

CREATE TABLE source_document (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    module_id UUID NOT NULL REFERENCES module(id),
    source_type TEXT NOT NULL CHECK (source_type IN ('upload','excel')),
    name TEXT NOT NULL,
    current_version INT NOT NULL DEFAULT 0,
    UNIQUE (module_id, name)
);

CREATE TABLE document_version (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    document_id UUID NOT NULL REFERENCES source_document(id),
    version_no INT NOT NULL,
    content_hash TEXT NOT NULL,
    ingested_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (document_id, version_no)
);

CREATE TABLE extracted_query (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    doc_version_id UUID NOT NULL REFERENCES document_version(id),
    tab_name TEXT,
    raw_sql TEXT NOT NULL,
    dialect TEXT NOT NULL,
    parse_status TEXT NOT NULL
);

CREATE TABLE rule_card (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    extracted_query_id UUID NOT NULL REFERENCES extracted_query(id),
    module_id UUID NOT NULL REFERENCES module(id),
    driver_key TEXT NOT NULL,
    canonical_rule JSONB NOT NULL,
    english_text TEXT NOT NULL,
    review_status TEXT NOT NULL DEFAULT 'pending'
        CHECK (review_status IN ('pending','approved','rejected','stale'))
);
CREATE INDEX idx_rule_card_module_status ON rule_card (module_id, review_status);

CREATE TABLE chunk (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    doc_version_id UUID NOT NULL REFERENCES document_version(id),
    module_id UUID NOT NULL REFERENCES module(id),
    content TEXT NOT NULL,
    embedding vector(768) NOT NULL,
    tsv tsvector GENERATED ALWAYS AS (to_tsvector('english', content)) STORED
);
CREATE INDEX idx_chunk_embedding ON chunk USING hnsw (embedding vector_cosine_ops);
CREATE INDEX idx_chunk_tsv ON chunk USING gin (tsv);

CREATE TABLE answer_audit (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    correlation_id TEXT NOT NULL,
    question TEXT NOT NULL,
    module_id UUID,
    evidence JSONB NOT NULL,
    executed_sql TEXT,
    answer TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ============ Sample "data layer" (stands in for SQL Server / Hadoop) ============
CREATE SCHEMA datalayer;

CREATE TABLE datalayer.product_dim (
    product_id INT PRIMARY KEY,
    product_name TEXT NOT NULL,
    weight_kg NUMERIC(8,2) NOT NULL
);

INSERT INTO datalayer.product_dim VALUES
 (1, 'Industrial Generator', 82.00),
 (2, 'Desk Lamp',             1.20),
 (3, 'Steel Shelving Unit',  32.50),
 (4, 'Wireless Keyboard',     0.75),
 (5, 'Cast Iron Skillet',     3.40),
 (6, 'Treadmill',            68.00),
 (7, 'Office Chair',         14.90);

-- Seed module
INSERT INTO module (name, description) VALUES
 ('drivers', 'Retail business drivers: product classifications such as heavy/light derived from warehouse data');

-- Read-only role used by the query gateway (least privilege: SELECT on datalayer only)
CREATE ROLE insights_ro LOGIN PASSWORD 'ro_password';
GRANT USAGE ON SCHEMA datalayer TO insights_ro;
GRANT SELECT ON ALL TABLES IN SCHEMA datalayer TO insights_ro;

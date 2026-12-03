-- =============================================================================
-- Document intake (DocumentService): supplier / shipper documents read by an LLM
-- into draft arrivals, reviewed and approved by a person.
--
-- The file is kept in document_content (bytea, 10 MB at most) until object storage
-- is wired in; storage_ref of upload / edi_message is the target for that. It is a
-- table of its own so listing documents never reads the files.
-- =============================================================================

SET search_path = intg;

CREATE TABLE document (
    id                     uuid          PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id              uuid          NOT NULL REFERENCES iam.tenant (id),
    kind                   varchar(20)   NOT NULL DEFAULT 'ARRIVAL' CHECK (kind IN ('ARRIVAL')),
    file_name              varchar(255)  NOT NULL,
    content_type           varchar(100)  NOT NULL,
    size_bytes             bigint        NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    sha256                 bytea         NOT NULL,
    status                 varchar(12)   NOT NULL DEFAULT 'RECEIVED' CHECK (status IN
                           ('RECEIVED', 'PROCESSING', 'NEEDS_REVIEW', 'APPROVING', 'APPROVED', 'REJECTED', 'FAILED')),
    draft                  jsonb,                               -- epl.inbound.v1.Arrival (proto3 JSON)
    issues                 jsonb         NOT NULL DEFAULT '[]', -- [epl.integration.v1.DocumentIssue]
    llm_calls              integer       NOT NULL DEFAULT 0 CHECK (llm_calls >= 0),
    processing_started_at  timestamptz,
    arrival_no             varchar(20),
    error_message          varchar(1000),
    reject_reason          varchar(500),
    created_at             timestamptz   NOT NULL DEFAULT now(),
    created_by             varchar(50)   NOT NULL,
    updated_at             timestamptz   NOT NULL DEFAULT now(),
    updated_by             varchar(50)   NOT NULL,
    version                integer       NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, id),
    CHECK (status <> 'APPROVED' OR arrival_no IS NOT NULL)
);
CREATE INDEX ix_document_status ON document (tenant_id, status, created_at DESC);
-- the same file is not read twice, unless the earlier one was rejected
CREATE UNIQUE INDEX ux_document_file ON document (tenant_id, sha256) WHERE status <> 'REJECTED';

CREATE TABLE document_content (
    document_id  uuid   PRIMARY KEY,
    tenant_id    uuid   NOT NULL,
    content      bytea  NOT NULL,
    FOREIGN KEY (tenant_id, document_id) REFERENCES document (tenant_id, id) ON DELETE CASCADE
);

-- Supplier product code -> own product code, learnt from approved documents and used
-- before asking the masters (supplier_code '' = any supplier).
CREATE TABLE product_alias (
    tenant_id              uuid          NOT NULL REFERENCES iam.tenant (id),
    supplier_code          varchar(50)   NOT NULL DEFAULT '',
    supplier_product_code  varchar(50)   NOT NULL,             -- = inb.arrival_line.supplier_product_code
    product_code           varchar(50)   NOT NULL,
    times_used             integer       NOT NULL DEFAULT 1 CHECK (times_used > 0),
    last_used_at           timestamptz   NOT NULL DEFAULT now(),
    created_at             timestamptz   NOT NULL DEFAULT now(),
    created_by             varchar(50)   NOT NULL,
    PRIMARY KEY (tenant_id, supplier_code, supplier_product_code)
);

ALTER TABLE document         ENABLE ROW LEVEL SECURITY;
ALTER TABLE document_content ENABLE ROW LEVEL SECURITY;
ALTER TABLE product_alias    ENABLE ROW LEVEL SECURITY;
ALTER TABLE document         FORCE ROW LEVEL SECURITY;
ALTER TABLE document_content FORCE ROW LEVEL SECURITY;
ALTER TABLE product_alias    FORCE ROW LEVEL SECURITY;

CREATE POLICY p_tenant ON document         USING (tenant_id = app.ctx('tenant_id')) WITH CHECK (tenant_id = app.ctx('tenant_id'));
CREATE POLICY p_tenant ON document_content USING (tenant_id = app.ctx('tenant_id')) WITH CHECK (tenant_id = app.ctx('tenant_id'));
CREATE POLICY p_tenant ON product_alias    USING (tenant_id = app.ctx('tenant_id')) WITH CHECK (tenant_id = app.ctx('tenant_id'));

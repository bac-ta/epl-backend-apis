# Document intake

Supplier and shipper documents (packing lists, ASNs, delivery notes) are read by an LLM into a
**draft arrival**. Code checks the draft, and a person approves it. Nothing is registered until the
approval, which creates the arrival (`PLANNED`) as the approving user.

Code: `services/integration` (`documents/`, `services/Document*`), contract `DocumentService` in
`proto/src/main/proto/epl/integration/v1/integration.proto`, tables `intg.document*` and
`intg.product_alias` (`V2__document_intake.sql`).

## Flow

```
POST /api/files/documents (multipart) ──► DocumentService/SubmitDocument ──► RECEIVED
                                                                              │ worker pool, caller's access
   ┌──────────────────────── DocumentGraph (LangGraph4j) ─────────────────────┤
   │ read (code) ─► extract (LLM) ─► check (code) ─┬─► END ─► NEEDS_REVIEW    │
   │                                  ▲            │                          │
   │                                  └─ correct ◄─┘ repairable error, at most max-corrections
   └──────────────────────────────────────────────────────────────────────────┘
NEEDS_REVIEW ── UpdateDocumentDraft (re-checked) ── ApproveDocument ──► APPROVING ──► APPROVED (arrivalNo)
            └── RejectDocument ──► REJECTED          (re-checked; refused while an ERROR remains)
FAILED / NEEDS_REVIEW / stuck ── RetryDocument ──► RECEIVED
```

* **read**: `.csv` (UTF-8), `.xlsx`, and PDFs that have a text layer become text with row numbers.
  Scanned PDFs, `.xls`, and texts longer than `max-text-chars` are refused, never cut.
* **extract / correct**: one structured-output call that fills `ExtractedArrival`. The document is
  passed as data in its own block, and the model has no tools, so text inside a document can only end
  up as field values.
* **check** (`DraftChecker`) is the gate. It recognises products through the learnt alias, the product
  code, or the barcode (masterdata), checks dates, quantities (digits and `.` only), the declared total,
  column lengths, the transaction kind, and duplicate invoices (inbound). Only *repairable* errors (a
  misreading: quantity, total, date format, no lines) send the document back to the LLM.
* **route** is the orchestrator: rules only, no LLM.
* Masterdata and inbound are called with the **user's own token and tenant**, so their grants and roles
  apply. The token is held in memory for the run and never stored. A queue that waits longer than the
  token's lifetime fails with "sign in and retry".
* At approval the product codes the reviewer confirmed are saved in `intg.product_alias`, and the next
  documents of that supplier use them before asking the masters.

## Configuration (`epl.integration.documents`)

| Variable | Default | |
|---|---|---|
| `DOCUMENT_LLM_PROVIDER` | `claude` | `claude`, `ollama` (documents stay on your infrastructure) or `none` |
| `ANTHROPIC_API_KEY` | | Claude API key. Without one, documents fail with a clear message until it is set |
| `DOCUMENT_LLM_MODEL` / `DOCUMENT_LLM_EFFORT` | `claude-opus-5-5` / `medium` | |
| `OLLAMA_BASE_URL` / `OLLAMA_MODEL` | `http://localhost:11434` / `qwen2.5:14b` | |
| `DOCUMENT_TRANSACTION_KIND` | empty | Transaction kind of new drafts; when empty, the reviewer chooses it |
| `DOCUMENT_MAX_CORRECTIONS` | `2` | LLM re-reads per document |
| `DOCUMENT_CONCURRENCY` / `DOCUMENT_QUEUE_CAPACITY` | `2` / `50` | When the queue is full, a submission fails at once ("retry later") |
| `DOCUMENT_MAX_FILE_SIZE` | `10MB` | |
| `GRPC_MASTERDATA_TARGET` / `GRPC_INBOUND_TARGET` | `localhost:9102` / `:9103` | |

## Known limits

* Images and scanned PDFs are not read yet (they need a vision-capable request).
* Only `ARRIVAL` documents. Shipments would be a second graph with the same shape.
* A run is in memory. If the service stops, the document stays `PROCESSING`, and `RetryDocument` takes
  it back after `stale-after` (15 min).
* If the service stops between `APPROVING` and `APPROVED`, the arrival may already exist. Look for
  `ext.intake.documentId` in inbound before you fix the document by hand.
* The file is kept in `intg.document_content` until object storage is wired in.

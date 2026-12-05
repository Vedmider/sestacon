# RAG App — Spring AI + pgvector + Helm/K8s

[![CI](https://github.com/Vedmider/sestacon/actions/workflows/ci.yml/badge.svg)](https://github.com/Vedmider/sestacon/actions/workflows/ci.yml)
[![Java 21](https://img.shields.io/badge/Java-21-orange.svg)](https://adoptium.net)
[![Spring AI 1.0](https://img.shields.io/badge/Spring%20AI-1.0-brightgreen.svg)](https://spring.io/projects/spring-ai)
[![License: BSL 1.1](https://img.shields.io/badge/license-BSL--1.1-blue.svg)](LICENSE)

Production-ready Retrieval-Augmented Generation service. Upload your documents, then
ask questions answered **grounded in those documents** with source attribution.

- **Java 21 · Spring Boot 3.3 · Spring AI 1.0**
- **Local ONNX embeddings** (all-MiniLM-L6-v2, 384-dim) — document content stays in-cluster
- **pgvector** vector store · **Redis** semantic cache
- **External OpenAI-compatible LLM** for generation (Groq by default, pluggable)
- **Production hardening**: PII redaction + prompt-injection guardrails, per-client
  rate limiting, Prometheus metrics, non-root/read-only containers
- **One Helm chart** deploys the app + PostgreSQL/pgvector + Redis

## What it's for / what questions it answers

Sestacon is the **document & knowledge layer**: upload prose (product docs, runbooks, design notes,
skills, agent definitions, conventions) and ask natural-language questions answered *grounded in
those documents*, with source attribution. It is the "what / why / which" brain — not a code index.

Use it to answer:
- "How does rate limiting work in this product?" → the relevant doc/runbook passage + source.
- "Which agent decomposes a Jira epic into subtasks?" → the matching agent/skill definition.
- "What's our convention for PII redaction / retry / logging?" → the governing doc section.
- "Explain the caching strategy." → the design-note chunk that describes it.
- "Answer this question using only our docs." → RAG answer (via the chat path) or raw grounded
  chunks (via the retrieve-only path, token-cheap for an agent that reasons itself).

Beyond plain RAG it is a **knowledge store for code work**:
- **Lifecycle:** working drafts (`POST/PUT /api/documents/{id}/working`), promotion to approved/historical with an
  audit trail; drafts are hidden from retrieval until approved.
- **Code links:** a document can name symbols and paths; `POST /api/context/resolve` returns approved sections
  linked to a task's target symbols/paths (repo-scoped, token-budgeted, oversized sections cut at a boundary).
- **Freshness:** Dylext rename/delete events (relayed by the gateway) mark linked sections stale.
- **Access:** per-document ACL tags matched against `X-Roles`; unreadable and unknown ids answer alike.
- **Embedder for Dylext:** `POST /api/embed` (role `indexer`) serves the same local model for Dylext's
  semantic symbol search. Code itself is never stored here (code-corpus ingest is rejected).

Not the right tool for exact code, call graphs or uncommitted edits — that is Dylext. Agents normally reach both
through the gateway (`:18070`); see `../dylext/docs/ARCHITECTURE.md`.

## Run locally (Docker)

Clone, then one script brings up the whole stack (app + pgvector + Redis) as throwaway
containers:

```bash
export OPENAI_API_KEY=<your-key>     # only needed for /api/chat answers
bash scripts/dev-local.sh up         # downloads the model if missing, builds, starts on :18080
```

Test it (curl or Postman against `http://localhost:18080`):
```bash
curl -F "files=@notes.md;type=text/markdown" http://localhost:18080/api/ingest
curl -XPOST http://localhost:18080/api/chat -H 'Content-Type: application/json' \
     -d '{"question":"what do my notes say?"}'
bash scripts/dev-local.sh down       # stop + wipe everything
```

- **Defaults (no config):** local MiniLM embeddings (384-dim) · Groq LLM `openai/gpt-oss-20b` · hybrid
  retrieval (vector + full text, reranked, relevance floor) · Redis cache · guardrails on. The only thing you
  provide is `OPENAI_API_KEY` (and only for `/api/chat`).
- **Behind the gateway:** set `SESTACON_INTERNAL_TOKEN` (= the gateway's `gateway.providers.sestacon-token`) and
  `SESTACON_LOOPBACK_BYPASS=false`; `/api/**` then answers 401 to direct callers.
- The embedding model (~87 MB) is **not** in git — the script downloads it on first run
  (or run `scripts/fetch-model.sh` yourself); the image is built with it baked in.
- **Tuning (other options):** switch LLM, embeddings, or retrieval via env or
  `scripts/config.sh` — e.g. `EMBEDDING_PROVIDER=openai`, or a
  local Ollama LLM with `LLM_MODEL=llama3.1 OPENAI_BASE_URL=http://host.docker.internal:11434`.
  See [Local Development](docs/user-guide/local-development.md).

## Metadata enrichment & filtered retrieval

At ingest, every chunk is enriched with derived metadata — **rule-based, no LLM** (stays
provider-agnostic): `docType` (from the document id's extension), `lang`, `tags` (keyword content
classification — runbook/api/security/config/architecture), `sourceSystem` (provenance, from an
optional `sourceSystem` ingest param), and `ingestedAt`. Caller-supplied metadata keys are preserved.

Retrieval accepts an optional exact-match metadata filter, combined with RBAC. Example:

```bash
curl -XPOST http://localhost:18080/api/retrieve -H 'Content-Type: application/json' \
     -H 'X-Roles: engineering' \
     -d '{"query":"rate limiting","metadata":{"sourceSystem":"jira","docType":"md"}}'
```

## Retrieval quality, evaluation & performance

Black-box e2e against a real 128-doc / 1.3 MB product-doc corpus (hybrid mode, local MiniLM-384).

**Quality** (12 labelled questions, k=10): Recall@10 **1.00** · MRR **0.86** · Hit@1 **75%** · Hit@3 **100%**.
The right doc is always retrieved and usually ranked first.

**Evaluation tooling** (`application/eval`): a retrieval eval (precision@k / recall@k / MRR, CI-gated),
an **LLM-as-judge** answer eval (faithfulness + answer-relevance, pluggable judge), and an **A/B
comparator** that scores two retrieval strategies on the same labelled set and reports the delta.
Measured example — wide-recall + lexical reranker vs none on this corpus: **MRR 0.854 vs 0.861**
(no gain; the term-overlap reranker pulls up vocabulary-sharing sibling specs — a cross-encoder
reranker, which the `Reranker` port accepts as a drop-in, would be needed to move the numbers).
The point: the harness decides on measurement, not belief.

**Performance** (retrieve, no LLM; single shared host, warm JVM; older measurement): p50 57 ms / p95 82 ms at
concurrency 1, ~56 req/s at concurrency 8. Ingest (1.0.1, local ONNX model on CPU): a 3.2 MB Markdown document
(614 chunks) in 13-16 s, bound by the embedding model (~20 ms per chunk); small documents ~16 docs/s.
Per-client rate limit 60 rpm by default.

## Documentation

Full documentation is in [`docs/`](docs/README.md), split into two tracks:

**User guide** (how to use)
- [Getting Started](docs/user-guide/getting-started.md) — run locally, build the image, first ingest + chat
- [Local Development](docs/user-guide/local-development.md) — incremental dev loop (build → run → test API → stop, auto-cleaned)
- [API Reference](docs/user-guide/api-reference.md) — endpoints, request/response, status codes
- [Configuration](docs/user-guide/configuration.md) — all properties and environment variables
- [Deployment](docs/user-guide/deployment.md) — Helm chart, Kubernetes, secrets, scaling
- [Operations](docs/user-guide/operations.md) — metrics, caching, guardrails, troubleshooting

**Technical docs** (how it works, ground-up learning path)
- [Concepts](docs/technical/concepts.md) — RAG from first principles
- [Architecture](docs/technical/architecture.md) · [Data Model](docs/technical/data-model.md) · [Internals](docs/technical/internals.md) · [Extending](docs/technical/extending.md)

## Quick start

```bash
source env.sh && mvn -B verify          # build + test (unit + Testcontainers)

# run locally against Docker Postgres(pgvector) + Redis
docker run -d --name pg -p 5432:5432 \
  -e POSTGRES_DB=ragdb -e POSTGRES_USER=rag -e POSTGRES_PASSWORD=rag pgvector/pgvector:pg16
docker run -d --name redis -p 6379:6379 redis:7-alpine
OPENAI_API_KEY=<your-key> mvn spring-boot:run

# ingest a doc, then ask about it
echo "The Eiffel Tower is 330 metres tall." > fact.txt
curl -F files=@fact.txt http://localhost:8080/api/ingest
curl -XPOST http://localhost:8080/api/chat \
  -H 'Content-Type: application/json' \
  -d '{"question":"How tall is the Eiffel Tower?"}'
```

## Deploy

```bash
helm install rag ./charts/sestacon -n rag --create-namespace
# then supply a real LLM key (see docs/deployment.md)
```

See [Deployment](docs/deployment.md) for the full values reference and production
checklist.

## Repository layout

```
src/main/java/com/example/rag/   app code (ingest, chat, cache, guardrail, ratelimit, metrics)
src/main/resources/              application.yml + vendored ONNX model
src/test/java/com/example/rag/   unit (*Test) and Testcontainers integration (*IT) tests
charts/sestacon/                  Helm chart (app + PostgreSQL/pgvector + Redis)
docs/                            documentation (this folder)
scripts/                         build/smoke/e2e helper scripts
Dockerfile                       multi-stage, offline embeddings, non-root runtime
```


## Author

Created by **Andrii Lisovets** (andrii.lisovets@gmail.com).

## Enterprise setup & support

Sestacon is free for non-production use. If you want to run it in production — or just want it
wired into your stack without the lift — we offer commercial engagements:

- **Production/commercial license** — unlock production and competitive use before the Change Date.
- **Integration & setup** — deploy into your infrastructure (on-prem, VPC, or air-gapped) and wire
  it to your document sources, CI, IDEs, and AI agents / MCP clients.
- **Custom development** — new connectors, retrieval tuning, and features prioritized for your roadmap.
- **Support & SLAs** — priority support, security reviews, upgrade assistance, and guaranteed response times.
- **Team enablement** — onboarding your engineers onto token-efficient, grounded AI workflows.

📩 Talk to us: **andrii.lisovets@gmail.com** — tell us your document sources, scale, and the AI agents
you run, and we'll scope an integration.

## License

Source-available under the [Business Source License 1.1](LICENSE) — © 2026 Andrii Lisovets.
You may read, build from source, modify, and make **non-production** use freely. Production use
requires a commercial license until the Change Date, when each version converts to Apache-2.0.

- Licensed Work: Sestacon v1.0.1
- Additional Use Grant: None
- Change Date: 2029-12-05 (v1.0.1; each release sets its own, ~3 years out)
- Change License: Apache License, Version 2.0

See [`LICENSE`](LICENSE) for the full text.

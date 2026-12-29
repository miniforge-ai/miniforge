<h1 align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="website/static/assets/wordmark-dark.png">
    <img src="website/static/assets/wordmark-light.png" alt="Dexaflow" width="420">
  </picture>
</h1>

<p align="center">
  <strong>An open source (Apache 2.0), container-native workflow orchestrator, compatible with the Apache Airflow UI &amp; REST API.</strong>
</p>

<p align="center">
  <em>Run DAGs written with the Apache Airflow Task SDK on Kubernetes, one container image per DAG.<br>
  Same Apache Airflow UI. Same vocabulary. Built to work alongside the Airflow ecosystem.<br>
  <strong>Native map-reduce for ML/AI</strong>: fan-out + reduce as a Python list comprehension, no XCom plumbing, no broker, no special operator.</em>
</p>

<p align="center">
  <sub>Formerly <strong>Leoflow</strong>. Every <code>leoflow</code> command, <code>leoflow.yaml</code>, <code>LEOFLOW_*</code> variable, image and chart name keeps working; see <a href="https://dexaflow.dexadata.ai/reference/configuration/#names-from-before-the-rename">names from before the rename</a>.</sub>
</p>

[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](https://opensource.org/licenses/Apache-2.0)
[![Code quality: golangci-lint A+](https://img.shields.io/badge/golangci--lint-A%2B-00ADD8?logo=go&logoColor=white)](https://dexaflow.dexadata.ai/project/adrs/0012-code-quality-standards/)
[![CI](https://github.com/dexadata/dexaflow/actions/workflows/ci.yaml/badge.svg)](https://github.com/dexadata/dexaflow/actions/workflows/ci.yaml)
[![Coverage](https://img.shields.io/endpoint?url=https%3A%2F%2Fraw.githubusercontent.com%2Fdexadata%2Fdexaflow%2Fbadges%2Fcoverage.json)](https://github.com/dexadata/dexaflow/actions/workflows/ci.yaml?query=branch%3Amain)
[![Security](https://github.com/dexadata/dexaflow/actions/workflows/security.yaml/badge.svg)](https://github.com/dexadata/dexaflow/actions/workflows/security.yaml)
[![OpenSSF Scorecard](https://api.securityscorecards.dev/projects/github.com/dexadata/dexaflow/badge)](https://securityscorecards.dev/viewer/?uri=github.com/dexadata/dexaflow)
[![OpenSSF Best Practices](https://www.bestpractices.dev/projects/13068/badge)](https://www.bestpractices.dev/projects/13068)

[![Edition: Local](https://img.shields.io/badge/edition-Local-1F6FEB?labelColor=4a4a4a)](https://dexaflow.dexadata.ai/concepts/editions/#dexaflow-local)
[![Edition: Cluster](https://img.shields.io/badge/edition-Cluster-8957E5?labelColor=4a4a4a)](https://dexaflow.dexadata.ai/concepts/editions/#dexaflow-cluster-chart-installable)

---

## 📚 Documentation

**Full docs → <https://dexaflow.dexadata.ai/>** (DAG authoring, deploy, API reference, architecture).

| | |
|---|---|
| [Quickstart](https://dexaflow.dexadata.ai/get-started/quickstart/) · [Installation](https://dexaflow.dexadata.ai/get-started/installation/) | get Dexaflow running locally |
| [Operating modes](https://dexaflow.dexadata.ai/concepts/editions/) · [Editions](https://dexaflow.dexadata.ai/concepts/editions/) | Local · Cluster · Demo: the runtime split and the packaging split |
| [DAG authoring](https://dexaflow.dexadata.ai/author-dags/dag-authoring/) · [Variables & Connections](https://dexaflow.dexadata.ai/author-dags/variables-connections/) | write a DAG; the Local → deploy lifecycle |
| [**Map-reduce for ML**](https://dexaflow.dexadata.ai/author-dags/map-reduce/) | fan-out + reduce as a Python list comprehension |
| [CI/CD & deploy examples](https://dexaflow.dexadata.ai/operate/cicd-deploy/) | GitHub Actions · GitLab · Cloud Build/Run · generic |
| [Helm chart](helm/dexaflow/README.md) | Cluster install: values reference, hardening, PoC recipe |
| [HTTP API (Scalar)](https://dexaflow.dexadata.ai/api-reference.html) · [Go packages](https://dexaflow.dexadata.ai/reference/go/) · [MCP server](https://dexaflow.dexadata.ai/reference/mcp/) | API references & the LLM-agent surface |
| [Concepts & glossary](https://dexaflow.dexadata.ai/concepts/core-concepts/) · [Architecture](https://dexaflow.dexadata.ai/concepts/architecture/) · [ADRs](https://dexaflow.dexadata.ai/project/adrs/) | the model, the *why*, and every major decision |
| [Troubleshooting](https://dexaflow.dexadata.ai/operate/troubleshooting/) · [Security policy](SECURITY.md) | when things break; how to report a vulnerability |
| [Roadmap](https://dexaflow.dexadata.ai/project/roadmap/) · [Project board](https://github.com/orgs/dexadata/projects/4) · [Milestones](https://github.com/dexadata/dexaflow/milestones) | what is planned next, by release |

---

<p align="center">
  <a href="https://dexaflow.dexadata.ai/">
    <img src="website/static/assets/screenshots/dev-grid-tasks.png" alt="Dexaflow running the Apache Airflow UI: a DAG's grid view, task list, and run-duration overview" width="860">
  </a>
</p>

<p align="center"><em>The unmodified Apache Airflow UI, served by a Go control plane.</em></p>

---

## ⚡ Install

Dexaflow ships in two editions. Pick the track that matches your target:

### Local, the full engine on a single host

The **full Dexaflow control plane on one machine**: the same engine, the same
Airflow 3.3 UI, the same `dag.py` + `dexaflow.yaml` as Cluster, in a one-command,
**no-Kubernetes** package. Light to run, powerful where it counts: real
pod-per-task execution, a **durable** Postgres datastore, hot-reload, a real
admin login. It is not a stripped-down demo: it is the whole engine scoped to
one host, carrying real workloads from local development to **light-to-medium
production** on a laptop, a single VM, or an internal server (trusted network).

```bash
curl -fsSL https://raw.githubusercontent.com/dexadata/dexaflow/main/install.sh | sh
dexaflow local                # hot-reload at http://localhost:8088 (LOCAL badge)
```

Installs the binaries and runs `dexaflow setup` (ensures Python, provisions the
parser, creates your workspace at `~/dexaflow/`): **no sudo, no system Python,
no package manager**. Docker is optional and only unlocks the Kubernetes
executor for higher-fidelity local runs. Linux + macOS, amd64 + arm64
(Windows via WSL2). Each DAG gets its own per-DAG venv under
`~/.dexaflow/dev/venvs/<dag_id>/` so conflicting dependencies between DAGs
coexist out of the box.

### Cluster: Kubernetes cluster (Helm)

```bash
kubectl create namespace dexaflow
helm install dexaflow oci://ghcr.io/dexadata/charts/dexaflow --version 0.6.4 -n dexaflow \
  --set image.tag=v0.6.4 \
  --set migrations.image.tag=v0.6.4 \
  --set database.url='postgres://USER:PASS@HOST:5432/dexaflow?sslmode=verify-full' \
  --set redis.url='rediss://HOST:6380/0' \
  --set auth.jwtSecret="$(openssl rand -base64 64)" \
  --set secretKey="$(openssl rand -hex 32)" \
  --set bootstrap.password='change-me'
```

A release installed before the rename keeps upgrading with
`oci://ghcr.io/dexadata/charts/leoflow`; see
[names from before the rename](https://dexaflow.dexadata.ai/reference/published-images/#names-from-before-the-rename).

Cluster deploys the control plane on a real cluster (`dexaflow-server` Deployment
+ RBAC for the pod-per-task executor + a pre-install migrations Job). **External**
Postgres and Redis are required, in a [supported version](https://dexaflow.dexadata.ai/reference/compatibility/) (the chart fails the install without them;
embedded datastores are Local-only). Managed datastores work out of the box
(Cloud SQL / RDS / Memorystore / ElastiCache / Azure Cache), with optional
`caConfigMap` knobs for verified TLS. See the
**[chart docs](helm/dexaflow/README.md)**.

Full guide for both tracks → **[Installation](https://dexaflow.dexadata.ai/get-started/installation/)**.

---

## Why Dexaflow

Apache Airflow defined how data teams describe workflows: DAGs, tasks, trigger rules, the TaskFlow API and a UI that a whole industry knows. Dexaflow builds on that work. It keeps the Airflow authoring model and the Apache Airflow UI, and changes how a DAG is packaged and run, for teams on Kubernetes that want:

- **Short gaps between tasks.** A Go scheduler works over pre-compiled specs, so a task starts as soon as its dependencies are met.
- **DAGs compiled once.** A DAG becomes an immutable artifact at build time; the control plane never parses Python.
- **Many sensors on few resources.** A deferred sensor is a goroutine, not a worker slot.
- **A fresh worker for every task.** Each task runs in its own short-lived pod.
- **Dependencies per DAG.** Each DAG has its own image, so `pandas==1.0` and `pandas==2.0` live side by side.

Airflow can reach much of this today with the `KubernetesExecutor` and the `KubernetesPodOperator`. Dexaflow makes that shape the default and the only mode. If Airflow serves your team well, it remains a great choice; Dexaflow is for teams that want this particular trade-off, with the tools and habits they already have.

## How It Works

Dexaflow does not invent a new execution model. Pod-per-task is the right pattern, and Airflow's `KubernetesExecutor` proved it years ago. What Dexaflow does is **strip out the Python overhead from every layer of the orchestration stack**:

| Area | Typical Airflow deployment | Dexaflow |
|---|---|---|
| Scheduler decision | A Python scheduler loop | **A Go loop over pre-compiled specs.** Planning 1,000 active runs of 20 tasks takes 4.7 ms; the database read before it is the larger cost, 555 ms at 100,000 task instances, and is being lowered ([measured](test/load/BASELINE.md#scheduler-tick-read)) |
| Sensor concurrency | Bounded by the asyncio Triggerer | **A deferred sensor is a goroutine, not a worker slot** (by design; no load test of sensor count yet) |
| DAG parsing cost | Parsed periodically by the DAG processor | **Zero**: the DAG is compiled once to an immutable spec |
| Worker lifecycle | Long-lived (Celery) or a pod per task (`KubernetesExecutor`) | **Ephemeral pod per task**: spawn, run, die |
| Worker image | One shared Airflow image for every DAG | **Each DAG is its own image**, built from its own dependencies |
| Dependency isolation | Per task, via `KubernetesPodOperator` | **Native**: every DAG is a container |
| Code change to running DAG | Rebuild and roll the shared image | **About a third of a second** for a code-only deploy with a local registry, whatever the dependencies ([measured](test/load/BASELINE.md#code-only-deploy)) |
| Observability | StatsD and OpenTelemetry, configured per deployment | **Native**: Prometheus, OpenTelemetry and structured logs |

Every number above links to the run that produced it, with the commit and the
host; the rest are properties of the design, stated as such. The full set is
in [the performance baseline](test/load/BASELINE.md).

These follow from running the control plane in Go and using the container as the unit of isolation.

## What Dexaflow Is

Dexaflow is a **GitOps-first, container-native workflow orchestrator** written in Go. Each phrase carries weight:

- **GitOps-first.** Your DAG is a versioned artifact (`dag.json` + container image), not live source code. CI builds it. The registry stores it. Rollback is a tag change.
- **Container-native.** Each DAG is its own container image, with its own dependencies, its own Python version, its own everything. Built automatically from a one-page `dexaflow.yaml`: you never touch Docker unless you want to.
- **Airflow-UI compatible.** The MVP runs the unmodified Apache Airflow 3.3 UI. Your team's muscle memory survives the migration. No new tool to learn.
- **Go performance, Go discipline.** Static binary. No GIL. Goroutines for concurrency. Test-driven from the first commit. The full `golangci-lint` A+ stack enforced in CI.

## What It Looks Like to Use

A complete Dexaflow DAG project. No Dockerfile. No `requirements.txt`. No CI plumbing to invent.

```yaml
# dexaflow.yaml
dag_id: etl_vendas
python_version: "3.11"
dependencies:
  - pandas==2.1.0
  - requests==2.31.0
```

```python
# dag.py
from airflow.sdk import DAG, task

@task
def fetch():
    import requests
    return requests.get("https://api.example.com/orders").json()

@task
def transform(orders):
    return [{"id": o["id"], "value": o["amount"] * 1.1} for o in orders]

with DAG("etl_vendas", schedule="0 5 * * *") as dag:
    raw = fetch()
    processed = transform(raw)
```

```bash
dexaflow local .                               # run it locally, hot reload on save
dexaflow deploy . --server https://dexaflow.example.com   # build, push, pin and register on a cluster
```

That is the entire developer surface. `deploy` builds the image on the published Dexaflow task base (`ghcr.io/dexadata/dexaflow-runtime:py3.11`, selected by `python_version`), pushes it to your registry, pins it by digest, and registers a versioned DAG; it prints the DAG's page in the UI. The lower level steps stay available for a split pipeline: `dexaflow compile . --build --push` builds and pushes, and `dexaflow push ./dag.json` registers what was compiled.

## Native map-reduce for ML/AI

Hyperparameter search, k-fold cross-validation, ensemble training, batch
inference, sharded preprocessing, Monte Carlo: **every parallel ML workload
is map-reduce**. Most orchestrators make you build it: an operator per fan-out,
a broker for the intermediate values, shared storage for the artifacts, and a
custom reducer that knows how to find them all. Dexaflow expresses the whole
pattern in **two lines of Python**:

```python
from airflow.sdk import DAG, task

@task
def trial(lr: float) -> dict:
    return train_one(lr)                            # map

@task
def select_best(trials: list[dict]) -> dict:
    return max(trials, key=lambda r: r["score"])    # reduce

with DAG("hparam_search", schedule=None):
    select_best([trial(lr) for lr in [0.001, 0.01, 0.05, 0.1, 0.5]])
```

That `[trial(lr) for lr in …]` is the whole map. `trials: list[dict]` is the
whole reduce. **No XCom plumbing, no broker setup, no shared filesystem, no
special operator**: the parser captures the list shape at compile time; the
runtime assembles the upstream XComs in declaration order and delivers them
as a real Python list. Per-trial isolation (own pod / own process), per-trial
retry, deterministic ordering, and a 256 KB cap per upstream, and a
`null` slot for any upstream that legitimately produced no result.

| ML pattern | Map | Reduce |
|---|---|---|
| Hyperparameter search | one task per `(lr, batch, seed)` triple | pick the best metric |
| K-fold cross-validation | one task per fold | average the metrics |
| Ensemble training | one task per base model | combine predictions / stack |
| Batch inference | one task per partition | collect predictions to a sink |
| Monte Carlo | one task per worker | average / sum results |

Runnable example: `examples/ml_hparam_search/`. Full reference:
**[Map-reduce for ML](https://dexaflow.dexadata.ai/author-dags/map-reduce/)**, guarantees, limits, what
activates fan-in vs what does not, and the on-disk `dag.json` shape.

## Architecture

A DAG is compiled into an **immutable artifact** (a `dag.json` spec plus a
container image) and pushed to the control plane. A Go **control plane**
schedules it and, for each task, dispatches an ephemeral **worker pod** whose
`dexaflow-agent` runs the user code and reports back over gRPC. Postgres holds
metadata; Redis holds XCom values and live-log fan-out.

```mermaid
flowchart LR
    subgraph dev["Author / CI"]
        src["dexaflow.yaml · dag.py · Dockerfile"]
    end

    subgraph cp["Control plane: Go"]
        direction TB
        api["HTTP API /api/v2<br/>JWT · RBAC · multi-tenant"]
        sched["Scheduler<br/>state machine · cron<br/>leader election · retries"]
        asvc["Agent gRPC service<br/>task spec · state · XCom · logs"]
        api --- sched --- asvc
    end

    src -->|"dexaflow compile / push"| api
    sched --- pg[("Postgres<br/>metadata")]
    asvc --- redis[("Redis<br/>XCom · log tail")]

    sched -->|"dispatch: one pod per task"| pod
    subgraph k8s["Kubernetes"]
        pod["Worker pod = your DAG image<br/>dexaflow-agent ⇄ your Python / Bash"]
    end
    pod -->|"gRPC: register · fetch spec · push XCom · stream logs · report state"| asvc

    classDef store fill:#1f2937,stroke:#4b5563,color:#e5e7eb;
    class pg,redis store;
```

Every task runs pod-per-task; an `HttpOperator` is a provider operator that runs
in its own pod like any other (ADR 0040). Read
[the ADRs](https://dexaflow.dexadata.ai/project/adrs/) for the reasoning behind every decision.

## Status

🧪 **Experimental: pre-1.0.** The HTTP API (`/api/v2`), CLI, and Helm chart
values may change between minor versions until **v1.0.0** locks them. **Local**
(single host) is the recommended way to run Dexaflow today. **Cluster** (Kubernetes)
is Helm-installable and in **active validation**: tested against GKE, not yet
certified for production; pin to a specific tag, read the
[upgrades guide](https://dexaflow.dexadata.ai/operate/upgrades/) before bumping, and exercise
[backup/restore](https://dexaflow.dexadata.ai/operate/backup-restore/) before you need to.

Versioning follows [ADR 0037](https://dexaflow.dexadata.ai/project/adrs/0037-release-version-scheme/):
`vX.Y.Z-rc.N → vX.Y.Z`, no separate alpha/beta. What a patch may contain, how long each minor is
supported and how features are deprecated is in the
[versioning and support policy](website/content/project/versioning.md).

**Implemented today:**

- **CLI + parser**: `dexaflow init / validate / compile / push / runs trigger / runs status / auth create-token`; the Python DAG parser; `compile --build / --push` builds and pushes the DAG image (out-of-process).
- **Control plane**: Airflow-compatible `/api/v2` API, JWT auth + RBAC + multi-tenant, the scheduler state machine with cron scheduling, Postgres advisory-lock leader election, **task retries**, embedded Scalar API docs, and Prometheus + OpenTelemetry observability.
- **Execution**: real pod-per-task execution via the `dexaflow-agent` over gRPC (Kubernetes, ADR 0015); orphaned-pod reconciliation and completed-pod garbage collection.
- **Data flow**: XCom on Redis (256 KB limit, TTL, optional schema validation) passed between tasks; log shipping to disk **or an opt-in S3/GCS object-store sink** (S3-compatible, keyless-first per ADR 0035) with a read API and live tailing over Redis Streams.
- **dbt**: a dbt project runs as a DAG (pod-per-model or fused groups); managed warehouse connections generate `profiles.yml` in-pod, with modern service-account auth (Snowflake key-pair, BigQuery keyless / Workload Identity, Databricks OAuth M2M).
- **MCP + typed client**: an experimental [`dexaflow-mcp`](https://dexaflow.dexadata.ai/project/adrs/0050-mcp-server/) Model Context Protocol server (read tools + resources over stdio / Streamable HTTP) and a generated, typed Go client for `/api/v2` (`pkg/client`).

**Not yet implemented:** load tests. Tracked refinements live in the [issue tracker](https://github.com/dexadata/dexaflow/issues); what is planned for each release is on the [public roadmap](https://github.com/orgs/dexadata/projects/4).

## Features

- Python, Bash, and HTTP API operators

- Python, Bash, and HTTP API operators
- DAG-as-Image model with automatic image build via `dexaflow.yaml`
- Hybrid DAG authoring: Python source parsed at compile time, or declarative YAML
- XCom on Redis with 256 KB limit, TTL, and optional schema validation
- Apache Airflow 3.3 UI compatibility (no fork required)
- JWT authentication, RBAC, multi-tenant schema (OIDC-ready)
- Kubernetes-native execution (no worker pool to manage)
- Local development on Kubernetes (k3d/kind) or a dev-only subprocess executor (ADR 0015)
- Trigger rules with Airflow 3 semantics: `all_success`, `all_failed`, `all_done`, `one_success`, `one_failed`, `none_failed`, `none_failed_min_one_success`, `none_skipped`, `always`
- Clear task instance to re-run failed tasks
- Leader election via Postgres advisory locks
- OpenSSF Best Practices compliance, signed releases (cosign), supply chain scanning (govulncheck + Trivy + CodeQL)

**On the post-MVP roadmap:**

- Optimized backfill (parallel execution with throttling)
- UI scaling for 10,000+ DAGs (caching, server-side pagination)
- Dynamic task mapping
- OIDC authentication (Google, Azure AD, Keycloak, Okta)
- Mark success/failed manually
- Custom UI (replacing the Airflow UI)
- Deferrable tasks (efficient dispatch + long-poll pattern, native Go implementation without a separate Triggerer process: see [ADR 0016](https://dexaflow.dexadata.ai/project/adrs/0016-deferrable-tasks/))

## Getting Started

### Try it locally (one command)

After the Local install above, just run:

```bash
dexaflow local
```

…then open **http://localhost:8088** (the **LOCAL** badge confirms you're on the
Local instance). The first run provisions a managed Postgres + admin login, drops
example DAGs in `~/dexaflow/examples/`, and hot-reloads every save. Recover the
admin password any time with `dexaflow local reset-password`.

> Dexaflow Local is the primary local path. The legacy Docker-Compose demo profile
> (`DEXAFLOW_AUTH_JWT_SECRET=$(openssl rand -hex 32) docker compose --profile demo up --build`, login `admin@dexaflow.local` /
> `admin`) still works for CI / containerized-only environments: see
> [docs/local-deploy.md](https://dexaflow.dexadata.ai/contribute/local-dev-loop/). The pinned Airflow 3.3 UI is a
> tactical MVP choice; a purpose-built Dexaflow UI is the long-term direction
> (ADR 0018).

### Local development

```bash
git clone https://github.com/dexadata/dexaflow
cd dexaflow
make setup            # Go tools, Python parser, pre-commit hook
make build            # builds bin/dexaflow, bin/dexaflow-server, bin/dexaflow-agent

# Start Postgres + Redis (Docker) and apply migrations
make dev-up           # docker compose up --wait + migrate-up; `make dev-down` to stop

# Run the control plane (bootstraps a default admin user)
DEXAFLOW_AUTH_JWT_SECRET=dev DEXAFLOW_BOOTSTRAP_PASSWORD=admin123 ./bin/dexaflow-server &
# API docs (Scalar) at http://localhost:8080/docs ; metrics at http://localhost:9090/metrics

# Author, compile, and register a DAG
./bin/dexaflow init my-dag
./bin/dexaflow compile my-dag --image my-dag:dev -o my-dag/dag.json
TOKEN=$(./bin/dexaflow auth create-token --username admin@dexaflow.local --password admin123)
./bin/dexaflow push my-dag/dag.json --token "$TOKEN"
```

> **Two dev environments.** `make dev-up` runs Postgres + Redis as plain Docker containers on the host for a fast inner loop (control plane on the host). For full in-cluster execution (control plane and dependencies on a local Kubernetes cluster, mirroring production and exercising real task pods), the [Helm chart](helm/dexaflow/README.md) is installable on any K8s cluster: chart-test CI gates every change with `helm lint` + `helm-unittest` (41 tests) + kind install/upgrade smoke. Task execution is on Kubernetes only (ADR 0015); the host containers are dev dependencies, not the execution path.

> The Airflow 3.3.2 UI ships embedded in the server and is served at `/` (see the one-command demo above and `docs/ui-compatibility.md`). The Scalar API reference is at `/docs`. Load tests are the remaining Phase 6 work.

## Comparison

Here is where Dexaflow sits next to the projects it learns from:

| | Airflow | Argo Workflows | Prefect | Dagster | **Dexaflow** |
|---|---|---|---|---|---|
| Language of control plane | Python | Go | Python | Python | **Go** |
| Pod-per-task model | Optional (KubernetesExecutor) | Yes | Optional | Optional | **Yes, only mode** |
| Dependency isolation per DAG | Via `KubernetesPodOperator` | Manual | Partial | Partial | **Native** |
| UI familiar to Airflow users | Yes | No | No | No | **Yes (Airflow UI)** |
| GitOps-first DAG model | Partial (Git DAG bundles) | Yes | Partial | Partial | **Yes** |
| Scheduler in Go (no GIL) | No | Yes | No | No | **Yes** |
| Native observability | Yes (StatsD, OpenTelemetry) | Partial | Partial | Yes | **Built-in** |
| Mental model | Python-native, pluggable executors | K8s-native | Python-native | Software-defined assets | **K8s-native + Airflow vocabulary** |

We borrow from Argo Workflows (container-native), from Prefect (modern developer experience), and from Airflow (the UI and vocabulary). We did not invent any of those. Dexaflow puts them together for teams that run on Kubernetes.

## Engineering Discipline

Dexaflow aims for a high bar, because workflow orchestrators must be boring and reliable to be useful:

- **Strict TDD**: every line of production code is preceded by a failing test ([ADR 0011](https://dexaflow.dexadata.ai/project/adrs/0011-tdd-strict/))
- **golangci-lint A+ stack**: the goreportcard checks (gofmt, govet, gocyclo ≤ 15, golint, ineffassign, misspell) enforced in CI from the first commit ([ADR 0012](https://dexaflow.dexadata.ai/project/adrs/0012-code-quality-standards/))
- **GoDocs on every exported identifier**: no exceptions
- **Supply chain security from day one**: govulncheck, gosec, Trivy, CodeQL, Scorecard, signed releases ([ADR 0014](https://dexaflow.dexadata.ai/project/adrs/0014-supply-chain-security/))
- **Per-phase coverage floors**: rising from 70% to 85% across the MVP phases
- **Native observability**: Prometheus, OpenTelemetry, structured logs from commit one ([ADR 0010](https://dexaflow.dexadata.ai/project/adrs/0010-observability/))

If you contribute, read the [CONTRIBUTING guide](CONTRIBUTING.md) first.

## License

Apache License 2.0. See [LICENSE](LICENSE).

## The name 🇧🇷

> A note from Dexaflow's creator.

Dexaflow started in Brazil, every line of it, from the first commit. I'm
Brazilian, and so are this project's roots.

It was born as **Leoflow**. The *flow* part is easy: it orchestrates workflows.
The *Leo* part is personal. Early in my career, **Leonardo**
([@leonardo-jas](https://github.com/leonardo-jas)), an architect with deep roots
in Brazil's tech industry, taught me to think in **state machines**: states,
transitions, invariants, the things that must never happen. Years later, the
core of this project turned out to be exactly that: a scheduler that is,
underneath, a state machine. Naming it after the person who taught me that was
the obvious choice.

In v0.5.0 the project took the name of the company that builds it, DexaData,
and became Dexaflow. The dedication stays: it is where this project came from,
and the `leoflow` command, configuration and images keep working for everyone
who adopted it under that name.

A living tribute, paid while he's still very much building, to Leonardo, and to
the many like him who quietly hold up **Latin America's big-data ecosystem**.

Built in Brazil 🇧🇷, for data teams everywhere.

**Alisson Rosa** ([@neochaotic](https://github.com/neochaotic)), creator of Dexaflow

## Acknowledgements

Dexaflow stands on the shoulders of Apache Airflow. The team behind Airflow defined the vocabulary, proved the architecture, and built the UI that Dexaflow reuses without modification in the MVP. This project would not exist without their work, and we credit them at every layer of our documentation.

We also studied the source of Argo Workflows, Prefect, and Dagster carefully. Each made decisions worth borrowing, and we did.

---

> **Star the repo if Dexaflow is useful to you.**
> **Watch the repo if you want a heads-up on every release.**
> **Open an issue if a DAG that runs on Apache Airflow does not run on Dexaflow: pre-1.0 is the time to shape the API.**

---

<sub>Apache Airflow® is a registered trademark of the Apache Software Foundation. Dexaflow is an independent project, not affiliated with or endorsed by the ASF.</sub>

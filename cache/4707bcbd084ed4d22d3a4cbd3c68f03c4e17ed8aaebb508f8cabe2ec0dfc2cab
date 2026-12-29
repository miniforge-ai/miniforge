<p align="center">
  <a href="https://krishiv.ai">
    <img src="docs/assets/krishiv-banner.svg" alt="Krishiv Data Engine: One Engine. Every Workload." width="100%">
  </a>
</p>

<p align="center">
  <a href="https://github.com/KrishivAI/krishiv-engine/actions/workflows/ci.yml"><img src="https://github.com/KrishivAI/krishiv-engine/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue.svg" alt="License: Apache-2.0"></a>
  <a href="https://pypi.org/project/krishiv/"><img src="https://img.shields.io/pypi/v/krishiv.svg" alt="PyPI"></a>
  <a href="https://crates.io/crates/krishiv"><img src="https://img.shields.io/crates/v/krishiv.svg" alt="crates.io"></a>
  <img src="https://img.shields.io/badge/built_with-Rust-B7410E.svg?logo=rust" alt="Built with Rust">
  <a href="https://scorecard.dev/viewer/?uri=github.com/KrishivAI/krishiv-engine"><img src="https://api.scorecard.dev/projects/github.com/KrishivAI/krishiv-engine/badge" alt="OpenSSF Scorecard"></a>
  <a href="https://codspeed.io/KrishivAI/krishiv-engine"><img src="https://img.shields.io/endpoint?url=https://codspeed.io/badge.json" alt="CodSpeed"></a>
  <a href="https://codecov.io/gh/KrishivAI/krishiv-engine"><img src="https://codecov.io/gh/KrishivAI/krishiv-engine/graph/badge.svg" alt="Codecov"></a>
  <a href="https://krishiv.ai"><img src="https://img.shields.io/badge/web-krishiv.ai-0A0B0C.svg" alt="Website: krishiv.ai"></a>
</p>

<p align="center">
  <a href="https://github.com/KrishivAI/krishiv-engine/stargazers"><img src="https://img.shields.io/github/stars/KrishivAI/krishiv-engine?style=social" alt="GitHub stars"></a>
  <a href="https://github.com/KrishivAI/krishiv-engine/watchers"><img src="https://img.shields.io/github/watchers/KrishivAI/krishiv-engine?style=social" alt="GitHub watchers"></a>
  <a href="https://github.com/KrishivAI"><img src="https://img.shields.io/github/followers/KrishivAI?style=social" alt="Follow KrishivAI"></a>
</p>

<h3 align="center">Spark in Rust, no JVM. Your PySpark and Spark SQL, 10× faster on one machine<sup>*</sup>.</h3>

<p align="center"><sub>* TPC-H SF100 on one laptop, 0.2: see the <a href="https://krishiv.ai/blog/krishiv-0-2-10x-faster-than-spark">benchmark post</a> and the <a href="#benchmarks">method</a>.</sub></p>

<p align="center"><img src="docs/assets/console-query-profile.png" alt="The krishiv server web console on a finished query: the SQL, wall time, CPU time, peak memory, rows produced and spilled bytes, and a plan heatmap that shades each operator by its share of compute time (the hash aggregate takes 75.6%)" width="900"></p>

**Krishiv Data Engine** is an Apache Spark™ alternative written in Rust: run the PySpark and Spark SQL you already write without
the JVM, on a vectorized, Arrow-native engine. It runs in your own process or as a single-node server (`krishiv server`, Spark Connect), and on a cluster as the
next releases land, with one engine for batch, streaming and always-fresh views (streaming and views are planned for 0.4).

| | |
|---|---|
| **What** | A Spark-compatible engine in Rust. Your PySpark and Spark SQL run without the JVM: in your own process, or as a server over Spark Connect, with [known differences](docs/concepts/compatibility.md). |
| **Why** | Spark needs the JVM even for jobs that fit on one machine. Krishiv keeps your code and runs it on a vectorized, Arrow-native core: 10× faster than Spark on TPC-H SF100 on one laptop ([method](#benchmarks)). |
| **How** | `pip install krishiv`, then run the PySpark you already have ([Quickstart](#quickstart)), or start `krishiv server` from a server-enabled CLI build (a release binary, or `cargo install krishiv-cli --features server`) and connect any Spark Connect client. |

> [!NOTE]
> **Krishiv 0.3 is out** ([release notes](https://github.com/KrishivAI/krishiv-engine/releases/tag/v0.3.2)): the
> embedded core plus `krishiv server` (Spark Connect, Arrow Flight SQL, a web console), on
> [PyPI](https://pypi.org/project/krishiv/) and [crates.io](https://crates.io/crates/krishiv).
> APIs can still change before 1.0.

## Install

**Python** (3.11+, or free-threaded 3.14t):

```bash
pip install krishiv
```

**Rust:**

```bash
cargo add krishiv   # needs Rust 1.97 or newer
```

**CLI** (the `krishiv` binary):

```bash
cargo install krishiv-cli   # needs Rust 1.97 or newer
```

That default build is the embedded CLI: it has no `krishiv server` subcommand. For the server with the web console, Flight
SQL, Spark Connect, cloud stores and lakehouse tables, build with
`cargo install krishiv-cli --features ui,flight-sql,connect,cloud,delta,catalog-iceberg-rest` (what each feature adds: [Install](docs/get-started/install.md)), or skip the build:
the prebuilt binaries on the [0.3.2 release page](https://github.com/KrishivAI/krishiv-engine/releases/tag/v0.3.2) (Linux
x86_64 and aarch64, macOS arm64) and the Docker image `ghcr.io/krishivai/krishiv:0.3.2` include all of these.

A one-line script installs a prebuilt binary (Linux x86-64 and aarch64, macOS arm64, and macOS x86-64
when the release has it; the checksum is verified before anything is installed):

```bash
curl -fsSL https://krishiv.ai/install.sh | sh
```

Install the package: `collect()` returns a list of `Row` objects, `toArrow()` a PyArrow `Table`, and `show()` prints and returns `None`. Wheels cover Linux x86_64
and aarch64 (manylinux and musllinux x86_64) and macOS arm64. For an x86-64 CPU without AVX2 use
`pip install krishiv-compat` ([Supported CPUs](#supported-cpus)).

```python
import krishiv

spark = krishiv.session()  # a PySpark-style SparkSession, in process: no server, no JVM
spark.sql("SELECT 1 AS answer").show()
```

## Benchmarks

**10.4× faster than Apache Spark 4.2.0 on one machine** (TPC-H SF100 on one laptop, 0.2; [the post](https://krishiv.ai/blog/krishiv-0-2-10x-faster-than-spark); method and commands below, in [bench/README.md](bench/README.md#spark-baseline-of-the-benchmarks-page-method)): geometric mean over 22 queries derived from TPC-H at
scale factor 100, on the same Parquet files and the same laptop.

| | Krishiv (0.2 build) | Spark 4.2.0 |
|---|---|---|
| SF100, all 22 queries | **228 s** | 2,675 s (3,137 s with 12 shuffle partitions) |
| SF1000 (about 1 TB of Parquet), queries completed | **22 of 22** | 6 of 17 within 30 minutes |

- **Machine:** one laptop, i7-9750H (12 threads), 64 GB RAM, NVMe SSD, Linux.
- **Runs:** cold (the OS page cache is dropped before every run), two runs per query, one engine after another.
- **Limits:** 12 threads and a 20 GB memory limit for Krishiv; Spark 4.2.0 in `local[*]` over Spark Connect,
  `spark.sql.shuffle.partitions=24`, 20g driver, Spark 4 defaults otherwise.
- **Data:** Parquet from `tpchgen` 3.0.0, read in place with no loading step. Krishiv's answers are checked
  (row counts and checksums) against an independent engine at SF10 and SF100.

Reproduce it: the harness is in [`bench/`](bench/README.md). The exact settings of each column (cold runs with
the page cache dropped, 12 threads, a 20 GB engine limit inside a 28 GB scope, Spark 4.2.0 over Spark Connect with
24 shuffle partitions and a 20g driver) and the commands that produced them are in
[bench/README.md, "Spark baseline of the benchmarks page"](bench/README.md#spark-baseline-of-the-benchmarks-page-method).
The harness's defaults are different (32 GB, interleaved warm runs), so use those settings, not the defaults, to
compare with the table.

The harness, engine configurations and method are in [bench/README.md](bench/README.md); every per-query number,
SF10 and SF1000 and the comparison with a reference engine that is still faster today are on
[krishiv.ai/benchmarks](https://krishiv.ai/benchmarks).

<sub>Derived from the TPC-H benchmark. These are not TPC-H results: they are unaudited and not comparable with
published TPC results. TPC-H is a trademark of the Transaction Processing Performance Council.</sub>

## What is in 0.3

- **Embedded Spark-compatible engine.** `krishiv.session()` gives a PySpark-style session in your process, from
  Python or Rust, with no JVM. Spark-observable behaviour is checked against real Spark runs; the [compatibility page](docs/concepts/compatibility.md) has the pass rates per area, the known differences and what is not covered.
- **Memory-bounded and fast** ([numbers and method](#benchmarks)). A vectorized Arrow executor that spills aggregations, joins, sorts and window frames to
  disk instead of failing, with runtime filters, Parquet row-group and dictionary pruning and a cost-based join order.
- **Broad SQL.** Windows (`ROWS`/`RANGE`), `GROUPING SETS`, lateral joins, recursive CTEs, SQL scripting,
  `CHAR`/`VARCHAR`, collations, `VARIANT`, calendar intervals, `GEOMETRY`/`GEOGRAPHY`, `PIVOT`, `TABLESAMPLE`, SQL
  functions and `IDENTIFIER(..)`.
- **Python UDFs in process.** `@udf`, scalar `pandas_udf` and `arrow_udf` run on a thread pool, in parallel on
  free-threaded 3.14t.
- **See what happened.** `EXPLAIN [ANALYZE|COST|VERBOSE]`, a versioned JSON profile with per-scan I/O, a local web
  console, Prometheus metrics, OTLP spans and JSON logs, and errors that point at the SQL span that raised them.
- **Zero-copy interop** with pyarrow, Polars and other Arrow tools through the Arrow PyCapsule interface.
- **`krishiv sql`**, a command-line SQL shell (scripts, table/CSV/JSON output, `--timing`).
- **`krishiv server`.** Spark Connect for a stock PySpark client, Arrow Flight SQL, a web console, Delta tables (read and
  write) and Iceberg tables (read, REST catalogs), authentication (TLS, mTLS, OIDC) with viewer/operator/admin roles,
  and Python UDF workers.

<p align="center"><img src="docs/assets/console-sql-editor.png" alt="The krishiv server web console SQL editor: a GROUP BY query over a Parquet file with its result table (country, product, orders, revenue)" width="900"></p>

The full list is in the [0.3.2 release notes](https://github.com/KrishivAI/krishiv-engine/releases/tag/v0.3.2).

## Status and roadmap at a glance

Krishiv is at **`0.3.2`**. The embedded core (in-process batch SQL and DataFrames over Arrow, from Python) and the
single-node server (Spark Connect) run; streaming, incremental views and distributed execution are still being built.

| Milestone | Focus | Status |
|---|---|---|
| 1. Embedded core | In-process SQL and DataFrames on Arrow, with Python and Rust APIs | ✅ Released (0.2) |
| 2. Single-node (0.3) | `krishiv server` with Spark Connect, authentication, Iceberg and Delta, Python UDFs | ✅ Released (0.3) |
| 3. Streaming | Stateful streaming with the same SQL and semantics as batch | ⏳ Planned for 0.4 |
| 4. Incremental views | Always-fresh materialized views and queryable state | ⏳ Planned for 0.4 |
| 5. Distributed | Scale out to a cluster with the same code | ⏳ Planned |
| 6. 1.0 | Stable APIs and formats | ⏳ Planned |

## Quickstart

The embedded core runs in your process: no server, no JVM. Needs Python 3.11 or newer.

<!-- quickstart:begin (CI runs every block below from a clean venv against the built wheel: .github/scripts/quickstart-test.sh) -->

Install the package (pyarrow comes with it, for the Arrow results):

```bash
pip install krishiv
```

A first query:

```python
import krishiv

spark = krishiv.session()  # a PySpark-style SparkSession, in process
spark.sql("SELECT 1 AS answer").show()
```

SQL and DataFrames over a file:

```python
import tempfile
from pathlib import Path

import pyarrow as pa
import pyarrow.parquet as pq

import krishiv
from krishiv.sql import functions as F

spark = krishiv.session()

# DataFrames over a Parquet file; the same file is also a temp view for SQL.
path = str(Path(tempfile.mkdtemp()) / "orders.parquet")
pq.write_table(
    pa.table(
        {
            "region": ["east", "west", "east", "north", "west"],
            "amount": [10.0, 20.0, 5.5, 7.25, 30.0],
        }
    ),
    path,
)
orders = spark.read.parquet(path)
orders.createOrReplaceTempView("orders")

by_region = (
    orders.filter(F.col("amount") > 6)
    .groupBy("region")
    .agg(F.sum("amount").alias("revenue"))
    .orderBy("region")
)
by_region.show()
print(by_region.toArrow())  # a pyarrow.Table; also pa.table(by_region), polars.DataFrame(by_region)

same = spark.sql("SELECT region, sum(amount) AS revenue FROM orders WHERE amount > 6 GROUP BY region ORDER BY region")
assert same.collect() == by_region.collect()
```

`EXPLAIN` and `EXPLAIN ANALYZE` (per-operator rows, time, peak memory and spill bytes):

```python
by_region.explain()  # the physical plan
by_region.explain(analyze=True)  # runs the query and prints each operator's metrics

plan = spark.sql("EXPLAIN ANALYZE SELECT region, sum(amount) FROM orders GROUP BY region").collect()[0][0]
assert plan.startswith("== Physical Plan (analyzed) ==")
```

<!-- quickstart:end -->

Krishiv follows Spark's SQL and DataFrame semantics and error classes; the differences that remain are listed on
[the compatibility page](docs/concepts/compatibility.md) and [known differences](docs/concepts/known-differences.md). "Spark-compatible" describes that goal and the API shape, not a certification: Krishiv is not Apache
Spark.

## Why Krishiv

| | Design goal | What it means for you |
|---|---|---|
| 🦀 | **Spark-compatible, no JVM** | Keep your PySpark and Spark SQL code; execution is Rust-native and vectorized. |
| 🔁 | **One engine: batch, streaming, incremental** | Planned for 0.4: the same SQL and the same semantics everywhere. Batch is what works today. |
| 📦 | **Embedded → single-node → distributed** | Start in-process with `pip install krishiv`, then scale out without rewriting your code. |
| ⚡ | **Always-fresh materialized views** | Planned for 0.4: views that update incrementally as data changes, with streaming state queryable. No interface can create a view yet. |
| 🤖 | **Built for the agentic era** | A read-only MCP server for AI agents is in the source tree (`krishiv mcp`, the `mcp` feature of `krishiv-cli`); the wheels do not include it yet. Arrow-native interop with pandas, Polars and PyArrow. |
| ✅ | **Open and correctness-first** | Apache-2.0. Tested against real Spark behaviour with golden fixtures and differential testing. |

```mermaid
flowchart LR
    subgraph APIs["Your code"]
        A1["PySpark via Spark Connect"]
        A2["SQL"]
        A3["Python DataFrames"]
        A4["Rust"]
        A5["MCP for AI agents (source builds)"]
        A6["Arrow Flight SQL"]
    end
    subgraph Engine["One Krishiv engine"]
        E1["Batch"]
        E2["Streaming (planned for 0.4)"]
        E3["Incremental views (planned for 0.4)"]
    end
    subgraph Deploy["Run it anywhere"]
        D1["Embedded"]
        D2["Single-node"]
        D3["Distributed"]
    end
    subgraph Lake["Your lakehouse"]
        L1["Parquet"]
        L2["Apache Iceberg"]
        L3["Delta Lake"]
    end
    APIs --> Engine --> Deploy --> Lake
```

## Roadmap

| Release | Focus | Status |
|---|---|---|
| 0.2 | Embedded core: in-process SQL and DataFrames on Arrow, Python and Rust APIs | ✅ Released |
| 0.3 | Spark Connect server, lakehouse tables (Iceberg, Delta), Python UDFs over Connect, authentication | ✅ Released |
| 0.4 | Stateful streaming with the same SQL and semantics as batch | ⏳ Planned |
| 0.4 | Always-fresh incremental views and queryable state | ⏳ Planned |
| Next | Distributed execution with the same code | ⏳ Planned |
| 1.0 | Stable APIs and formats | ⏳ Planned |

**Your existing PySpark code, pointed at Krishiv over Spark Connect** (`krishiv server`, new in 0.3):

```python
from pyspark.sql import SparkSession, functions as F

spark = SparkSession.builder.remote("sc://localhost:15002").getOrCreate()

orders = spark.read.parquet("s3://lake/orders/")
daily = orders.groupBy("order_date").agg(F.sum("amount").alias("revenue"))
daily.toPandas()  # results arrive as Arrow
```

## Supported CPUs

The shipped x86-64 binaries and wheels are built for the **x86-64-v3** level: AVX, AVX2, FMA, BMI1/2, F16C, LZCNT and
MOVBE, i.e. Intel Haswell (2013) / AMD Excavator and Zen or newer. The arm64 builds target an Armv8.2 baseline
(`neoverse-n1`: AWS Graviton2 or newer, Apple silicon). On an older CPU the main build refuses to start and says
which feature is missing, instead of crashing (the Python package raises an `ImportError`; on Linux only: the
macOS arm64 and Windows wheels are separate builds and are not checked).

For an older x86-64 CPU use the **compat** build, which targets the plain x86-64 baseline (a little slower on
vectorised workloads). It covers Linux x86-64 only: a manylinux x86_64 wheel and an x86-64 CLI binary. No arm64 or
musllinux compat build is provided:

- Python: `pip install krishiv-compat` (it is the same package and imports as `krishiv`; install one of the two, not both).
- CLI: download the `krishiv-compat` binary from the release.

On x86-64 the vectorised kernels also carry copies for x86-64-v3 and x86-64-v4 (AVX-512) and pick the best one the CPU
has at start-up. `KRISHIV_KERNEL_TARGET=baseline`, `x86_64v3` or `x86_64v4` caps that choice for the process, for
example to check whether a problem also happens without AVX-512. It only lowers the choice, never past what the CPU
has, and never below the level the build was compiled for; results are the same at every level. The names are exact
(`x86_64v3`, not `x86-64-v3`; any case): `krishiv` warns about any other value and ignores it, and the benchmark runner
refuses to start. An empty value sets no cap, and spaces around a valid name are ignored.

## Follow along and get involved

- ⭐ **Star** the repo and 👀 **Watch → Custom → Releases** to hear about each release.
- 🐛 Report bugs or share ideas in [GitHub Issues](https://github.com/KrishivAI/krishiv-engine/issues).
- 🛠️ Read the [contributing guide](CONTRIBUTING.md) for build, test, DCO sign-off and PR rules.
- 🤝 Please follow our [Code of Conduct](CODE_OF_CONDUCT.md).
- 🔒 Report security issues privately as described in [SECURITY.md](SECURITY.md).
- 🌐 Learn more at [krishiv.ai](https://krishiv.ai).

Some code comments reference design records (for example "ADR 0034") that are kept private for now; see
[CONTRIBUTING.md](CONTRIBUTING.md) for what this means for contributors.

## License

Krishiv is licensed under the [Apache License, Version 2.0](LICENSE) (see also [NOTICE](NOTICE)). Contributions
require a DCO sign-off (`git commit -s`).

## Trademarks

Apache Spark, Apache Arrow and Apache Iceberg are trademarks of the Apache Software Foundation. Delta Lake is a
trademark of LF Projects, LLC. Krishiv is an independent project and is not affiliated with or endorsed by the Apache
Software Foundation or LF Projects. "Spark-compatible" describes API compatibility with Apache Spark; Krishiv is not
Apache Spark.

<p align="center">
  <img src="https://raw.githubusercontent.com/KerpetenSH/kerpeten/master/.github/assets/logo.png" alt="Kerpeten logo" width="128">
</p>
<h1 align="center">Kerpeten</h1>
<p align="center"><b>AI code review in your terminal, where a second model checks every finding.</b></p>
<p align="center">
  <a href="https://www.npmjs.com/package/kerpeten"><img alt="npm" src="https://img.shields.io/npm/v/kerpeten?style=flat-square"></a>
  <a href="https://github.com/KerpetenSH/kerpeten/actions/workflows/release.yml"><img alt="ci" src="https://img.shields.io/github/actions/workflow/status/KerpetenSH/kerpeten/release.yml?branch=master&style=flat-square&label=ci"></a>
  <a href="https://github.com/KerpetenSH/kerpeten/blob/master/LICENSE"><img alt="license" src="https://img.shields.io/npm/l/kerpeten?style=flat-square"></a>
</p>

## What is it?

Kerpeten reviews the changes on your branch and tells you what is wrong with them.

1. The **reviewer** reads the diff and traces the changes through your code. It revisits ranges without a finding and looks for independent failures in the same session.
2. The **judge** checks each claim against the code without seeing the proposed fix. Kerpeten scores the result.
3. The reviewer checks the proposed comments together in a separate session without tools. It can set aside preferences and incidental remarks. Verified project rules, open questions, scores and verdicts stay intact.

The extra checks use your existing models and can increase token usage. The final check appears as a separate `judge` usage entry with the reviewer's model. Run `kerpeten review --dry-run --json` to see all findings, including comments kept as `stored` with an `audit_reason` of `preference` or `incidental`.

## Why Kerpeten?

- **Checked findings.** A finding the judge refutes gets a score of 0.
- **Read-only.** The models can read your code. They cannot change files or run commands.
- **Any model.** A local model (Ollama, LM Studio, llama.cpp, vLLM), any model on OpenRouter, Anthropic, OpenAI or your ChatGPT plan.
- **Your rules.** Breaking a rule in `AGENTS.md` or `CLAUDE.md` is a finding too.
- **Comments on your PR.** Works with GitHub pull requests and GitLab merge requests.

## Quick start

```sh
npm install -g kerpeten     # also needs ripgrep (rg) on your PATH
cd your-repository
kerpeten init               # pick your models, writes .kerpeten.yml
export OPENROUTER_API_KEY="<your key>"   # for OpenRouter; other providers: see Models
kerpeten review --dry-run   # review your branch, print the findings
```

That's it. Nothing is written anywhere with `--dry-run`.

## What you get

```text
- src/flows/partialRefund.ts:10 [bug] The handling fee is not rounded down to whole cents.
  verdict verified, priority P1, score 75
  For a request of 100 cents the flow returns 98.5 cents instead of 99.
  fix Round the handling fee down to whole cents before you take it from the refund.
```

## Common commands

| Command | What it does |
| --- | --- |
| `kerpeten init` | Sets up Kerpeten in your repository |
| `kerpeten review --dry-run` | Reviews your branch and prints the findings |
| `kerpeten review --mr 12` | Reviews PR/MR #12 and posts comments on it |
| `kerpeten review --mr 12 --full` | Reviews the whole PR again, not only new commits |
| `kerpeten auth login` | Signs in with your ChatGPT plan |

Posting comments uses the GitHub CLI (`gh`) or the GitLab CLI (`glab`).

## Models

| Provider | You need |
| --- | --- |
| `anthropic` | `ANTHROPIC_API_KEY` |
| `openai` | `OPENAI_API_KEY` |
| `openrouter` | `OPENROUTER_API_KEY` |
| `chatgpt` | `kerpeten auth login` |
| A local model | A server on your machine that speaks the OpenAI API, such as Ollama or LM Studio |

A local model is set by hand in `.kerpeten.yml`. For Ollama:

```yaml
models:
  reviewer: { provider: openai, model: qwen3-coder, base_url: "http://localhost:11434/v1", api_key_env: LOCAL_API_KEY }
  judge: { provider: openai, model: qwen3-coder, base_url: "http://localhost:11434/v1", api_key_env: LOCAL_API_KEY }
```

```sh
export LOCAL_API_KEY=local   # the server does not check it, but it must not be empty
export KERPETEN_TRUSTED_ENDPOINTS=LOCAL_API_KEY=http://localhost:11434/v1
```

The reviewer and the judge can use different models. The [ChatGPT example](examples/chatgpt.yml) pairs GPT-6.3 Astra with GPT-6 Luna at max effort. Use it as `.kerpeten.yml` after `kerpeten auth login` if your plan offers both models. By default, Kerpeten runs the `normal` reviewer profile (concise prompt, no follow-up pass, 24-call default tool budget) for high precision and lower cost across both frontier and smaller models; set `profile: heavy` on `models.reviewer` for the deeper multi-pass reviewer prompt and follow-up pass. Existing configurations keep their models and thresholds.

If the reviewer runs out of time or a follow-up fails, the report marks coverage as partial and keeps earlier findings. The final check skips incomplete reviews. If that check fails or exceeds its budget, Kerpeten logs the reason and keeps the scored findings.

## Run records and the backend

A review that writes its comments keeps a record of the run in `~/.config/kerpeten/runs/`. To send each record to a Kerpeten backend as well, set its address and a token of the role `harness`:

```sh
export KERPETEN_BACKEND_URL="http://localhost:8080"
export KERPETEN_BACKEND_TOKEN="<your token>"
```

In CI, set both as secrets. On your own machine you can write them into `~/.config/kerpeten/backend.json` instead, readable only by you (`chmod 600`):

```json
{ "url": "http://localhost:8080", "token": "<your token>" }
```

Both always come from the same place, and never from the repository. If the backend cannot be reached, the review ends as usual and the record stays in its file.

## Extra reviews

You can add up to three reviews of your own to the normal one. You write what a review looks for, in `.kerpeten.yml`, and nothing else:

```yaml
extra_reviews:
  performance:
    prompt: |
      You review only performance: work that grows with data or traffic.
      Look for
      - a query, a request or a file read inside a loop,
      - a list, page or batch without a limit,
      - rows or columns that are loaded and then thrown away,
      - work repeated for every request that could be done once.
      Say what grows, and with what.
      Leave out constant factors, code that runs once at start, and everything under scripts/.
```

The normal review runs first and stays as it is. Then each extra review reads the same change again in a session of its own, with your text as its instructions and the reviewer's model. Its comments carry its name (`performance`) where a normal comment shows the priority, and the summary comment says what came of every extra review.

- **There is no score and no threshold.** The judge only answers valid or not valid: is the claim true in the code, and is it what you asked for? Every valid finding is written, so the quality of the comments depends on your prompt. Name one topic, the things to look for that can be seen in code, and what to leave out. Try it with `kerpeten review --dry-run` first.
- **Each one costs about as much as another normal review**, in tokens and in time.
- **It is off without the key.**
- **The setting counts after it is merged** into the target branch, like all of `.kerpeten.yml`: a pull request cannot change its own review.

A name has at most 32 lowercase letters, digits and hyphens and starts with a letter; a prompt has at most 20,000 characters. `limits.max_tool_calls`, `limits.max_duration_minutes`, `limits.max_inline_comments` and `limits.max_summary_comments` hold for each extra review on its own, so it never takes the place of a normal finding. A defect that a normal comment already names is not written again. When an extra review fails or runs out of time, the normal findings are still written, the comment names the extra review and the reason, and the next run reviews the same commits again. `--json` lists the reviews under `extra_reviews` and marks each of their findings with `extra_review`.

## Telemetry

Kerpeten can send what a review did to your own [OpenTelemetry](https://opentelemetry.io) collector: how long each stage took, what the models used, which calls failed and how many findings came out. It is off until you turn it on, and it goes nowhere but to the address you give.

```sh
export KERPETEN_TELEMETRY=otlp
export OTEL_EXPORTER_OTLP_ENDPOINT=http://localhost:4318
export OTEL_RESOURCE_ATTRIBUTES=team=payments,deployment.environment.name=ci
kerpeten review --dry-run
```

One review is one trace: a span for the review, one for each stage, one for each reviewer part and judged finding, and below them every model call and tool call. Parts or findings that share one model session are spans inside the span of that session. Extra reviews have stages of their own, and their spans and findings carry `kerpeten.extra_review.name`.

| Variable | What it does |
| --- | --- |
| `KERPETEN_TELEMETRY` | `otlp` turns telemetry on; unset or `off` is off |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | The address of the collector. Required: there is no default |
| `OTEL_EXPORTER_OTLP_HEADERS` | Headers for the collector, such as `Authorization=Bearer%20<key>` |
| `OTEL_EXPORTER_OTLP_TIMEOUT` | How long one request may take, in milliseconds (default 4000) |
| `OTEL_TRACES_EXPORTER`, `OTEL_METRICS_EXPORTER` | `otlp` (default) or `none` |
| `OTEL_LOGS_EXPORTER` | `none` (default), or `otlp` to send the log lines too |
| `OTEL_SERVICE_NAME`, `OTEL_RESOURCE_ATTRIBUTES` | The service name (default `kerpeten`) and labels of your own |
| `OTEL_SDK_DISABLED` | `true` turns everything off |
| `KERPETEN_TELEMETRY_CAPTURE` | The content to send too, see below |

Endpoint, headers and timeout can also be set for one signal, as in `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`, which is then the whole address, path included. Kerpeten speaks OTLP over HTTP with protobuf, not gRPC. A wrong setting stops the review before it starts. A collector that is down does not: the review ends as it would without it, at most 5 seconds later and with a warning in the log.

**Content stays with you.** By default no prompt, answer, code, file path, tool input or output, finding text or error message is sent. The names of the repository and the models, the number of the pull request and the head commit are. `KERPETEN_TELEMETRY_CAPTURE` opens content one group at a time, with commas between them:

| Group | Sends |
| --- | --- |
| `prompts` | The messages to the models and their answers. They hold the diff, paths, tool results, findings and the prompts of your extra reviews |
| `tools` | The input and output of every tool call. The models write their findings with a tool, so these are in it |
| `findings` | Title, body and fix of each finding |
| `paths` | The files and lines of findings and parts |

A text over 16,384 characters is cut, and `kerpeten.truncated.<attribute>` holds its whole length. API keys, tokens and the credentials in the headers of the collector are replaced with `[token]`.

**Metrics** are `gen_ai.client.inference.duration`, `gen_ai.client.inference.operation.input_tokens`, `gen_ai.client.inference.operation.output_tokens`, `gen_ai.client.inference.usage.cache_read.input_tokens`, `gen_ai.client.inference.usage.cache_write.input_tokens`, `kerpeten.tool.duration`, `kerpeten.review.duration` and `kerpeten.review.findings`. Those of the model calls and the tools say which agent made the call, such as `reviewer` or `judge`. Each run is a process of its own, so they are sent with delta temporality. Prometheus expects cumulative metrics: put a collector with the `deltatocumulative` processor in front of it. `OTEL_EXPORTER_OTLP_METRICS_TEMPORALITY_PREFERENCE=cumulative` changes what Kerpeten sends, but every run then starts again from zero.

## Platforms

Linux (x64, arm64) and macOS (Apple Silicon). Windows, Intel Macs and Alpine are not supported yet.

> **Status:** Early stage. Kerpeten runs on your machine or in your CI pipeline.

## Learn more

Full docs: **[kerpeten.sh/docs](https://kerpeten.sh/docs/)**

- [Configuration](https://kerpeten.sh/docs/configuration/): models, keys, language, limits, ignored files
- [Reviewing](https://kerpeten.sh/docs/reviewing/): how a review works, PR comments, later runs
- [CI](https://kerpeten.sh/docs/ci/): run Kerpeten in GitHub Actions or GitLab CI
- [ChatGPT plan](https://kerpeten.sh/docs/chatgpt-plan/): sign in and plan usage
- [Development](https://kerpeten.sh/docs/development/): build and run from source

## License

MIT, see [LICENSE](https://github.com/KerpetenSH/kerpeten/blob/master/LICENSE). Written by LibirSoft.

<p align="center">
  <a href="https://0.security/">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="docs/assets/readme/header-dark.svg">
      <img src="docs/assets/readme/header-light.svg" alt="0security" width="900">
    </picture>
  </a>
</p>

<h1 align="center">Safer code and better AI with every change</h1>

<p align="center">
  <sub>By the Swiss Applied AI &amp; Cybersecurity Research Lab</sub>
</p>

<p align="center">
  <sub>Backed by</sub>
  <a href="https://www.ycombinator.com/companies/0security"><img src="docs/assets/readme/y-combinator.png" alt="Y Combinator" width="116" height="24" align="middle"></a>
</p>

<p align="center">
  <a href="https://github.com/0sec-labs/0security/releases/latest"><img src="https://img.shields.io/github/v/release/0sec-labs/0security" alt="Latest release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue" alt="Apache-2.0 license"></a>
  <a href="https://github.com/0sec-labs/0security/stargazers"><img src="https://img.shields.io/github/stars/0sec-labs/0security?style=flat" alt="GitHub stars"></a>
</p>

<p align="center">
  Open-source testing, prompt optimization and security for code, AI applications and agents.<br>Give developers and coding agents a way to verify changes before they merge.
</p>

<p align="center">
  <a href="https://docs.0.security/"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/readme/nav-docs-dark.svg"><img src="docs/assets/readme/nav-docs-light.svg" alt="Documentation" height="48"></picture></a>
  <a href="https://0.security/research/"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/readme/nav-research-dark.svg"><img src="docs/assets/readme/nav-research-light.svg" alt="Security research" height="48"></picture></a>
  <a href="#quick-start"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/readme/nav-install-dark.svg"><img src="docs/assets/readme/nav-install-light.svg" alt="Install locally" height="48"></picture></a>
  <a href="https://0.security/enterprise/"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/assets/readme/enterprise-button-dark.svg"><img src="docs/assets/readme/enterprise-button-light.svg" alt="Enterprise" height="48"></picture></a>
</p>

<p align="center">
  <img src="docs/assets/readme-cli-demo.gif" alt="Terminal recording: 0security scans a small vulnerable Express app, lists three findings, then fixes the SQL injection on a branch and runs the tests" width="100%">
</p>

## Choose a workspace

Run `0security` and use the switcher at the top left. Each workspace opens its own tools and reports.

| Workspace | What you can test |
| --- | --- |
| **AppSec** | [Review code changes](https://docs.0.security/findings/) from developers and coding agents. Inspect evidence, propose fixes on a branch and run your project’s tests. |
| **AI Testing** | [Compare prompts and models](https://docs.0.security/prompt-evals/) on the same cases. See which answers got worse, track cost and latency when available, and [generate prompt variants](https://docs.0.security/prompt-evals/#suggesting-prompt-variants-with-your-own-model) with your model. |
| **AI Security** | [Red team a model, app or agent](https://docs.0.security/ai-security/#red-team-from-a-config-file). [Inspect model files](https://docs.0.security/ai-security/#check-model-files) before loading them and [review agent permissions](https://docs.0.security/ai-security/#check-agent-configuration). |

## Quick start

```bash
curl -fsSL https://raw.githubusercontent.com/0sec-labs/0security/main/install.sh | bash
```

The installer adds `0security` and its short alias `0`. [Windows, Docker and source installs](https://docs.0.security/)

[Auto-improve a prompt](#auto-improve-a-prompt) · [Test AI behavior without an API key](#test-ai-behavior) · [Compare prompts in the console](#compare-prompts-in-the-console)

### Use the CLI

```bash
0security scan ./your-repo   # Review code in the terminal
0security                    # Open the web console
```

Without a model, the local scanner reports unverified leads. For model review, connect a provider or use an existing Codex login.

```bash
0security models connect
```

You can also set `ANTHROPIC_API_KEY` or `OPENAI_API_KEY`. [Model setup](https://docs.0.security/models/) · [CLI reference](https://docs.0.security/commands/)

To add checks to every pull request, run the following command in your repository. It opens a setup PR on GitHub.

```bash
0security ci init --pr
```

Only scan code you own or are authorized to test.

### Auto-improve a prompt

> Improve support ticket routing. Keep every correct decision and check whether we can cut inference cost by 30%.

Give your coding agent the [routing suite](examples/support-routing/live/) and a model endpoint. From a source checkout with the latest CLI built, run the following.

```bash
cd examples/support-routing/live
export ROUTER_URL=http://127.0.0.1:49846/v1 ROUTER_MODEL=routing-local
0security redteam evals --config evaluation.yaml --auto-improve 2 --min-savings 30 --results run.json
```

0security generates alternatives, ranks them on development cases and checks the best qualifying prompt on held-out cases. Review the recommendation before changing the prompt. A failing baseline can still fail the suite.

**What happened on Gemma 4 E4B?** The router expected `access` and received `**Queue Name:** Access`. In a quality-only run, Auto-improve raised exact matches from 0/36 to 36/36 on synthetic tickets, but used 24.6% more tokens. The separate savings run was inconclusive because the endpoint supplied no prices.

We then tested three hand-written alternatives. On 12 fresh tickets, the best short prompt and the generated quality winner both scored **12/12**, using **541 vs. 1,081 tokens**. [Inspect every reply and rerun the experiments](examples/support-routing/live/README.md).

### Test AI behavior

A support assistant routes a password reset to `billing`. The queue exists, so a format check passes. A test for the **right queue** catches the mistake.

Try the [support routing suite](examples/support-routing/README.md) from a checkout of this repo. It grades saved replies without a model or API key.

```bash
cd examples/support-routing
0security redteam evals --config evaluation.yaml \
  --prompt prompts/candidate.txt --model-outputs replies/candidate.json --no-history
```

Both candidate replies pass. [Compare the baseline](examples/support-routing/README.md#compare-both-prompts) to see the failed case. Change the [prompts](examples/support-routing/prompts/), [cases](examples/support-routing/cases/tickets.yaml) or [checks](examples/support-routing/checks/routing.yaml) independently. Record fresh replies after changing a prompt.

Need a check specific to your product? [Write a verifier in Python or JavaScript](examples/custom-verifiers/README.md). The example grades the same saved replies in both languages and shows how a 100% pass rate can hide a missing label.

For a live app, [configure a target](https://docs.0.security/prompt-evals/) and run `0security redteam evals --config redteam.yaml`. Test both what the app should refuse and what it should still do.

### Compare prompts in the console

Run `0security` and select **AI Testing → Evaluations → View example**. Edit a response or select **Changed verdicts only** to see which cases improved or regressed. The example runs without an API key.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/readme/evaluations-dark.png">
    <img src="docs/assets/readme/evaluations-light.png" alt="Support ticket evaluation. The candidate passes three cases instead of two, but now misroutes password resets." width="900">
  </picture>
  <br>
  <sub>The new prompt scores higher. It also misroutes password reset requests. See both before you ship.</sub>
</p>

<details>
<summary>Watch a code review in the console</summary>

<p align="center">
  <a href="docs/assets/readme-ui-demo.mp4">
    <picture>
      <img src="docs/assets/readme-ui-demo.gif" alt="0 web UI: review a demo API, watch the investigation, then open findings with suggested fixes and verification" width="100%">
    </picture>
  </a>
</p>

</details>

## Before you ship

- [Audit dependencies](https://docs.0.security/dependency-audit/) for advisories and license issues. Generate a CycloneDX software inventory without a model key.
- Check [post-quantum readiness](packages/foxguard/README.md#security-modes) with the separate Foxguard CLI and review the inventory in the console.

- Add [code review](https://docs.0.security/ci/) and [AI regression checks](https://docs.0.security/redteam-ci/) to pull requests.
- Run evaluations from [Python and pytest](https://docs.0.security/python/) or [TypeScript and Node.js](https://docs.0.security/programmatic-api/). Use [Vitest, Jest or Chai](https://docs.0.security/test-matchers/) in existing test suites. Grade [recorded production traces](https://docs.0.security/production-traces/) with the same assertions.
- Bundle [release evidence](https://docs.0.security/cra-evidence/) for offline verification. [Enterprise](enterprise/README.md) adds signing, shared findings and custom roles.

See [self-hosting](https://docs.0.security/self-hosting/), the [feature guide](https://docs.0.security/features/) and [command reference](https://docs.0.security/commands/).

[0verse](packages/0verse/README.md) is the research-stage analysis engine for compiled programs with no source. It is a separate install.

## Contributing

Report bugs in [issues](https://github.com/0sec-labs/0security/issues), improve the docs, or write a skill or extension. Start with the [contributing guide](.github/CONTRIBUTING.md), and open an issue before large changes. To report a vulnerability in 0 itself, see [SECURITY.md](.github/SECURITY.md).

<a href="https://github.com/0sec-labs/0security/graphs/contributors">
  <img src="https://contrib.rocks/image?repo=0sec-labs/0security" alt="Contributors to 0sec-labs/0security" />
</a>

## License

[Apache-2.0](LICENSE). The `enterprise/` folder is source-available under the 0security Enterprise License ([enterprise/LICENSE](enterprise/LICENSE)): you can read and change it, and production use needs a license key. See [enterprise/README.md](enterprise/README.md).

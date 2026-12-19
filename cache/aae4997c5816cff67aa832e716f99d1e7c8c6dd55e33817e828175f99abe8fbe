# Durable Workflow PHP SDK

<p align="center">
  <a href="https://github.com/durable-workflow/sdk-php/actions/workflows/ci.yml?query=branch%3Amain"><img src="https://github.com/durable-workflow/sdk-php/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI status"></a>
  <a href="https://sonarcloud.io/summary/new_code?id=durable-workflow_sdk-php"><img src="https://sonarcloud.io/api/project_badges/measure?project=durable-workflow_sdk-php&amp;metric=alert_status" alt="Quality Gate"></a>
  <a href="https://packagist.org/packages/durable-workflow/sdk"><img src="https://img.shields.io/packagist/v/durable-workflow/sdk.svg" alt="Packagist version"></a>
  <a href="https://packagist.org/packages/durable-workflow/sdk"><img src="https://img.shields.io/packagist/php-v/durable-workflow/sdk.svg" alt="Supported PHP versions"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/durable-workflow/sdk-php" alt="MIT license"></a>
</p>

The first-party PHP client and worker SDK for
self-hosted [Durable Workflow Server](https://github.com/durable-workflow/server).

The installed `composer.json` declares `supported-server-release-baselines` under
`extra.durable-workflow`: each major maps to its minimum stable Server release.
Readers validate the complete map and refuse missing majors or malformed entries,
including a floor whose major differs from its key. The legacy
`supported-server-versions` field remains the 2.x baseline and must agree with the
map's 2.x entry. Readers without map support retain their existing 2.x behavior.
Worker protocol and capability negotiation still determine available features.
Use it from plain PHP, Laravel, or Symfony to run durable workflows outside the
application process while keeping framework-native configuration, dependency
injection, commands, logging, and tests.

## Install

```bash
composer require durable-workflow/sdk
```

The SDK requires PHP 8.1 or newer. It uses the official `apache/avro` package
for portable payloads and accepts any PSR-18 HTTP client.

Upgrading from PHP SDK 2 requires a workflow registration migration. Register
workflow classes or a `WorkflowFactory` that constructs a fresh handler instead
of passing prebuilt workflow objects. Workflow container bindings must be
transient, while injected collaborators may remain shared. Constructors run
during replay and must be free of external side effects. See the
[registration migration guide](https://php.durable-workflow.com/build/workflows-activities/#migrate-workflow-registration-from-php-sdk-2).

For a minor SDK upgrade, review the [upgrade guide](docs/portal/operate/upgrading.md)
for condition-history compatibility, queue-wide rollout, the occurrence-deadline
upgrade order and static credential validation before replacing workers.

## Choose Your Path

| Starting point | Recommended guide |
| --- | --- |
| Plain PHP client or worker | [First workflow](https://php.durable-workflow.com/getting-started/first-workflow/) |
| Laravel service mode | [Laravel service-mode bridge](https://php.durable-workflow.com/frameworks/laravel/#service-mode) |
| Laravel Workflow v1 or embedded 2.x | [Move to service mode](https://php.durable-workflow.com/frameworks/laravel/#move-an-embedded-application-to-service-mode) |
| Laravel HTTP hosting | [FPM and optional Octane example](examples/laravel-http/) |
| Symfony service mode | [Symfony bundle](https://php.durable-workflow.com/frameworks/symfony/) |
| Runtime authentication | [Authentication guide](https://php.durable-workflow.com/operate/authentication/) |

Laravel applications run Durable Workflow in service mode against a
self-hosted Server. The service-mode bridge supplies container bindings, config,
`php artisan durable-workflow:work`, diagnostics, a facade, and a test fake. Symfony gets
the same application-shaped experience through its bundle and Console worker.
Applications on the embedded `durable-workflow/workflow` library, which is
frozen, move to service mode with the
[Laravel adoption guide](https://php.durable-workflow.com/frameworks/laravel/#move-an-embedded-application-to-service-mode).

## Author a Workflow

Handlers can be ordinary attributed classes resolved by the worker container:

```php
<?php

use DurableWorkflow\Attribute\Activity;
use DurableWorkflow\Attribute\Workflow;
use DurableWorkflow\Worker\ActivityContext;
use DurableWorkflow\Worker\WorkflowContext;

final class GreetingWorkflow
{
    #[Workflow('example.greeting')]
    public function run(WorkflowContext $context, string $name): array
    {
        $greeting = $context->activity('example.greet', [$name]);

        return ['greeting' => $greeting];
    }
}

final class GreetingActivities
{
    #[Activity('example.greet')]
    public function greet(ActivityContext $context, string $name): string
    {
        return "Hello, {$name}";
    }
}
```

Register the classes on a task queue and start polling:

```php
use DurableWorkflow\Client;
use DurableWorkflow\Worker;

$client = new Client(
    getenv('DURABLE_WORKFLOW_SERVER_URL'),
    namespace: getenv('DURABLE_WORKFLOW_NAMESPACE'),
    workerToken: getenv('DURABLE_WORKFLOW_WORKER_TOKEN'),
);

Worker::create($client, 'greetings')
    ->register(GreetingWorkflow::class, GreetingActivities::class)
    ->run();
```

Start the workflow from a client process using a client-role credential:

```php
$client = new Client(
    getenv('DURABLE_WORKFLOW_SERVER_URL'),
    namespace: getenv('DURABLE_WORKFLOW_NAMESPACE'),
    controlToken: getenv('DURABLE_WORKFLOW_CLIENT_TOKEN'),
);

$handle = $client->startWorkflow(
    workflowType: 'example.greeting',
    workflowId: 'greeting-'.bin2hex(random_bytes(12)),
    taskQueue: 'greetings',
    input: ['PHP'],
);

var_dump($handle->result());
```

Use the Server base URL, such as `http://localhost:8080`. Keep client and
worker credentials in separate processes.

The complete [plain PHP quickstart](https://php.durable-workflow.com/getting-started/first-workflow/)
includes the three runnable files, environment setup, expected output, and
common failure diagnostics.

## Environment Variables

Every first-party Durable Workflow SDK reads the same environment names. The
Laravel integration resolves them for you; a plain `Client` takes the values you
pass it in code. Each setting reads its canonical name first, then its aliases
in order. An empty value counts as unset, and explicit configuration always
wins over the environment.

| Setting | Canonical name | Accepted aliases, in order | Laravel default |
| --- | --- | --- | --- |
| Server URL | `DURABLE_WORKFLOW_SERVER_URL` | `DURABLE_WORKFLOW_RUNTIME_URL` | `http://localhost:8080` |
| Worker token | `DURABLE_WORKFLOW_WORKER_TOKEN` | `DURABLE_WORKFLOW_AUTH_TOKEN`, then `DURABLE_WORKFLOW_TOKEN` | none |
| Client token | `DURABLE_WORKFLOW_CLIENT_TOKEN` | `DURABLE_WORKFLOW_AUTH_TOKEN`, then `DURABLE_WORKFLOW_TOKEN` | none |
| Namespace | `DURABLE_WORKFLOW_NAMESPACE` | `DURABLE_WORKFLOW_RUNTIME_NAMESPACE` | `default` |
| Task queue | `DURABLE_WORKFLOW_TASK_QUEUE` | none | `default` |

The shared `DURABLE_WORKFLOW_AUTH_TOKEN` serves both roles; a role-specific
token overrides it for that role. The aliases remain supported.

## Capabilities

- Workflows, activities, child workflows, timers, retries, and heartbeats
- Timers and timeouts in seconds, `'30 minutes'`-style strings, or `DateInterval`
  and `CarbonInterval` values, converted like the embedded Laravel package
- Signals, queries, updates, condition waits, and message streams
- Parallel work, sagas, cancellation, continue-as-new, and version markers
- Schedules, search attributes, memo, external payloads, and worker versioning
- Optional [Avro JSON payloads](docs/sdk-reference.md#avro-json-payloads) where the Server advertises them,
  including workflow-task responses from Native 3.57.0 on, with every map kept
  in its stored order (server#1794)
- Replay testing, in-memory client fakes, Laravel and Symfony test helpers
- Stable workflow handles and machine-readable runtime diagnostics

Configure optional [execution tracing and log correlation](https://php.durable-workflow.com/operate/tracing/) with your application-owned OpenTelemetry provider. Durable caller propagation requires the connected Server to advertise the supported capability.

See the [complete SDK reference](docs/sdk-reference.md) for control-plane APIs,
worker configuration, Message Streams, framework setup, and testing examples.
The generated [API reference](https://php.durable-workflow.com/api/) documents
every public class and method.

## Activity runtime leases

When the runtime advertises `activity_lease_renewal`, the managed Worker keeps
an activity's runtime lease and Worker presence alive independently of a blocking
callback. Ordinary callbacks keep running inline with their original injected
services and captured memory. This requires PHP CLI with `proc_open` enabled.

Runtime maintenance does not record application progress or extend an activity,
heartbeat, workflow or worker-session TTL deadline. Continue calling
`ActivityContext::heartbeat()` when an activity has a heartbeat timeout.
After authority is lost, the Worker discards late outcomes. It cannot undo
external side effects or forcibly stop ordinary inline application code.

The default HTTP transport and static worker credentials work automatically.
Custom HTTP clients or dynamic authentication require
[`withActivityLeaseBootstrap()`](docs/sdk-reference.md#activity-runtime-lease-maintenance)
so the independent process recreates their actual TLS and authentication settings.

## Cooperative cancellation release candidate

Cooperative requests let workflow code perform bounded, replayable cleanup.
Use a Server that advertises protocol 1.20 and the required capabilities, set
the Client's `workerProtocolVersion` to `'1.20'`, and construct the Worker with
`enableCooperativeCancellation: true`. Enable `enablePreparedLocalActivities`
for durable local callback admission, stop receipts and explicit local policies.
Cancellation scopes turn on by themselves when the Server advertises
`cancellation_scopes` version 1 (Native 3.58.0 and later): `WorkflowContext::cancellationScope()` groups
activities, timers and child workflows, and `CancellationScope::cancel()`
cancels them while the workflow keeps running. On Native 3.63.0 and later,
condition waits join scopes too, and on Native 3.67.0 and later activities with
the `Abandon` policy do. See
[cancel part of a workflow with a scope](docs/portal/build/workflows-activities.md#cancel-part-of-a-workflow-with-a-scope).

This opt-in requires Unix CLI with `pcntl` and `posix`. Activity callbacks run
in supervised child processes so cancellation can stop blocking code without
application heartbeats. Open handler-owned connections in the callback process
and return results explicitly. Changes to captured process memory do not update
the owning worker.

Use `requestCancellation()` for cooperative cleanup. Existing `cancel()` closes
the run immediately. See the [cancellation guide](docs/cooperative-cancellation-design.md)
for operation policies, immutable context, shielding and recovery.

## Development

```bash
composer install
composer test
composer analyse
composer benchmark-avro-value
```

See [CONTRIBUTING.md](CONTRIBUTING.md) for contribution and validation details.

## License

MIT

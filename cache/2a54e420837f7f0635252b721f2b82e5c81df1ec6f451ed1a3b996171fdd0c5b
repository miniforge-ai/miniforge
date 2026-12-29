# Durable Workflow PHP SDK

<p align="center">
  <a href="https://github.com/durable-workflow/sdk-php/actions/workflows/ci.yml?query=branch%3Amain"><img src="https://github.com/durable-workflow/sdk-php/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI status"></a>
  <a href="https://sonarcloud.io/summary/new_code?id=durable-workflow_sdk-php"><img src="https://sonarcloud.io/api/project_badges/measure?project=durable-workflow_sdk-php&amp;metric=alert_status" alt="Quality Gate"></a>
  <a href="https://packagist.org/packages/durable-workflow/sdk"><img src="https://img.shields.io/packagist/v/durable-workflow/sdk.svg" alt="Packagist version"></a>
  <a href="https://packagist.org/packages/durable-workflow/sdk"><img src="https://img.shields.io/packagist/php-v/durable-workflow/sdk.svg" alt="Supported PHP versions"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/durable-workflow/sdk-php" alt="MIT license"></a>
</p>

Write long-running processes as ordinary PHP: a crash, a deploy or a wait of several weeks doesn't lose them,
because the self-hosted [Durable Workflow Server](https://github.com/durable-workflow/server) records every step.
Works in plain PHP, [Laravel](https://php.durable-workflow.com/frameworks/laravel/) and
[Symfony](https://php.durable-workflow.com/frameworks/symfony/).

## Quickstart

You need Docker, Composer and PHP 8.1 or newer.

**1. Start a local Server.** Its token is `dev-token`:

```bash
docker rm -f durable-workflow-server >/dev/null 2>&1 || true
docker run -d --pull always --name durable-workflow-server \
  -p 127.0.0.1:8080:8080 \
  -v durable-workflow-quickstart:/app/database \
  -e DW_AUTH_TOKEN=dev-token \
  -e DW_WATERLINE_ENABLED=true \
  durableworkflow/server:3 &&
until curl -sf http://localhost:8080/api/ready >/dev/null; do sleep 1; done &&
echo "The Server is ready."
```

**2. Install the SDK** in a new directory:

```bash
composer require durable-workflow/sdk
```

**3. Save a workflow and its worker** as `worker.php`:

```php
<?php

require 'vendor/autoload.php';

use DurableWorkflow\Attribute\Activity;
use DurableWorkflow\Attribute\Workflow;
use DurableWorkflow\Client;
use DurableWorkflow\Worker;
use DurableWorkflow\Worker\ActivityContext;
use DurableWorkflow\Worker\WorkflowContext;

final class Greeter
{
    #[Workflow('greeter')]
    public function run(WorkflowContext $context, string $name): string
    {
        return $context->activity('greet', [$name], [
            'start_to_close_timeout' => 10, // seconds for one attempt
            'retry_policy' => ['max_attempts' => 3],
        ]);
    }

    #[Activity('greet')]
    public function greet(ActivityContext $context, string $name): string
    {
        return "Hello, {$name}!";
    }
}

$client = new Client('http://localhost:8080', token: 'dev-token');

Worker::create($client, 'greetings')->register(Greeter::class)->run();
```

**4. Save a client** as `client.php`:

```php
<?php

require 'vendor/autoload.php';

use DurableWorkflow\Client;

$client = new Client('http://localhost:8080', token: 'dev-token');

$handle = $client->startWorkflow('greeter', 'greeting-'.uniqid(), 'greetings', ['PHP']);

echo $handle->result(), "\n";
```

**5. Start the worker**, and run the client in a second terminal:

```bash
php worker.php
```

```bash
php client.php
```

It prints `Hello, PHP!`. See the run and its history at `http://localhost:8080/waterline/`, with the token `dev-token`.

## Next steps

- [Your first workflow](https://php.durable-workflow.com/getting-started/first-workflow/) explains each part and shows what happens when the worker stops in the middle
- [Workflows and activities](https://php.durable-workflow.com/build/workflows-activities/): timers, signals, child workflows, parallel steps, cancellation
- [Testing](https://php.durable-workflow.com/build/testing/), [authentication](https://php.durable-workflow.com/operate/authentication/) and [deployment](https://php.durable-workflow.com/operate/deployment/)
- [API reference](https://php.durable-workflow.com/api/) and [SDK reference](docs/sdk-reference.md)
- [Upgrade guide](https://php.durable-workflow.com/operate/upgrading/)

To change the SDK itself, see [CONTRIBUTING.md](https://github.com/durable-workflow/sdk-php/blob/main/CONTRIBUTING.md).

## License

MIT

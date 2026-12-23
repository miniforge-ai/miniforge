# Durable Workflow Server

[![Tests](https://github.com/durable-workflow/server/actions/workflows/native-source.yml/badge.svg?branch=main)](https://github.com/durable-workflow/server/actions/workflows/native-source.yml)
[![Release](https://img.shields.io/github/v/release/durable-workflow/server)](https://github.com/durable-workflow/server/releases/latest)
[![License](https://img.shields.io/github/license/durable-workflow/server)](LICENSE)

Write a process with many steps as ordinary code. The Server records each
finished step, so after a crash, a deploy or a three-day wait the work carries
on where it stopped.

It is one process and a database. Your code runs in your own workers, written in
Go, PHP, Python, Rust or TypeScript, and they talk to the Server over plain HTTP.

## Try it

Start the Server. You need Docker:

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

Save this as `order.py`. It charges for an order, waits 30 seconds and ships it:

```python
import asyncio
import sys

from durable_workflow import Client, Worker, activity, workflow


@activity.defn(name="charge")
def charge(order):
    print(f"Charging for order {order}")


@activity.defn(name="ship")
def ship(order):
    print(f"Shipping order {order}")


@workflow.defn(name="order")
class Order:
    def run(self, ctx, order):
        yield ctx.schedule_activity("charge", [order])
        yield ctx.sleep(30)
        yield ctx.schedule_activity("ship", [order])


async def main():
    async with Client("http://localhost:8080", token="dev-token") as client:
        if len(sys.argv) > 1:
            order = sys.argv[1]
            await client.start_workflow(
                workflow_type="order", task_queue="orders", workflow_id=f"order-{order}", input=[order]
            )
        else:
            await Worker(client, task_queue="orders", workflows=[Order], activities=[charge, ship]).run()


if __name__ == "__main__":
    asyncio.run(main())
```

Start the worker, and leave it running:

```bash
python3 -m venv .venv && . .venv/bin/activate
pip install durable-workflow
python order.py
```

Place an order in a second terminal:

```bash
. .venv/bin/activate
python order.py 1001
```

The worker prints `Charging for order 1001`. **Now stop it with Ctrl+C**, and
start it again. It ships the order when the 30 seconds are over, and it doesn't
charge a second time.

You can watch the order at <http://localhost:8080/waterline/>. Sign in with
`dev-token`.

To remove the Server and its data:
`docker rm -f durable-workflow-server && docker volume rm durable-workflow-quickstart`.

## Build with it

The [quickstart](https://durable-workflow.com/docs/quickstart/) has a first
workflow in every language, and
[your second workflow](https://durable-workflow.com/docs/second-workflow/) adds
retries, an approval and a change to running code.

| Language | Guide | Package |
| --- | --- | --- |
| Go | [go.durable-workflow.com](https://go.durable-workflow.com/) | [`go.durable-workflow.com/sdk`](https://pkg.go.dev/go.durable-workflow.com/sdk) |
| PHP | [php.durable-workflow.com](https://php.durable-workflow.com/) | [`durable-workflow/sdk`](https://packagist.org/packages/durable-workflow/sdk) |
| Python | [python.durable-workflow.com](https://python.durable-workflow.com/) | [`durable-workflow`](https://pypi.org/project/durable-workflow/) |
| Rust | [rust.durable-workflow.com](https://rust.durable-workflow.com/) | [`durable-workflow`](https://crates.io/crates/durable-workflow) |
| TypeScript | [typescript.durable-workflow.com](https://typescript.durable-workflow.com/) | [`@durable-workflow/sdk`](https://www.npmjs.com/package/@durable-workflow/sdk) |

For another language, write a worker against the
[HTTP worker protocol](resources/platform-protocol-specs/worker-protocol-api.openapi.yaml).
The [Sample App](https://github.com/durable-workflow/sample-app) has the same
order application on seven stacks, and [`dw`](https://github.com/durable-workflow/cli)
is the command line for the Server.

## Run it for real

| Where | Guide |
| --- | --- |
| One machine, with MySQL | [Compose](docs/server-reference.md#official-image--compose) |
| Kubernetes | [Helm chart](k8s/helm/durable-workflow/README.md) |
| Render or DigitalOcean | [Templates](docs/deploy-templates.md) |
| Several nodes | [Small cluster](docs/small-cluster-validation.md) |

The database is SQLite, MySQL, MariaDB or PostgreSQL. Before others use your
Server, set a strong `DW_AUTH_TOKEN`, put HTTPS in front of it and pin the image
to a version. The [server reference](docs/server-reference.md) has every setting,
the HTTP API, authentication, backups and upgrades.

## Help

Ask on [Discord](https://discord.gg/xu5aDDpqVy) or open an
[issue](https://github.com/durable-workflow/server/issues). To work on the Server
itself, start with [CONTRIBUTING.md](CONTRIBUTING.md).

[MIT License](LICENSE)

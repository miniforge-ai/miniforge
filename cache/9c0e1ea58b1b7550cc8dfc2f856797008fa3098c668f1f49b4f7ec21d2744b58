"""pytest plugin, loaded through the ``pytest11`` entry point when the package is installed.

- ``--zerosecurity-cli`` (or the ``zerosecurity_cli`` ini option) sets the command that starts the CLI.
- The ``zerosecurity_client`` fixture gives a configured :class:`zerosecurity.Client`.
- The ``zerosecurity`` marker tags eval tests, so ``pytest -m zerosecurity`` runs only them.
- Use :func:`zerosecurity.assert_eval` in tests; its failures list each failed or inconclusive check with the reason.
"""

from __future__ import annotations

import pytest

import zerosecurity

from .client import Client


def pytest_addoption(parser: pytest.Parser) -> None:
    group = parser.getgroup("zerosecurity", "0security evals")
    group.addoption(
        "--zerosecurity-cli",
        dest="zerosecurity_cli",
        default=None,
        help="Command that starts the 0security CLI, such as 'node dist/0.js' (default: ZEROSECURITY_CLI, then PATH).",
    )
    parser.addini("zerosecurity_cli", "Command that starts the 0security CLI.", default="")


def _cli_option(config: pytest.Config) -> str | None:
    value = config.getoption("zerosecurity_cli", default=None) or config.getini("zerosecurity_cli")
    return str(value) if value else None


def pytest_configure(config: pytest.Config) -> None:
    config.addinivalue_line("markers", "zerosecurity: an eval test that runs the 0security CLI")
    cli = _cli_option(config)
    if cli:
        zerosecurity.configure(cli)


@pytest.fixture
def zerosecurity_client(pytestconfig: pytest.Config) -> Client:
    """A client for the CLI named by ``--zerosecurity-cli``, the ini option or the defaults."""
    cli = _cli_option(pytestconfig)
    return Client(cli) if cli else zerosecurity.default_client()

"""Submit and inspect a fictional job using only the Miniforge v1 HTTP API."""

from __future__ import annotations

import argparse
import hashlib
import hmac
import http.client
import json
import os
import re
import stat
import sys
import time
from dataclasses import dataclass
from dataclasses import field
from pathlib import Path
from urllib.parse import urlsplit
from uuid import UUID

SCHEME = "miniforge-request-v1"
JSON_MEDIA_TYPE = "application/json"
JOBS_PATH = "/v1/jobs"
LOOPBACK_HOSTS = {"localhost", "127.0.0.1", "::1"}
HTTP_TIMEOUT_SECONDS = 10
RESPONSE_LIMIT_BYTES = 1024 * 1024


@dataclass(frozen=True)
class SigningIdentity:
    caller: str
    principal: UUID
    key: bytes = field(repr=False)


@dataclass(frozen=True)
class Origin:
    host: str
    port: int
    secure: bool


def _header_field(value: str | None) -> str:
    return "-" if value is None else f"={value}"


def sign_headers(
    identity: SigningIdentity,
    method: str,
    target: str,
    body: bytes,
    timestamp: int,
    idempotency_key: str | None,
) -> dict[str, str]:
    """Sign the exact request body and target sent to the service."""
    if not re.fullmatch(r"[!-~]+", identity.caller):
        raise ValueError("The caller ID must contain visible ASCII characters.")
    if idempotency_key is not None and not re.fullmatch(r"[!-~]+", idempotency_key):
        raise ValueError("The idempotency key must contain visible ASCII characters.")
    content_type = JSON_MEDIA_TYPE if method == "POST" else None
    principal = str(identity.principal)
    canonical = "\n".join(
        (
            SCHEME,
            method,
            target,
            str(timestamp),
            identity.caller,
            principal,
            _header_field(idempotency_key),
            _header_field(content_type),
            hashlib.sha256(body).hexdigest(),
        )
    )
    headers = {
        "X-Miniforge-Caller": identity.caller,
        "X-Miniforge-Principal": principal,
        "X-Miniforge-Timestamp": str(timestamp),
        "X-Miniforge-Signature": hmac.digest(identity.key, canonical.encode("utf-8"), "sha256").hex(),
    }
    if idempotency_key is not None:
        headers["Idempotency-Key"] = idempotency_key
    if content_type is not None:
        headers["Content-Type"] = content_type
    return headers


def parse_origin(value: str) -> Origin:
    """Use HTTPS for a deployed service and allow HTTP on loopback only."""
    found = urlsplit(value)
    if (
        not found.hostname
        or found.path not in ("", "/")
        or found.query
        or found.fragment
        or found.username is not None
        or found.password is not None
    ):
        raise ValueError("Supply the service origin without credentials, path, query, or fragment.")
    if found.scheme == "https":
        return Origin(found.hostname, 443 if found.port is None else found.port, True)
    if found.scheme == "http" and found.hostname in LOOPBACK_HOSTS:
        return Origin(found.hostname, 80 if found.port is None else found.port, False)
    raise ValueError("Use HTTPS for a service outside loopback.")


def _read_key(path: Path) -> bytes:
    with path.open("rb") as source:
        if stat.S_IMODE(os.fstat(source.fileno()).st_mode) & 0o077:
            raise ValueError("The signing key file must be owner-only.")
        encoded = source.read(66)
    if not re.fullmatch(rb"[0-9a-f]{64}\n?", encoded):
        raise ValueError("The signing key file must contain 64 lowercase hex digits.")
    return bytes.fromhex(encoded[:64].decode("ascii"))


def _exchange(
    origin: Origin,
    identity: SigningIdentity,
    method: str,
    path: str,
    body: bytes = b"",
    idempotency_key: str | None = None,
) -> object:
    connection_class = http.client.HTTPSConnection if origin.secure else http.client.HTTPConnection
    connection = connection_class(origin.host, origin.port, timeout=HTTP_TIMEOUT_SECONDS)
    try:
        headers = sign_headers(identity, method, path, body, int(time.time()), idempotency_key)
        connection.request(method, path, body if method == "POST" else None, headers)
        response = connection.getresponse()
        if response.status not in (200, 201):
            raise ValueError(f"Job service returned HTTP {response.status}.")
        content = response.read(RESPONSE_LIMIT_BYTES + 1)
        if len(content) > RESPONSE_LIMIT_BYTES:
            raise ValueError("Job service reply exceeds the example client's receive limit.")
        return json.loads(content)
    finally:
        connection.close()


def submit_and_inspect(
    origin: Origin, identity: SigningIdentity, request_body: bytes, idempotency_key: str
) -> object:
    """POST a raw v1 submit document and GET the returned run using the same identity."""
    submitted = _exchange(origin, identity, "POST", JOBS_PATH, request_body, idempotency_key)
    if not isinstance(submitted, dict) or not isinstance(submitted.get("run_id"), str):
        raise TypeError("The submit response did not contain a run ID.")
    run_id = UUID(submitted["run_id"])
    return _exchange(origin, identity, "GET", f"{JOBS_PATH}/{run_id}")


def main() -> int:
    """Run the reference flow and print the inspected job JSON."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--origin", required=True, type=parse_origin)
    parser.add_argument("--caller", required=True)
    parser.add_argument("--principal", required=True, type=UUID)
    parser.add_argument("--key-file", required=True, type=Path)
    parser.add_argument("--request", required=True, type=Path)
    parser.add_argument("--idempotency-key", required=True)
    options = parser.parse_args()
    try:
        identity = SigningIdentity(options.caller, options.principal, _read_key(options.key_file))
        job = submit_and_inspect(
            options.origin, identity, options.request.read_bytes(), options.idempotency_key
        )
        sys.stdout.write(json.dumps(job, indent=2) + "\n")
        return 0
    except (OSError, TypeError, ValueError, http.client.HTTPException) as error:
        sys.stderr.write(str(error) + "\n")
        return 1


if __name__ == "__main__":
    raise SystemExit(main())

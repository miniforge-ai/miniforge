from __future__ import annotations

from unittest.mock import patch
from uuid import UUID

import pytest

from job_client import SigningIdentity
from job_client import parse_origin
from job_client import sign_headers
from job_client import submit_and_inspect

RUN_ID = UUID("00000000-0000-0000-0000-000000000002")
IDENTITY = SigningIdentity(
    "fictional-app", UUID("00000000-0000-0000-0000-000000000001"), bytes.fromhex("ab" * 32)
)
REQUEST = b'{"api_version":"1.0","workflow":{"id":"fictional-greeting","version":"1.0.0"},"inputs":{}}'
TIMESTAMP = 1765454400


def test_submit_and_inspect_speak_http_only() -> None:
    with patch("http.client.HTTPConnection") as connection_class, patch(
        "time.time", return_value=TIMESTAMP
    ):
        connection = connection_class.return_value
        response = connection.getresponse.return_value
        response.status = 200
        response.read.side_effect = [
            b'{"run_id":"00000000-0000-0000-0000-000000000002"}',
            b'{"run_id":"00000000-0000-0000-0000-000000000002","revision":0}',
        ]

        job = submit_and_inspect(parse_origin("http://127.0.0.1:8787"), IDENTITY, REQUEST, "stable")

        assert job == {"run_id": str(RUN_ID), "revision": 0}
        submit, inspect = (call.args for call in connection.request.call_args_list)
        assert submit[:3] == ("POST", "/v1/jobs", REQUEST)
        assert submit[3]["Idempotency-Key"] == "stable"
        assert inspect[:3] == ("GET", f"/v1/jobs/{RUN_ID}", None)
        assert "Idempotency-Key" not in inspect[3]
        assert submit[3]["X-Miniforge-Signature"] != inspect[3]["X-Miniforge-Signature"]


def test_signature_matches_reference_vector() -> None:
    headers = sign_headers(IDENTITY, "GET", f"/v1/jobs/{RUN_ID}", b"", TIMESTAMP, None)
    assert headers["X-Miniforge-Signature"] == "92243dd3faf4b51afc0bda5483a7da6bf69ac8c2eff07584fd06fc098cffb51c"


@pytest.mark.parametrize(("scheme", "port", "secure"), [("http", 80, False), ("https", 443, True)])
def test_ipv6_origin_has_explicit_default_port(scheme: str, port: int, secure: bool) -> None:
    origin = parse_origin(f"{scheme}://[::1]")
    assert (origin.host, origin.port, origin.secure) == ("::1", port, secure)


@pytest.mark.parametrize(
    "url",
    ["http://example.test", "https://user@example.test", "https://example.test/path", "file:///tmp/p"],
)
def test_reject_unusable_origin(url: str) -> None:
    with pytest.raises(ValueError):
        parse_origin(url)

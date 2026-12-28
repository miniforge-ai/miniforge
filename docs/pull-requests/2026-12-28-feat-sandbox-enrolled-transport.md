<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Bind local requests to enrollment and bound replies

## Overview

Carry the authenticated operator and tenant into local route dispatch. Apply the response limit before delivery.

## Motivation

Operation routes need the enrolled caller and tenant to check access. Event pages also need the transport budget to
select a safe page size.

## Changes in Detail

The class 2 request reader obtains identity from the current enrollment. The class 1 router checks all three identity
fields before dispatch.
Pass the response limit to event readers and check the encoded size of every reply.
The route supplies the authorized expiry notice. Render it only when the entire projection matches the requested
operation and a valid retention boundary.

## Testing Plan

Exercise signed local requests, tenant and caller substitution, credential rotation, malformed expiry notices and
oversized responses.
Check that an invalid response limit prevents dispatch. Run the socket and deadline tests with enrolled commands.

## Deployment Plan

Update local route adapters with the transport. Supply a positive response limit on the connection.
Use the authorized projection for expired event streams. Keep the same public JSON fields.
On rollback, restore the reader, router and route adapters together.

## Related Issues/PRs

- [Local operations](https://github.com/miniforge-ai/miniforge/pull/3563)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Verify enrollment at dispatch.
- [x] Refuse malformed or oversized responses.

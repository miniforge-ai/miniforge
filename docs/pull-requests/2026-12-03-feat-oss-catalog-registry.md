# Durable catalog identity and review memory

## Scope

Pure registry functions preserve stable mechanism keys and identity aliases.
They retain product assessments with snapshot provenance.
Adoption and table choices stay attached to their mechanism across source revisions.

## Dependencies

Base branch: `feat/oss-catalog-assessment`. Depends on #2573 and #2572.
The publication layer consumes these functions.

## Validation

Exercise identity changes, cross-repository mismatch rejection, duplicate identity
protection, durable choices, and retained product judgments outside the active queue.

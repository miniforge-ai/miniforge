<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(llm): validate backends.edn against a schema as it loads

## Overview

`llm/backends.edn` now has a Malli schema, checked when the file loads. A file the schema refuses fails the load
with an `:anomalies/incorrect` anomaly. The anomaly names the path of the refused value, such as
`[:claude :gateway :upstream]`, in its message and under `:backends/path`. The schema closes each backend's
`:gateway` map (N11-delta-2 §5.8.1), so a misspelled or unknown gateway field fails the load. A backend's other
fields stay open.

## Motivation

Rule 007 (config-as-data) requires a schema for every EDN config file, validated at load, with an error that
names the offending key. backends.edn had none. #3311 added the `:gateway` map, which the model gateway reads. A
wrong value there would otherwise show up only when a governed launch builds the gateway, or as a request the
gateway refuses.

## Changes in Detail

1. `llm-client/backend-schema`, new:
   1. `EnvName` and `HeaderName`: a variable name in upper case, and a header name in lower case, as the gateway's
      server reports it. A header name is any HTTP token (RFC 9110 §5.6.2) with no upper-case letter, so
      `x_api_key` and `x.api.key` pass. `AuthScheme`, the client header's scheme such as `Bearer`, is an HTTP
      token in any case (RFC 9110 §11.1), so a scheme with a space, a line break or nothing is refused.
   2. `EventName`: an event name with no CR or LF. The gateway writes it as one line of the event that ends a
      cut stream (§5.8.7 item 4). A line end in it would add frames.
   3. `Route`: a closed map of `:method`, `:path` and an optional `:local {:status 204}`. Every HEAD route must
      be `:local`, which `test-every-head-route-is-local-and-every-local-answer-is-a-204` already required of the
      data. The path is `/`-led segments of the URI path characters of RFC 3986 §3.3, each `%` starting a
      two-digit hex escape. So it holds no space, control or non-ASCII character, and no `?` or `#`. The gateway
      matches a route against the request path only (§5.8.5), so such a route could never match.
   4. `Gateway`: the closed `:gateway` map with every §5.8.1 field required except `:drain-ms`, which is
      optional and a positive integer.
      1. `:upstream` parses as a URL with a host and an optional port from 1 to 65535. Its scheme is `https`
         in lower case only, so `HTTPS://` is refused. It has no user info, path, query or fragment. The relay
         appends each request's path and query to it. A string that does not parse is refused, and the check
         returns false for it rather than throwing.
      2. `:auth-headers` holds the client header's name and the credential header. The gateway removes only the
         listed headers before it forwards a request, so an unlisted client header would carry the capsule's
         token upstream. The refusal's path is `[... :gateway :auth-headers]`.
      3. `:stream-interrupted`'s `:data` is a map whose `:error`, when present, is a map or nil. The gateway puts
         its message at `[:data :error :message]` with `assoc-in`, which throws for any other value.
   5. `invalid-path`: the path of the first refused value in the whole file, or nil. The file is a map of backend
      keywords to backend maps, each with an optional `Gateway`.
2. `llm-client/settings`: `load-backend-data` validates the data it reads and throws the anomaly with the path.
   It already threw an `:anomalies/not-found` anomaly for a missing file. Both run when the namespace loads, so a
   bad file fails at startup and never mid-run.
3. The message `:backends.system/invalid` in the llm catalog.

`:drain-ms` is in the schema, but this PR does not set it in backends.edn. #3376, the gateway drain PR, adds
`:drain-ms 5000` to the `:claude` backend's `:gateway` map and falls back to its own default when the field is
absent. The two PRs work in either merge order: the field is optional here, and a file that carries it loads.

## Testing Plan

1. JVM tests:
   1. The shipped backends.edn is valid.
   2. Each refused value is named by its path:
      1. a missing field, an unknown field and an upper-case header name;
      2. a provider selector that is not a variable name, and a backend key that is not a keyword;
      3. an upstream that is `http://` or `HTTPS://`, has no host, or has a port that is not a number or is
         past 65535;
      4. an upstream with user info, a path, a query or a fragment, and one that does not parse;
      5. `:auth-headers` without the client header or without the credential header;
      6. a route path with a query, a fragment, a control character, a non-ASCII letter or a bad escape, or not
         led by a slash, a HEAD route that is not local, and a local answer other than 204;
      7. an event name with a CR or an LF, and an `:error` that is a string;
      8. a `:drain-ms` of zero;
      9. a scheme with a space, a trailing space or a line break, and an empty scheme.
   3. Each accepted value passes: an upstream with a port, `:data` with no `:error` or a nil one,
      `:drain-ms 5000`, a lower-case scheme, a route path with escapes and sub-delimiters, and the root path.
   4. The upstream check returns false, and does not throw, for an upstream that does not parse.
   5. A header name passes when it is a lower-case HTTP token, `_`, `.` and the other token characters
      included, and is refused with an upper-case letter, a space, a `:` or `/`, a line feed, or no
      characters. A credential header `x_api_key` that `:auth-headers` names passes.
   6. Loading a file with an `http://` upstream throws `:anomalies/incorrect`. The anomaly holds
      `[:claude :gateway :upstream]` under `:backends/path` and in its message. Loading a file whose `:gateway`
      map carries `:drain-ms 5000` returns it. The tests redefine `io/resource` for `llm/backends.edn` only. The
      llm message catalog, a delay that loads through `io/resource`, then loads its own file whichever test
      forces it first.
   7. The existing gateway declaration tests and the llm interface tests pass.
2. Mutants, each failing the tests:
   1. no check at load, an open `:gateway` map, no HEAD check, and an upstream check that allows `http://`;
   2. each upstream URL check removed in turn, and a scheme compared without case;
   3. no catch for a string that does not parse, and the upstream regex this PR first had;
   4. an event name of any string, `:data` of any map, and an `:error` that may not be nil;
   5. the route path regex this PR first had;
   6. no `:auth-headers` check, a check of one header only, and the refusal without its own path;
   7. no `:drain-ms` field, a `:drain-ms` of any integer, and a required `:drain-ms`;
   8. the header name regex this PR first had, one that allows upper case, and one that allows any line;
   9. the scheme check this PR first had (any string that is not blank), and the route path regex of
      `3560f4385b`, which allowed control and non-ASCII characters.

## Deployment Plan

No change for a valid file. An installation with an edited backends.edn that the schema refuses now fails at
startup and names the value.

## Related Issues/PRs

1. #3311: the `:claude` backend's `:gateway` map, which this schema covers.
2. #3376, the gateway drain PR, which sets `:drain-ms` in backends.edn.
3. #3330, the gateway's server, whose `interrupted-event` writes the event name and puts the message at
   `[:data :error :message]`.
4. N11-delta-2 §5.8.1: the declaration's fields.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Messages through the catalog
- [ ] Every Copilot finding fixed or answered

;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway
  "The model gateway's part of a governed acquisition (N11-delta-2 §5.8),
   as data: the credential the gateway serves and its upstream, the run's
   token, the capsule's env, and the sidecar's configuration, argv and
   secret delivery. `gateway-sidecar` runs what this returns.

   A resolved gateway holds the credential's value only as a function of no
   arguments, so a result or record that is printed shows no part of it.
   No function here logs or returns the token except `capsule-env` and
   `secret-bytes`, whose results go only to the capsule's env file and the
   sidecar's stdin."
  (:require
   [ai.miniforge.dag-executor.execution-plan :as execution-plan]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container
    :refer [attempt-label build-resource-args build-security-args]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.env :refer [normalize-env]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :refer [default-release-timeout-ms]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.model-gateway.interface :as model-gateway]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io PushbackReader StringReader)
   (java.net URI)
   (java.security SecureRandom)
   (java.util Base64)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} port
  "The one port the gateway listens on (§5.8.2)."
  8790)

(def ^{:stratum 0} max-body
  "The largest request or buffered response body, in bytes (§5.8.5, §5.8.7)."
  (* 32 1024 1024))

(def ^{:stratum 0} default-secret-wait-ms
  "How long the gateway waits for its secret before it exits, when the
   declaration gives no `:secret-wait-ms`. The active value is the
   backend's `:secret-wait-ms` in backends.edn (§5.8.1)."
  30000)

(def ^{:stratum 0} default-build-timeout-ms
  "The fallback for the longest the gateway image build may run, when the
   declaration gives no `:build-timeout-ms`. The active value is the
   backend's `:build-timeout-ms` in backends.edn (§5.8.1). A first build
   pulls the JDK base image and downloads babashka. One image serves every
   backend, so a build already running keeps the ceiling it started with."
  (* 15 60 1000))

(def ^{:stratum 0} mount-path
  "Where the sidecar sees the host directory holding the program (`src/`)
   and its configuration, read-only."
  "/opt/miniforge-gateway")

(def ^{:stratum 0} secret-dir
  "The sidecar's owner-only tmpfs, which holds the secret until the gateway
   reads and deletes it (§5.8.4)."
  "/run/miniforge-gateway")

(def ^{:stratum 0} config-name
  "The configuration file's name in the mounted directory."
  "config.edn")

(def ^{:stratum 0} main-ns
  "The gateway program's entry namespace."
  "ai.miniforge.model-gateway.main")

(def ^{:stratum 0} credential-charset
  "The characters a served value may hold (§5.4, EG.26)."
  #"[A-Za-z0-9._~-]+")

(def ^{:stratum 0} min-value-bytes
  "The shortest value a gateway serves (§5.8.1). The gateway's redactor
   refuses a shorter one, so the acquisition refuses it first, before
   anything is created."
  16)

(def ^{:stratum 0} max-event
  "The largest server-sent event the gateway holds before it ends the
   stream (§5.8.7)."
  (* 1024 1024))

(def ^{:stratum 0} default-drain-ms
  "How long a stopped gateway waits for requests in flight when the
   declaration gives no `:drain-ms`. The active value is the backend's
   `:drain-ms` in backends.edn (§5.8.1). The gateway program has no value
   of its own: `gateway-config` gives it this one."
  5000)

(defn ^{:stratum 0} stop-grace-s
  "The `stop` grace, in whole seconds, for a gateway that drains for up to
   `drain-ms`: a second longer than the drain, rounded up, for the
   server's stop and the drained line's write, so the gateway's own wait
   ends before the runtime kills it (§5.8.9)."
  [drain-ms]
  (inc (quot (+ drain-ms 999) 1000)))

(defn ^{:stratum 0} sidecar-name-for
  "The gateway sidecar of the capsule named `container-name`, so release can
   name it from the environment id."
  [container-name]
  (str container-name "-gateway"))

(defn ^{:stratum 0} new-token
  "A run's gateway token: 32 bytes from a CSPRNG as unpadded base64url, 43
   characters (§5.8.3)."
  []
  (let [bytes (byte-array 32)]
    (.nextBytes (SecureRandom.) bytes)
    (.encodeToString (.withoutPadding (Base64/getUrlEncoder)) bytes)))

(defn- ^{:stratum 0} launch-value
  "The value of `n` for this launch, nil when blank: the launch env's when
   a trusted plan carries it, else the miniforge process env's
   (`process-env`, §5.8.3 item 7)."
  [env-config process-env n]
  (let [level  (get execution-plan/trust-levels (:trust-level env-config) :untrusted)
        launch (when (#{:trusted :privileged} level)
                 (get (normalize-env (get env-config :env {})) n))
        v      (if (str/blank? launch) (get process-env n) launch)]
    (when-not (str/blank? v) v)))

(defn- ^{:stratum 0} refused
  "An acquisition refusal naming the backend and a variable, never a value."
  [code message-key params]
  (result/err code (messages/t message-key params) params))

(defn ^{:stratum 0} secret-bytes
  "What the delivery writes to the sidecar's stdin: the token and the value,
   printed as readable EDN whatever the caller's printer bindings are, so a
   REPL's `*print-level*` or `*print-length*` cannot truncate the secret."
  [{:keys [value]} token]
  (.getBytes (binding [*print-length* nil *print-level* nil *print-dup* false *print-readably* true
                       *print-meta* false *print-namespace-maps* false]
               (pr-str {:token token :value (value)}))
             "UTF-8"))

(defn- ^{:stratum 0} https-url?
  "True when `s` parses as a URI whose scheme is https, in any case, that
   names a host, has no userinfo, gives no port or one from 1 to 65535,
   and has no query or fragment, empty ones included: the relay appends
   each request's path and query to it (§5.8.1, §5.8.5). With a host the
   authority is server-based, so `URI` gives its userinfo, empty for
   `https://@host`, and nil for none. `URI` parses any digits as the port,
   and gives -1 for none."
  [s]
  (try+
    (let [u    (URI. (str s))
          port (.getPort u)]
      (boolean (and (some-> (.getScheme u) (.equalsIgnoreCase "https"))
                    (not (str/blank? (.getHost u)))
                    (nil? (.getRawUserInfo u))
                    (or (= -1 port) (<= 1 port 65535))
                    (nil? (.getRawQuery u))
                    (nil? (.getRawFragment u)))))
    (catch Exception _ false)))

(defn ^{:stratum 0} ready?
  "True when the sidecar's stdout `out` holds the gateway's ready line."
  [out]
  (str/includes? (str out) ":model-gateway/ready true"))

(defn- ^{:stratum 0} log-entry
  "One stdout line of the gateway as a map, or nil. The lines are the
   gateway's own `prn` output, one map each, but a line the runtime or bb
   adds may not read as EDN, so a line that does not read as exactly one
   form is skipped rather than failing release. A line of two forms is not
   read as its first: a drained line with a request line after it would
   then end the output. A skipped request line leaves the drained line's
   count above the lines read, which `evidence` reports as
   `:count-mismatch`."
  [line]
  (try+
    (let [r   (PushbackReader. (StringReader. line))
          eof (Object.)
          v   (edn/read {:eof eof} r)]
      (when (and (map? v) (identical? eof (edn/read {:eof eof} r))) v))
    (catch Exception _ nil)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} secret-file
  "The file the delivery renames the secret into, which the gateway awaits."
  (str secret-dir "/secret.edn"))

(defn ^{:stratum 1} capsule-env
  "The env §5.8.3 item 4 gives the capsule: the gateway's URL and the token."
  [{:keys [declaration]} sidecar token]
  {(:base-url-env declaration) (str "http://" sidecar ":" port)
   (:token-env declaration)    token})

(defn ^{:stratum 1} sidecar-run-args
  "`run` argv for the sidecar named `sidecar` from the local gateway image
   `image` (its id: the run never pulls, so a registry image of the same
   name cannot replace the one built here): on `networks` only, labeled
   with `attempt`, hardened as a capsule is, with an owner-only tmpfs for
   the secret and `host-dir` (the program and its configuration) mounted
   read-only. Nothing else is writable: the registry's `:no-runtime-tmpfs`
   stops the runtime adding its own writable tmpfs mounts (§5.8.4 item 7).
   It sets no env, so the sidecar's env is its image's ENV (§5.8.4 item 4);
   the registry's `:no-host-proxy-env` keeps the runtime from adding its
   own proxy variables."
  [descriptor image sidecar networks attempt host-dir]
  (let [kind (descriptor/kind descriptor)]
    (vec (concat ["run" "-d" "--pull=never" "--name" sidecar
                  "--label" (str attempt-label "=" attempt)]
                 (mapcat (fn [n] ["--network" n]) networks)
                 (registry/flag kind :no-host-proxy-env)
                 (build-security-args descriptor nil)
                 (registry/flag kind :no-runtime-tmpfs)
                 ["--tmpfs" (str secret-dir ":" (registry/flag kind :private-tmpfs-options))
                  "-v" (str host-dir ":" mount-path ":ro")]
                 (build-resource-args descriptor {})
                 [image "bb" "-cp" (str mount-path "/src") "-m" main-ns
                  (str mount-path "/" config-name)]))))

(defn ^{:stratum 1} evidence
  "`{:evidence/model-gateway lines}`, the request lines in the stopped
   gateway's stdout `out` (§5.8.10), when the drained line ends it and its
   count equals the request lines before it. Else
   `{:evidence/model-gateway-unavailable why}`: `:not-drained` without a
   drained line last, `:count-mismatch` with the two counts otherwise.
   Only a line that carries a `:route` is a request line, so neither the
   ready line nor an earlier drained line is one. The last line is taken
   as written, before unreadable and ready lines are dropped, so a drained
   line any line follows, a blank one included, does not end the output:
   only the line end that closes the output is dropped."
  [out]
  (let [entries (mapv log-entry (str/split (str/replace (str out) #"\r?\n\z" "") #"\r?\n" -1))
        drained (peek entries)
        lines   (into [] (filter :route) (when (seq entries) (pop entries)))]
    (cond
      (not (:model-gateway/drained drained))
      {:evidence/model-gateway-unavailable {:reason :not-drained}}

      (not= (:model-gateway/requests drained) (count lines))
      {:evidence/model-gateway-unavailable {:reason   :count-mismatch
                                            :requests (:model-gateway/requests drained)
                                            :lines    (count lines)}}

      :else {:evidence/model-gateway lines})))

(defn ^{:stratum 1} resolve-gateway
  "The gateway a governed launch of `backend` gets, or the refusal
   §5.8.1 gives before anything is created. `declaration` is the backend's
   `:gateway` map in backends.edn (nil when it has none), `credential-names`
   every env var the backend reads a credential from, and `process-env`
   miniforge's own env. A declared `:drain-ms` that is not a whole number
   from 1 to `model-gateway/max-drain-ms` is refused first, as the gateway
   would refuse it at its start (§5.8.1).

   Ok data: :backend, :declaration, :credential-names, :upstream (with no
   trailing `/`, since the gateway appends the request's path),
   :build-timeout-ms (the declaration's, else `default-build-timeout-ms`),
   and :value, a function of no arguments returning the value."
  [backend declaration credential-names env-config process-env]
  (if (nil? declaration)
    (refused :egress/credential-not-substitutable :gateway/no-declaration {:backend backend})
    (let [n        (:credential-env declaration)
          v        (launch-value env-config process-env n)
          other    (first (filter #(launch-value env-config process-env %)
                                  (sort (disj (set credential-names) n))))
          override (get process-env (:base-url-env declaration))
          upstream (str/replace (if (str/blank? override) (:upstream declaration) override) #"/+$" "")
          names    {:backend backend :variable n}
          drain    (get declaration :drain-ms default-drain-ms)]
      (cond
        (not (and (pos-int? drain) (<= drain model-gateway/max-drain-ms)))
        (refused :egress/gateway-drain-invalid :gateway/drain-invalid
                 {:backend backend :drain-ms drain :max model-gateway/max-drain-ms})

        (and (nil? v) other)
        (refused :egress/credential-not-substitutable :gateway/credential-not-served
                 (assoc names :variable other :served n))

        (nil? v)
        (refused :egress/credential-not-substitutable :gateway/no-value names)

        (not (re-matches credential-charset v))
        (refused :egress/credential-charset :gateway/credential-charset names)

        ;; The charset is ASCII, so characters are bytes.
        (< (count v) min-value-bytes)
        (refused :egress/credential-too-short :gateway/credential-too-short
                 (assoc names :min min-value-bytes))

        (not (https-url? upstream))
        (refused :egress/gateway-upstream-invalid :gateway/upstream-invalid
                 (assoc names :variable (:base-url-env declaration)))

        :else
        (result/ok {:backend          backend
                    :declaration      declaration
                    :credential-names (set credential-names)
                    :upstream         upstream
                    :build-timeout-ms (get declaration :build-timeout-ms default-build-timeout-ms)
                    :value            (constantly v)})))))

(defn ^{:stratum 1} drain-ms
  "The drain time the sidecar of `resolved` gets: the declaration's
   `:drain-ms` (§5.8.1), else `default-drain-ms`."
  [resolved]
  (get-in resolved [:declaration :drain-ms] default-drain-ms))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} lifetime-ms
  "The lifetime of the sidecar of `resolved` for a capsule whose time limit
   is `time-limit-ms` (§5.8.9): that limit, plus `drain-ms`, plus the
   release's bound on a stop or remove (`default-release-timeout-ms`). A
   sum past Long/MAX_VALUE, from any of the three, is Long/MAX_VALUE,
   never a wrapped value or a throw. Nil when `time-limit-ms` is not an
   integer."
  [resolved time-limit-ms]
  (when (int? time-limit-ms)
    (long (min Long/MAX_VALUE (+' time-limit-ms (drain-ms resolved) default-release-timeout-ms)))))

(defn ^{:stratum 2} gateway-config
  "The non-secret configuration the gateway reads from its mounted file.
   Its `:drain-ms` is `drain-ms`'s, its `:lifetime-ms` the given one
   (`lifetime-ms`), and its `:secret-wait-ms` the declaration's (§5.8.1),
   else `default-secret-wait-ms`."
  [{:keys [declaration upstream] :as resolved} lifetime-ms]
  {:declaration    declaration
   :upstream       upstream
   :drain-ms       (drain-ms resolved)
   :lifetime-ms    lifetime-ms
   :port           port
   :max-body       max-body
   :max-event      max-event
   :secret-file    secret-file
   :secret-wait-ms (get declaration :secret-wait-ms default-secret-wait-ms)})

(defn ^{:stratum 2} deliver-args
  "`exec` argv that delivers the secret on stdin to `container`, the
   sidecar's full id (§5.8.4 item 2). The script writes stdin to an
   owner-only file in the tmpfs and renames it into place, so the gateway
   never reads a partial secret; the argv holds only paths."
  [container]
  ["exec" "-i" container "sh" "-c"
   (str "umask 077 && cat > " secret-dir "/secret.tmp && mv " secret-dir "/secret.tmp " secret-file)])

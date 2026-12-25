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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.descriptor
  "Runtime descriptor for the OCI-CLI executor.

   A descriptor fully specifies the local container runtime used by the
   executor. Per-kind data lives in `runtime/registry.edn`; this namespace
   owns construction and the runtime probe. The boundary schema is in
   `descriptor-schema`.

   Per N11-delta §2:
     {:runtime/kind         keyword     ; :docker | :podman | :nerdctl
      :runtime/executable   string      ; resolved CLI path
      :runtime/version      string      ; reported by `<exe> --version`
      :runtime/rootless?    boolean
      :runtime/capabilities #{keyword}}"
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor-schema :as descriptor-schema]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as runtime-process]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [clojure.string :as str])
  (:import
   [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

;; Error factories
(defn- ^{:stratum 0} format-kind-set
  "Render a set of runtime-kind keywords as a stable, human-readable string
   for embedding in error messages — `:docker, :podman` rather than the raw
   `#{:docker :podman}` printed form."
  [kinds]
  (->> kinds
       (map (fn [k] (str ":" (name k))))
       sort
       (str/join ", ")))

;; Resolvers
(defn- ^{:stratum 0} resolve-executable
  "Pick the CLI binary path for a descriptor.

   Priority:
   1. Explicit `:executable` on the config map.
   2. Legacy `:docker-path` alias (only when constructing a :docker descriptor).
   3. Registry default for the kind."
  [kind config]
  (or (:executable config)
      (when (= kind :docker) (:docker-path config))
      (registry/executable kind)))

;; Accessors
(def ^{:stratum 0} ^:private default-executable-fallback
  "Used only when callers pass a nil descriptor (legacy nil-path back-compat).
   Real descriptors always carry an explicit executable."
  "docker")

(defn ^{:stratum 0} kind
  "Return the runtime kind keyword (:docker, :podman, ...)."
  [descriptor]
  (:runtime/kind descriptor))

(defn ^{:stratum 0} capabilities
  "Return the descriptor's capability set."
  [descriptor]
  (get descriptor :runtime/capabilities #{}))

;; Probe
(def ^{:stratum 0} ^:private probe-timeout-ms 5000)

(defn ^{:stratum 0} shutdown-grace-ms
  "The wait for an exit after each signal to a killed probe, LEFT-MS
   before the run's deadline (nil: no deadline): the usual grace, cut to
   the time left, so a probe that ignores SIGTERM is killed by the
   deadline."
  [left-ms]
  (if left-ms
    (max 0 (min runtime-process/graceful-shutdown-ms left-ms))
    runtime-process/graceful-shutdown-ms))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-probe
  "Invoke `<exe> info --format <template>` and return the shell result,
   killing the probe TIMEOUT-MS after this call starts. The wait is what
   is left of that once the process and its stream readers are set up,
   so setup does not extend it, and with none left the probe is killed at
   once. After each signal it waits the grace DEADLINE-MS, the run's
   epoch-millisecond deadline or nil, leaves then (`shutdown-grace-ms`).
   Wrapped so the executor can mock this in tests."
  [exe template timeout-ms deadline-ms]
  (try
    (let [until      (+ (System/currentTimeMillis) timeout-ms)
          process    (.start (ProcessBuilder. (into-array String [exe "info" "--format" template])))
          stdout-fut (runtime-process/read-stream-future (.getInputStream process))
          stderr-fut (runtime-process/read-stream-future (.getErrorStream process))]
      (if (.waitFor process (max 0 (- until (System/currentTimeMillis))) TimeUnit/MILLISECONDS)
        {:exit (.exitValue process)
         :out  (String. ^bytes @stdout-fut "UTF-8")
         :err  (String. ^bytes @stderr-fut "UTF-8")}
        (do
          (runtime-process/destroy-process-tree!
           process (shutdown-grace-ms (some-> deadline-ms (- (System/currentTimeMillis)))))
          (future-cancel stdout-fut)
          (future-cancel stderr-fut)
          {:exit 124
           :out  ""
           :err  (messages/t :descriptor/probe-timeout {:ms timeout-ms})})))
    (catch Exception e
      {:exit 1 :err (.getMessage e) :out ""})))

(defn- ^{:stratum 1} unknown-kind-error
  "Return an ex-info anomaly for an unrecognized runtime kind."
  [kind]
  (let [known     (registry/known-kinds)
        known-str (format-kind-set known)]
    (ex-info (messages/t :descriptor/unknown-kind
                         {:kind  kind
                          :known known-str})
             {:runtime/unknown-kind kind
              :runtime/known-kinds  known})))

(defn- ^{:stratum 1} unsupported-kind-error
  "Return an ex-info anomaly for a known-but-not-yet-supported runtime kind."
  [kind]
  (let [supported     (registry/supported-kinds)
        supported-str (format-kind-set supported)]
    (ex-info (messages/t :descriptor/unsupported-kind
                         {:kind      kind
                          :supported supported-str})
             {:runtime/unsupported     kind
              :runtime/supported-kinds supported})))

(defn ^{:stratum 1} executable
  "Return the resolved CLI binary path/name for a descriptor."
  [descriptor]
  (get descriptor :runtime/executable default-executable-fallback))

(defn ^{:stratum 1} capable?
  "True when the descriptor advertises capability `cap`."
  [descriptor cap]
  (contains? (capabilities descriptor) cap))

;------------------------------------------------------------------------------ Layer 2

;; Construction
(defn ^{:stratum 2} make-descriptor
  "Build a runtime descriptor from a config map.

   Config keys (all optional):
     :runtime-kind   - one of registry's known kinds; default :docker
     :executable     - explicit CLI path; defaults to the kind's binary name
                       (resolved via PATH at invocation time)
     :docker-path    - legacy alias for :executable when :runtime-kind is
                       :docker (preserves the pre-N11-delta config shape)

   Throws ex-info with :runtime/unsupported when called with a known but
   not-yet-implemented kind (e.g. :podman in Phase 1). Throws with
   :runtime/unknown-kind for anything outside the registry."
  [config]
  (let [kind (get config :runtime-kind :docker)]
    (when-not (registry/known? kind)
      (throw (unknown-kind-error kind)))
    (when-not (registry/supported? kind)
      (throw (unsupported-kind-error kind)))
    (let [exe          (resolve-executable kind config)
          capabilities (registry/capabilities kind)
          descriptor   {:runtime/kind         kind
                        :runtime/executable   exe
                        :runtime/version      nil
                        :runtime/rootless?    false
                        :runtime/capabilities capabilities}]
      (descriptor-schema/validate-descriptor! descriptor))))

;; Probe
(defn ^{:stratum 2} runtime-info
  "Probe the runtime for availability and version.

   Returns {:available? true :runtime-version <string>} on success,
   {:available? false :reason <string>} on failure.

   Reads the `<exe> info --format` template from the registry so a future
   runtime that needs a different probe template just adds an entry.

   DEADLINE-MS, the epoch millisecond a governed run's deadline falls at,
   or nil, cuts the probe's 5 s timeout to the time left, and the wait
   for a killed probe to exit (`shutdown-grace-ms`). Once it has passed no
   probe runs and the runtime is reported unavailable (N11 §2.2)."
  ([descriptor] (runtime-info descriptor nil))
  ([descriptor deadline-ms]
   (let [left (some-> deadline-ms (- (System/currentTimeMillis)))]
     (if (and left (<= left 0))
       {:available? false
        :reason     (messages/t :descriptor/probe-deadline-passed)}
       (let [runtime-kind (kind descriptor)
             exe          (executable descriptor)
             template     (registry/flag runtime-kind :info-format-template)
             timeout-ms   (min probe-timeout-ms (or left probe-timeout-ms))
             result       (run-probe exe template timeout-ms deadline-ms)]
         (if (zero? (:exit result))
           {:available?      true
            :runtime-version (str/trim (:out result))}
           {:available? false
            :reason     (:err result)}))))))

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
(ns stratum.policy
  "Shared by the regular task and the offline parser, which has only Babashka built-ins."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource
  "Both peers load the same release and frame limits from the task classpath."
  "stratum/resources/config/stratum.edn")

(def ^{:stratum 0} socket-env
  "Only an explicit socket opts the hook and gate into isolated linting."
  "MINIFORGE_STRATUM_SOCKET")

(def ^{:stratum 0} task-file
  "The offline tasks must run without resolving the workspace dependency graph."
  "tasks/stratum/bb.edn")

(def ^{:stratum 0} tool-file
  "The pinned tool starts without the workspace's dependencies."
  "tasks/stratum/tool.edn")

(def ^{:stratum 0} tool-root
  "Babashka caches resolved dependencies by their root. One root for all
   checkouts lets them share the pinned tool's entry, so a fresh checkout
   does not start Java to resolve it again. The tool has no relative
   dependency, so the root's content does not matter."
  "/")

(def ^{:stratum 0} entry
  "The pinned tool exports its CLI through this Polylith interface."
  ["-m" "stratum-lint.interface"])

(def ^{:stratum 0} fix-flag
  "The only option allowed to change source files."
  "--fix")

(def ^{:stratum 0} tool-error
  "Exit 1 is reserved for findings. An unavailable tool must also fail a warning-only hook."
  2)

(def ^{:stratum 0} signal-base
  "POSIX shells encode a fatal signal by adding its number to this offset."
  128)

(defn- ^{:stratum 0} revision? [value]
  (and (string? value) (re-matches #"[0-9a-f]{40}" value)))

(defn ^{:stratum 0} load-policy
  "Read a classpath EDN resource or reader once. Reject missing and unknown settings by key."
  [contract source]
  (let [values (edn/read-string (slurp source))]
    (when-not (map? values) (throw (ex-info (str :stratum/invalid-policy) {})))
    (doseq [key (distinct (concat (keys contract) (keys values)))
            :let [valid? (get contract key)]
            :when (not (and valid? (valid? (get values key))))]
      (throw (ex-info (str :stratum/invalid-setting " " key) {:key key})))
    (when (> (:stratum/max-frame-bytes values) Integer/MAX_VALUE)
      (throw (ex-info (str :stratum/max-frame-bytes) {:key :stratum/max-frame-bytes})))
    values))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} command [revision socket]
  (let [dep {:git/sha revision
             :deps/root "clojure"}
        spec {:deps {'io.github.miniforge-ai/stratum-lint dep}}]
    (if (some? socket)
      ["bb" "--config" task-file "check" socket]
      (into ["bb" "--config" tool-file "--deps-root" tool-root "-Sdeps" (pr-str spec)] entry))))

(defn ^{:stratum 1} checked-result [socket {:keys [exit out] :as process}]
  ;; Babashka itself exits 1 if it cannot load the client task.
  (let [diagnostic #"(?m):[0-9]+:[0-9]+: SL[0-9]+$"]
    (if (and (some? socket) (= 1 exit) (not (re-find diagnostic out)))
      (assoc process :exit tool-error)
      process)))

(def ^{:stratum 1} schema
  "The offline task uses a closed predicate schema so validation needs no Maven access."
  {:stratum/revision revision?
   :stratum/max-frame-bytes pos-int?
   :stratum/batch-files pos-int?
   :stratum/tool-timeout-ms pos-int?
   :stratum/client-timeout-ms pos-int?
   :stratum/shutdown-ms pos-int?})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} settings
  "Loading other bb tasks must not read lint configuration."
  (delay (load-policy schema (io/resource resource))))

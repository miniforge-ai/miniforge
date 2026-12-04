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
(ns ai.miniforge.agent-environment-kubernetes.files
  "File calls inside an environment, confined to its scratch volumes. A
   path outside them is refused before any call; one whose symlinks resolve
   outside them is refused inside the container before anything is read or
   written."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.messages :as msg]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} path-escape-exit
  "Exit status of the file scripts when a path resolves outside the scratch volumes."
  3)

(def ^{:stratum 0} scratch-roots
  "Where file calls may read and write: the pod's emptyDir mount paths."
  (mapv :volume/path manifests/scratch-volumes))

(def ^{:stratum 0} unsafe-segments
  "Path segments that could leave a scratch root or hide where a path points."
  #{"" "." ".."})

(def ^{:stratum 0} control-character
  "Characters a path may not hold. Shell command substitution drops a
   trailing newline, so `/work/report\n` would resolve as `/work/report`."
  #"[\x00-\x1f\x7f]")

(defn- ^{:stratum 0} refused
  [reason path]
  (anomaly/sub-anomaly :unauthorized reason (msg/t reason) {:file/path path}))

(defn- ^{:stratum 0} failed
  "A runner anomaly, marked when kubectl did not see the call end; a
   nonzero exit as `reason`, keeping the path, exit and output."
  [type reason path result]
  (if (anomaly/anomaly? result)
    (cluster/marked-if-unseen result)
    (anomaly/sub-anomaly type reason (msg/t reason) {:file/path path :exec/exit (:kubectl/exit result)
                                                     :exec/stdout (:kubectl/out result) :exec/stderr (:kubectl/err result)})))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} scripts
  "The shell scripts file calls run, with the path as $1. Both resolve
   symlinks with `readlink -f` and exit `path-escape-exit` when the result
   leaves the scratch roots or cannot be resolved. A resolved name is kept
   exactly, trailing newlines included, since a link may name a target
   whose name ends in one; parents are cut by parameter expansion for the
   same reason. A read whose path does not resolve checks the nearest
   ancestor that exists (a symlink counts): one that cannot be resolved,
   such as a dangling link or a loop, or that resolves outside, is the
   escape exit; one inside means the file is missing (exit 1). A write
   first checks that same ancestor, so no directory is ever created through
   a symlink out; then creates the parent, checks it again, checks the path
   itself when it is a symlink, and writes stdin."
  (let [inside (str/join "|" (map #(str % "/*") scratch-roots))
        escape (str ") ;; *) exit " path-escape-exit " ;; esac")
        resolved (str " || exit " path-escape-exit)
        resolver (str "res() { r=$(readlink -f \"$1\" && echo .) || return 1; r=${r%.}; r=${r%?}; }; "
                      "near() { a=$1; while [ ! -e \"$a\" ] && [ ! -L \"$a\" ]; do a=${a%/*}; a=${a:-/}; done; }; ")]
    {:read (str resolver "res \"$1\" || { near \"$1\"; res \"$a\"" resolved "; case \"$r/\" in " inside
                ") exit 1 ;; *) exit " path-escape-exit " ;; esac; }; case \"$r\" in " inside ") exec cat \"$r\" ;; *) exit "
                path-escape-exit " ;; esac")
     :write (str resolver "d=${1%/*}; d=${d:-/}; near \"$d\"; "
                 "res \"$a\"" resolved "; case \"$r/\" in " inside escape
                 " && mkdir -p \"$d\" && res \"$d\" && case \"$r/\" in " inside escape
                 " && if [ -L \"$1\" ]; then res \"$1\"" resolved "; case \"$r\" in " inside escape "; fi"
                 " && cat > \"$1\"")}))

(defn ^{:stratum 1} scope-refusal
  "Nil when `path` lies strictly under a scratch root with no empty, `.` or
   `..` segment and no control character; otherwise the
   `path-outside-scratch` refusal."
  [path]
  (let [segments (rest (str/split path #"/" -1))
        under-root? (some #(str/starts-with? path (str % "/")) scratch-roots)]
    (when (or (not under-root?) (some unsafe-segments segments) (re-find control-character path))
      (refused :anomalies.agent-environment-kubernetes/path-outside-scratch path))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} written
  "Write `text` at `path` in the workload container of `target`, a target
   as its namespace sees it, through `run`."
  [path text run target]
  (let [result (cluster/exec run (:target/namespace target) (manifests/pod-name (:target/uid target))
                             ["sh" "-c" (:write scripts) "sh" path] text)]
    (cond
      (cluster/ok? result) {:file/path path}
      (= path-escape-exit (:kubectl/exit result)) (refused :anomalies.agent-environment-kubernetes/path-escapes-scratch path)
      :else (failed :unavailable :anomalies.agent-environment-kubernetes/file-write-failed path result))))

(defn ^{:stratum 2} read-back
  "The text at `path` in the workload container of `target`, a target as
   its namespace sees it, read through `run`."
  [path run target]
  (let [result (cluster/exec run (:target/namespace target) (manifests/pod-name (:target/uid target))
                             ["sh" "-c" (:read scripts) "sh" path] nil)]
    (cond
      (cluster/ok? result) (:kubectl/out result)
      (= path-escape-exit (:kubectl/exit result)) (refused :anomalies.agent-environment-kubernetes/path-escapes-scratch path)
      :else (failed :not-found :anomalies.agent-environment-kubernetes/file-read-failed path result))))

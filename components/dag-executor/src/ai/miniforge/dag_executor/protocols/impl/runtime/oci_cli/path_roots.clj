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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.path-roots
  "The capsule paths an acquire may name: its workdir and the container
   path of each of its caller's mounts must each be one of the roots or
   under one. The roots are capsule-git-config.edn's :path-roots and the
   capsule's HOME (`capsule-paths/home`)."
  (:require
   [ai.miniforge.dag-executor.capsule-paths :as capsule-paths]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-config-rules :refer [rules]]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-path-roots
  "The roots, besides HOME, when capsule-git-config.edn names none."
  ["/workspace" "/tmp" "/mnt"])

(defn ^{:stratum 0} path-segments
  "The segments of PATH, a POSIX path in the capsule, with repeated and
   trailing / collapsed. nil when PATH is not a string starting with /,
   has a . or .. segment, or holds a : or a , (each separates fields of
   the --tmpfs and -v values a path goes into)."
  [path]
  (when (and (string? path) (str/starts-with? path "/") (not (re-find #"[:,]" path)))
    (let [segments (filterv seq (str/split path #"/"))]
      (when-not (some #{"." ".."} segments)
        segments))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} under-a-root?
  "True when PATH is one of ROOTS or under one, compared by segment
   (`path-segments`), so /workspace2 is not under /workspace."
  [roots path]
  (let [segments (path-segments path)]
    (boolean
     (and segments
          (some (fn [root]
                  (when-let [r (path-segments root)]
                    (and (<= (count r) (count segments)) (= r (subvec segments 0 (count r))))))
                roots)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} path-refusal
  "nil when WORKDIR, an acquire's workdir, and the :container-path of each
   of MOUNTS, its caller's mounts, read-only ones too, are each under a
   root (`under-a-root?`): capsule-git-config.edn's :path-roots, else
   `default-path-roots`, and `capsule-paths/home`. Else the
   :capsule-path-refused error, naming the first other path and the
   roots. The session mount, /tmp and HOME the executor adds itself are
   not among MOUNTS."
  [workdir mounts]
  (let [roots   (conj (get @rules :path-roots default-path-roots) capsule-paths/home)
        refused (remove #(under-a-root? roots %) (cons workdir (map :container-path mounts)))]
    (when (seq refused)
      (result/err :capsule-path-refused
                  (messages/t :oci/capsule-path-refused {:path (first refused) :roots (str/join ", " roots)})
                  {:surface :acquire-environment! :path (first refused) :roots roots}))))

(comment (path-refusal "/usr/local/bin" []))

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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.throwables
  "What a failed acquisition step suppresses on its throw, and where it is
   found again: the throw that is rethrown, and the Error or interrupt in
   its cause chain, which `cleanup/after-failure!` rethrows in its place."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} suppressed-tree
  "`throwable` and every throwable it suppresses, at any depth, each once,
   depth first. A throwable already visited, by identity, is not walked
   again, so two throwables that suppress each other end the walk."
  [throwable]
  (loop [pending (list throwable) seen []]
    (if-let [[t & more] (seq pending)]
      (if (or (nil? t) (some #(identical? t %) seen))
        (recur more seen)
        (recur (into more (reverse (.getSuppressed ^Throwable t))) (conj seen t)))
      seen)))

(defn ^{:stratum 0} suppress-where-rethrown!
  "Adds `ex` as suppressed to `t`, and to the Error or interrupt in `t`'s
   cause chain (`cleanup/fatal-cause`) when that is another throwable:
   `cleanup/after-failure!` rethrows that cause in `t`'s place."
  [^Throwable t ^Throwable ex]
  (.addSuppressed t ex)
  (when-let [cause (cleanup/fatal-cause t)]
    (when-not (identical? cause t)
      (.addSuppressed ^Throwable cause ex))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} tree-data
  "The non-nil values under key `k` in the ex-data of `throwable` and of
   every throwable it suppresses (`suppressed-tree`), in walk order."
  [throwable k]
  (into [] (keep #(get (ex-data %) k)) (suppressed-tree throwable)))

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
(ns ai.miniforge.gate.stale-references.check
  "The :stale-references gate: a keyword a non-test producer's code
   produces, or a name it defs, that a change removes (measured from the
   task's base commit) fails it where a file outside the change still
   references it -- any file for a namespaced keyword, else one importing
   the producer's family that is neither a test nor in its component. A
   keyword the change re-routed through a namespace the producer requires
   (`route/carries-route?`) is not searched, and is reported as a warning."
  (:require [ai.miniforge.gate.messages :as messages]
            [ai.miniforge.gate.registry :as registry]
            [ai.miniforge.gate.stale-references :as refs]
            [ai.miniforge.gate.stale-references.repo :as repo]
            [ai.miniforge.gate.stale-references.route :as route]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} producer-removals
  "One entry per token removed from a single producer, {:token :producer
   :carrier}: produced by a file's before and not named by that same
   file's after (`refs/removed-tokens`, each read from its content, not
   its code). `after-of` maps path to after-content; a producer with no
   after-content -- deleted, or unreadable -- has lost every token it had.
   `route-of` takes the producer's path, before and after and returns a
   function from a token to the carrier path the change routed it
   through, or nil. Public for tests."
  [befores paths after-of route-of]
  (for [[before path] (map vector befores paths)
        :let [after (get after-of path "")
              carrier-of (route-of path before after)]
        token (refs/removed-tokens [before] [after])]
    {:token token :producer path :carrier (carrier-of token)}))

(defn ^{:stratum 0} judged-removals
  "`producer-removals` entries split into :candidates, each token some
   producer removed without a route, longest first, deduplicated -- and
   :rerouted, the routed entries of tokens no producer still owes. Public
   for tests."
  [entries]
  (let [owed (into #{} (comp (remove :carrier) (map :token)) entries)]
    {:candidates (->> (distinct (map :token entries))
                      (filter owed)
                      (sort-by (comp - count))
                      (take refs/max-tokens)
                      vec)
     :rerouted (filterv #(and (:carrier %) (not (owed (:token %)))) entries)}))

(defn- ^{:stratum 0} route-carrier
  "A function from a token the producer at `producer-path` removed to the
   carrier path this change routed it through (`route/carries-route?`),
   or nil -- never for a def'd name, which no carrier's keywords hold
   (its callers name the old namespace), so one reads no carrier."
  [env producer-path before after]
  (let [carriers (delay (into [] (comp (keep #(route/carrier-of-ns env %))
                                       (remove #(= producer-path (:path %))))
                              (route/required-names after)))
        required-before (delay (route/required-names before))]
    (fn [token]
      (when (str/starts-with? token ":")
        (some #(when (route/carries-route? token @required-before %) (:path %)) @carriers)))))

(defn- ^{:stratum 0} rerouted-warning
  [{:keys [token producer carrier]}]
  {:type :stale-references-rerouted
   :token token
   :producer producer
   :carrier carrier
   :message (messages/t :stale-references/rerouted
                        {:token token :producer producer :carrier carrier})})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check-stale-references
  "The gate's check of `artifact`, the implement phase output: its changed
   files are :code/files ({:path :content :action}), else :code/file-paths,
   and every path the worktree has changed against the base. Passes with a
   warning when there is no worktree, git cannot read it, or no changed
   file has content."
  [artifact ctx]
  (let [worktree (get ctx :execution/worktree-path)
        files (:code/files artifact)
        git-ok? (and worktree (some? (repo/git worktree "rev-parse" "--git-dir")))
        artifact-paths (or (seq (keep :path files)) (:code/file-paths artifact))
        base (when git-ok? (repo/change-base worktree artifact ctx))
        ;; CUMULATIVE: the attempt's artifact plus everything the worktree
        ;; already carries against the base — see repo/worktree-changed-paths.
        paths (vec (distinct (concat artifact-paths
                                     (when git-ok? (repo/worktree-changed-paths worktree base)))))
        artifact-content (into {} (map (juxt :path :content)) files)
        before-of (when (and git-ok? (seq paths))
                    (into {} (keep (fn [path]
                                     (when-let [b (repo/before-content worktree base path)]
                                       [path b])))
                          paths))
        after-of (when (and git-ok? (seq paths))
                   (into {} (keep (fn [path]
                                    (when-let [a (or (get artifact-content path)
                                                     (repo/after-content worktree path))]
                                      [path a])))
                         paths))
        before-code (update-vals before-of refs/code-text)
        after-code (update-vals after-of refs/code-text)
        env {:worktree worktree :base base :after-of after-of :changed (set paths)
             :sources (delay (repo/source-paths worktree paths))
             :base-sources (delay (repo/base-source-paths worktree base))}
        removals (for [[family {producer-paths :paths}] (refs/producer-families paths before-code)]
                   (assoc (judged-removals (producer-removals (map before-of producer-paths) producer-paths after-of
                                                              (partial route-carrier env)))
                          :family family :producer-paths producer-paths))
        rerouted (into [] (comp (mapcat :rerouted) (map rerouted-warning)) removals)
        stale (into []
                    (for [{:keys [family producer-paths candidates]} removals
                          ;; A family nobody names any more (renamed out of
                          ;; the worktree) has NO consumers -- an empty set,
                          ;; so its bare tokens match nothing.
                          :let [own-component (some refs/component-dir producer-paths)
                                consumers (delay (into #{}
                                                       (comp (mapcat #(repo/referencing-files worktree paths %))
                                                             (remove refs/test-path?)
                                                             (remove #(and own-component
                                                                           (str/starts-with? % own-component))))
                                                       (refs/import-needles family)))]
                          token candidates
                          :let [in-scope? (if (refs/namespaced-keyword? token)
                                            (constantly true)
                                            @consumers)
                                hits (into [] (comp (filter in-scope?)
                                                    (keep #(repo/first-hit worktree token %))
                                                    (take refs/max-files-per-token))
                                           (repo/referencing-files worktree paths token))
                                files (mapv :file hits)
                                survives-in (->> after-code
                                                 (keep (fn [[path a]]
                                                         (when (and (not (refs/test-path? path))
                                                                    (refs/token-present? a token))
                                                           path)))
                                                 sort
                                                 (take refs/max-files-per-token)
                                                 vec)]
                          :when (seq files)]
                      {:type :stale-reference
                       :token token
                       :family family
                       :files files
                       :hits hits
                       :survives-in survives-in
                       :message (str (messages/t :stale-references/stale
                                                 {:token token
                                                  :files (str/join ", " files)})
                                     (when (seq survives-in)
                                       (str " " (messages/t :stale-references/survives
                                                            {:files (str/join ", " survives-in)})))
                                     (str/join "" (map #(str "\n" (messages/t :stale-references/hit %))
                                                       hits)))}))]
    (cond
      (empty? paths)
      {:passed? true}

      (nil? worktree)
      {:passed? true
       :warnings [{:type :stale-references-skipped
                   :message (messages/t :stale-references/no-worktree)}]}

      (not git-ok?)
      {:passed? true
       :warnings [{:type :stale-references-skipped
                   :message (messages/t :stale-references/git-unavailable)}]}

      (empty? after-of)
      {:passed? true
       :warnings [{:type :stale-references-skipped
                   :message (messages/t :stale-references/no-content)}]}

      :else
      (cond-> {:passed? (empty? stale)}
        (seq stale) (assoc :errors stale)
        (seq rerouted) (assoc :warnings rerouted)))))

;------------------------------------------------------------------------------ Layer 2

(defmethod ^{:stratum 2} registry/get-gate :stale-references
  [_]
  {:name :stale-references
   :description (messages/t :stale-references/description)
   :check check-stale-references
   :repair nil})

;; Registry
(registry/register-gate! :stale-references)

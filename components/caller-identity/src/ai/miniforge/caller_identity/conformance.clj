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
(ns ai.miniforge.caller-identity.conformance
  "Checks every identity adapter must pass, returned as data so that an adapter outside
   this repo runs them from its own tests. See `interface/check-adapter`."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.conformance-scenario :as s]
   [ai.miniforge.caller-identity.port :as port]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} refused-logins
  "Caller id and asserted principal, for logins every adapter refuses."
  {:authenticate/unknown-caller ["app-z" "alice"]
   :authenticate/principal-not-delegated ["app-a" "frank"]
   :authenticate/principal-in-another-tenant ["app-a" "erin"]
   :authenticate/principal-unknown ["app-a" "ghost"]})

(def ^{:stratum 0} decisions
  "Actor, action, run owner and run tenant, and whether every adapter allows it. Each
   action is both allowed and denied at least once."
  [["alice" :run/submit "alice" "tenant-a" true]
   ["carol" :run/submit "carol" "tenant-a" false]
   ["dave" :run/accept "dave" "tenant-a" true]
   ["alice" :run/accept "alice" "tenant-a" false]
   ["alice" :run/read "alice" "tenant-a" true]
   ["alice" :run/control "alice" "tenant-a" true]
   ["bob" :run/read "alice" "tenant-a" false]
   ["bob" :run/control "alice" "tenant-a" false]
   ["carol" :run/read "alice" "tenant-a" true]
   ["carol" :run/control "alice" "tenant-a" false]
   ["alice" :run/approve "alice" "tenant-a" false]
   ["erin" :run/approve "erin" "tenant-b" true]
   ["erin" :run/read "alice" "tenant-a" false]
   ["erin" :run/control "alice" "tenant-a" false]
   ["alice" :run/read "alice" "tenant-b" false]])

(def ^{:stratum 0} workflow-decisions
  "Actor, action, run owner, run tenant and workflow id, and whether every adapter allows
   it. A grant holds only on runs of the workflows it covers, a tenant-wide grant too.
   The rows above are on implement runs."
  [["alice" :run/submit "alice" "tenant-a" "deploy" true]
   ["bob" :run/submit "bob" "tenant-a" "deploy" false]
   ["carol" :run/read "alice" "tenant-a" "deploy" false]])

(def ^{:stratum 0} edits
  "Scenario edits, each with the one tenant whose revision it moves."
  {:revision/tenant-grant-edit
   [[assoc-in [:directory/members (s/id "carol") :member/tenant-runs] #{:run/read :run/control}] "tenant-a"]
   :revision/own-run-grant-edit
   [[update-in [:directory/members (s/id "bob") :member/own-runs] disj :run/control] "tenant-a"]
   :revision/delegation-edit [[update-in [:directory/callers "app-a"] conj (s/id "frank")] "tenant-a"]
   :revision/workflow-grant-edit
   [[update-in [:directory/members (s/id "bob") :member/workflows] conj "deploy"] "tenant-a"]
   :revision/other-tenant-edit
   [[update-in [:directory/members (s/id "erin") :member/tenant-runs] conj :run/read] "tenant-b"]})

(def ^{:stratum 0} repeated-calls
  "Authorization calls on one adapter, in order: actor, action, run owner and run tenant.
   Every action is called in each tenant, acceptance among them, since acceptance is where
   an approval's revision is compared. Each tenant's first and last calls are the same call,
   with other actions, runs, actors and the other tenant's calls between them."
  [["alice" :run/read "alice" "tenant-a"]
   ["erin" :run/read "erin" "tenant-b"]
   ["alice" :run/submit "alice" "tenant-a"]
   ["alice" :run/control "alice" "tenant-a"]
   ["erin" :run/submit "erin" "tenant-b"]
   ["bob" :run/read "alice" "tenant-a"]
   ["carol" :run/read "alice" "tenant-a"]
   ["erin" :run/approve "erin" "tenant-b"]
   ["alice" :run/approve "alice" "tenant-a"]
   ["dave" :run/accept "dave" "tenant-a"]
   ["erin" :run/control "erin" "tenant-b"]
   ["alice" :run/accept "alice" "tenant-a"]
   ["erin" :run/accept "erin" "tenant-b"]
   ["alice" :run/read "alice" "tenant-a"]
   ["erin" :run/read "erin" "tenant-b"]])

(defn- ^{:stratum 0} check [id expected actual]
  {:check/id id :check/passed? (= expected actual) :check/expected expected :check/actual actual})

(defn- ^{:stratum 0} outcome
  "`(f result)`, or `[:refused type subtype]` when `result` is an anomaly."
  [f result]
  (if (anomaly/anomaly? result) [:refused (:anomaly/type result) (anomaly/subtype result)] (f result)))

(defn- ^{:stratum 0} revisions
  "Each tenant's policy revision, as a decision on one of its principals' own runs carries it."
  [adapter harness]
  (into {} (for [[tenant actor] [["tenant-a" "alice"] ["tenant-b" "erin"]]
                 :let [decided (port/authorize adapter (s/acting adapter harness actor) :run/read
                                               (s/run actor tenant))]]
             [tenant (:decision/policy-revision decided)])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-authentication [{:keys [build material]}]
  (let [adapter (build s/scenario)
        login (fn [caller principal] (port/authenticate adapter (material caller (s/id principal))))
        signed-in (fn [caller principal]
                    (outcome (juxt (comp :tenant/id :identity/tenant) :identity/caller) (login caller principal)))
        refusal (fn [result] (outcome (fn [answer] [:accepted answer]) result))
        unknown (login "app-a" "ghost")
        same (outcome (constantly :a-refusal) unknown)]
    (conj (vec (for [[id [caller principal]] refused-logins
                     :let [result (login caller principal)]]
                 (check id :refused (if (anomaly/anomaly? result) :refused result))))
          (check :authenticate/same-refusal-whether-or-not-the-principal-exists
                 {:principal-unknown same :principal-in-another-tenant same}
                 {:principal-unknown (refusal unknown)
                  :principal-in-another-tenant (refusal (login "app-a" "erin"))})
          (check :authenticate/tenant-a-principal [(s/id "tenant-a") "app-a"] (signed-in "app-a" "alice"))
          (check :authenticate/tenant-b-principal [(s/id "tenant-b") "app-b"] (signed-in "app-b" "erin")))))

(defn- ^{:stratum 1} check-authorization
  "The decision rows, ids naming actor, action, owner and tenant, and the workflow when it
   is not implement."
  [{:keys [build] :as harness}]
  (let [adapter (build s/scenario)
        rows (concat (for [[actor action owner tenant allowed?] decisions]
                       [actor action owner tenant "implement" allowed? ""])
                     (for [[actor action owner tenant workflow allowed?] workflow-decisions]
                       [actor action owner tenant workflow allowed? (str "-" workflow)]))]
    (vec (for [[actor action owner tenant workflow allowed? label] rows
               :let [id (keyword "authorize" (str actor "-" (name action) "-" owner label "-run-in-" tenant))
                     acting (s/acting adapter harness actor)]]
           (check id allowed? (outcome :decision/allowed?
                                       (port/authorize adapter acting action (s/run owner tenant workflow))))))))

(defn- ^{:stratum 1} check-stable-across-calls
  "One long-lived adapter answers an approval and the later acceptance, and approvals bind
   to the revision, so with no edit every call in a tenant names the same revision."
  [{:keys [build] :as harness}]
  (let [adapter (build s/scenario)
        acting (into {} (for [actor (distinct (map first repeated-calls))]
                          [actor (s/acting adapter harness actor)]))
        named (vec (for [[actor action owner tenant] repeated-calls]
                     [tenant (outcome :decision/policy-revision
                                      (port/authorize adapter (acting actor) action (s/run owner tenant)))]))
        first-named (update-vals (group-by first named) (comp second first))]
    [(check :revision/stable-across-calls
            (if (every? (comp string? second) named)
              (mapv (fn [[tenant _]] [tenant (first-named tenant)]) named)
              :a-revision-for-each-call)
            named)]))

(defn- ^{:stratum 1} check-revision [{:keys [build] :as harness}]
  (let [before (revisions (build s/scenario) harness)
        moved-by (fn [[f & args]]
                   (let [after (revisions (build (apply f s/scenario args)) harness)]
                     (if (every? string? (concat (vals before) (vals after)))
                       (set (remove #(= (before %) (after %)) (keys before)))
                       {:revisions-before before :revisions-after after})))]
    (into [(check :revision/stable-for-the-same-scenario
                  (if (every? string? (vals before)) before :a-revision-for-each-tenant)
                  (revisions (build s/scenario) harness))]
          (for [[id [edit moved]] edits] (check id #{moved} (moved-by edit))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-adapter [harness]
  (into [] cat [(check-authentication harness) (check-authorization harness) (check-revision harness)
                (check-stable-across-calls harness)]))

(comment
  (count (concat decisions workflow-decisions))
  (outcome :decision/allowed? {:decision/allowed? false})
  (check :authorize/example true false))

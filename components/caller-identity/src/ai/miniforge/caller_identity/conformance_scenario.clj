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
(ns ai.miniforge.caller-identity.conformance-scenario
  "The world the conformance checks run in, as data: tenants by id; members by principal
   id, each with the actions it holds on its own runs and on any run in its tenant; and
   the principals each caller acts for. A harness translates it into its adapter's model.
   tenant-a: alice and bob act on their own runs, dave also accepts his own, carol reads
   any run, no caller acts for frank. tenant-b: erin acts on her own runs and approves
   any. app-a acts for alice, bob, carol and dave; app-b for erin. Every grant covers
   runs of the implement workflow; alice's also cover deploy."
  (:require
   [ai.miniforge.caller-identity.port :as port]
   [ai.miniforge.tenancy.interface :as tenancy])
  (:import
   [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} id "A stable uuid per label." [label]
  (UUID/nameUUIDFromBytes (.getBytes (str label) "UTF-8")))

(def ^{:stratum 0} now #inst "2026-12-10T12:00:00Z")

(def ^{:stratum 0} own-runs #{:run/submit :run/read :run/control})

(defn ^{:stratum 0} workflow
  "The workflow ref the scenario's runs of `workflow-id` name."
  [workflow-id]
  {:workflow/id workflow-id :workflow/version "1.0.0"})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} tenant [label]
  {:tenant/id (id label) :tenant/kind :customer-org :tenant/display-name label :tenant/created-at now})

(defn ^{:stratum 1} member
  "A member whose grants cover the workflow ids `workflow-ids`, implement alone when left out."
  ([label tenant-label own tenant-wide] (member label tenant-label own tenant-wide #{"implement"}))
  ([label tenant-label own tenant-wide workflow-ids]
   (let [principal {:principal/id (id label)
                    :principal/tenant-id (id tenant-label)
                    :principal/kind :human
                    :principal/display-name label}]
     {:member/principal principal :member/own-runs own :member/tenant-runs tenant-wide
      :member/workflows workflow-ids})))

(defn ^{:stratum 1} run
  "`owner`'s run in `tenant-label` of the workflow `workflow-id`, implement when left out."
  ([owner tenant-label] (run owner tenant-label "implement"))
  ([owner tenant-label workflow-id]
   {:resource/tenant-id (id tenant-label) :resource/owner-id (id owner) :resource/workflow (workflow workflow-id)}))

(def ^{:stratum 1} callers
  {"app-a" #{(id "alice") (id "bob") (id "carol") (id "dave")}
   "app-b" #{(id "erin")}})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} scenario
  (let [tenants [(tenant "tenant-a") (tenant "tenant-b")]
        members [(member "alice" "tenant-a" own-runs #{} #{"implement" "deploy"})
                 (member "bob" "tenant-a" own-runs #{})
                 (member "carol" "tenant-a" #{} #{:run/read})
                 (member "dave" "tenant-a" (conj own-runs :run/accept) #{})
                 (member "frank" "tenant-a" own-runs #{})
                 (member "erin" "tenant-b" own-runs #{:run/approve})]
        tenants-by-id (zipmap (map :tenant/id tenants) tenants)
        members-by-id (zipmap (map (comp :principal/id :member/principal) members) members)]
    {:directory/tenants tenants-by-id
     :directory/members members-by-id
     :directory/callers callers}))

(defn ^{:stratum 2} acting
  "The acting context `actor` gets by authenticating through its caller."
  [adapter {:keys [material]} actor]
  (let [caller (some (fn [[caller-id principals]] (when (contains? principals (id actor)) caller-id))
                     callers)
        authenticated (port/authenticate adapter (material caller (id actor)))]
    (tenancy/establish-acting authenticated now)))

(comment
  (run "alice" "tenant-a" "deploy")
  (get-in scenario [:directory/members (id "alice") :member/workflows]))

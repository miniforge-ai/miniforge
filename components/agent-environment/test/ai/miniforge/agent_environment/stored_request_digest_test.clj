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
(ns ai.miniforge.agent-environment.stored-request-digest-test
  "Reservations already in a durable ledger keep matching their requests.
   Each one stores `lease/request-digest` of its request, computed since
   #2540 with `*print-namespace-maps*` false, and every replayed acquire
   and `reconcile-stale!` compares against it. content-hash now pins that
   var true, so the digest must keep coming from `content-hash-flat-maps`.

   `stored-digest` is the literal origin/main computed for `request`."
  (:require
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.schema :as schema]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} request
  "A request the schema admits, whose limits are a nested map of
   `:limits/*` keys."
  {:environment/contract-version schema/contract-version
   :environment/tenant-id #uuid "00000000-0000-0000-0000-00000000000a"
   :environment/principal-id #uuid "00000000-0000-0000-0000-00000000000d"
   :environment/run-id #uuid "00000000-0000-0000-0000-00000000000b"
   :environment/task-id #uuid "00000000-0000-0000-0000-00000000000c"
   :environment/template-hash "1111111111111111111111111111111111111111111111111111111111111111"
   :environment/policy-hash "2222222222222222222222222222222222222222222222222222222222222222"
   :environment/isolation :isolation/shared-kernel
   :environment/limits {:limits/cpu-millicores 500
                        :limits/memory-mib 512
                        :limits/ephemeral-storage-mib 1024}
   :environment/expires-at (Instant/parse "2026-11-06T01:00:00Z")})

(def ^{:stratum 0} stored-digest
  "`(lease/request-digest request)` on origin/main at b5a4308f3, the same
   under babashka and the JVM, on the calling thread and on a new Thread."
  "3c3ebbe1577ae0ad06e2699691426ceec99ec975e36d94da606eac7189aaabcb")

(def ^{:stratum 0} now
  "Before the request expires, after `claim-expiry`."
  (Instant/parse "2026-11-06T00:30:00Z"))

(def ^{:stratum 0} claim-expiry
  "When the stored reservation's claim lapsed."
  (Instant/parse "2026-11-06T00:10:00Z"))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stored-entry
  "A generation-1 entry for `request` in `state` under `claim`, holding
   the digest the ledger stored before this change."
  [state claim]
  {:entry/state state
   :entry/generation 1
   :entry/request request
   :entry/request-digest stored-digest
   :entry/claim claim})

(defn- ^{:stratum 1} replay-decision
  "What `lease/acquire-decision` makes of `request` replayed against
   `entry` at `now`."
  [entry]
  (:decision/kind (lease/acquire-decision entry request now)))

(deftest ^{:stratum 1} test-request-digest-is-the-stored-form
  (is (m/validate schema/Request request))
  (doseq [flag [true false]]
    (testing (str "with *print-namespace-maps* bound " flag)
      (binding [*print-namespace-maps* flag]
        (is (= stored-digest (lease/request-digest request)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-replay-matches-a-stored-reservation
  (let [expired-claim (lease/claim #uuid "00000000-0000-0000-0000-0000000000c1" claim-expiry)]
    (testing "a provisioned entry → :duplicate"
      (is (= :duplicate (replay-decision (stored-entry :state/provisioned nil)))))
    (testing "a reservation whose claim expired → :reconcile, as reconcile-stale! needs"
      (is (= :reconcile (replay-decision (stored-entry :state/provisioning expired-claim)))))))

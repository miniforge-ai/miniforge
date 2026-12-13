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
(ns ai.miniforge.caller-identity.conformance-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.conformance :as conformance]
   [ai.miniforge.caller-identity.interface :as ci]
   [ai.miniforge.caller-identity.interface.protocol :as protocol]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} refusal (anomaly/sub-anomaly :unauthorized :x/refused "refused" {}))

(def ^{:stratum 0} check-keys #{:check/id :check/passed? :check/expected :check/actual})

(def ^{:stratum 0} refusal-checks
  #{:authenticate/unknown-caller :authenticate/principal-not-delegated
    :authenticate/principal-in-another-tenant :authenticate/principal-unknown
    :authenticate/same-refusal-whether-or-not-the-principal-exists})

(def ^{:stratum 0} allow
  {:decision/allowed? true :decision/reason :x/allowed :decision/policy-revision "r1"})

(def ^{:stratum 0} permissive-checks
  "What an adapter passes that accepts any principal as app-a's and allows every action."
  #{:authenticate/principal-unknown :authenticate/tenant-a-principal
    :authorize/alice-submit-alice-run-in-tenant-a :authorize/alice-read-alice-run-in-tenant-a
    :authorize/alice-control-alice-run-in-tenant-a :authorize/carol-read-alice-run-in-tenant-a
    :authorize/erin-approve-erin-run-in-tenant-b :authorize/dave-accept-dave-run-in-tenant-a
    :authorize/alice-submit-alice-deploy-run-in-tenant-a
    :revision/stable-for-the-same-scenario :revision/stable-across-calls})

(def ^{:stratum 0} edit-checks
  "The checks that each edit moves only the edited tenant's revision."
  #{:revision/tenant-grant-edit :revision/own-run-grant-edit :revision/delegation-edit
    :revision/other-tenant-edit :revision/workflow-grant-edit})

(defn ^{:stratum 0} material [_ principal-id] {:material/principal-id principal-id})

(defn ^{:stratum 0} accept
  "Authenticates any principal the scenario defines, whichever caller asks. With
   `invent?`, also one it does not define, copied from a defined principal."
  [invent? asserted]
  (let [{:directory/keys [tenants members]} ci/conformance-scenario
        id (:material/principal-id asserted)
        principal (or (get-in members [id :member/principal])
                      (when invent? (assoc (:member/principal (val (first members))) :principal/id id)))]
    {:identity/caller "app-a"
     :identity/tenant (get tenants (:principal/tenant-id principal))
     :identity/principal principal}))

(defn ^{:stratum 0} typed-refusal
  "Refuses every login with a type and no subtype: not found for a principal the scenario
   does not define, unauthorized for one it does."
  [asserted]
  (if (get-in ci/conformance-scenario [:directory/members (:material/principal-id asserted)])
    (anomaly/anomaly :unauthorized "refused" {})
    (anomaly/anomaly :not-found "no such principal" {})))

(defn ^{:stratum 0} adapter
  "An adapter that answers authentication with `(answer material)` and authorization with
   `(decide acting action)`."
  [answer decide]
  (reify
    protocol/Authenticator
    (authenticate [_ asserted] (answer asserted))

    protocol/Authorizer
    (authorize [_ acting action _] (decide acting action))))

(defn ^{:stratum 0} tenant-part
  "A tenant's members in `scenario`, and the principals among them each caller acts for."
  [scenario tenant-id]
  (let [in-tenant? #(= tenant-id (get-in (val %) [:member/principal :principal/tenant-id]))
        members (into {} (filter in-tenant?) (:directory/members scenario))]
    [members (update-vals (:directory/callers scenario) #(set (filter members %)))]))

(defn ^{:stratum 0} passed [results] (set (map :check/id (filter :check/passed? results))))

(defn ^{:stratum 0} verdict [results id] (:check/passed? (first (filter #(= id (:check/id %)) results))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} failing-after-edit
  "Allows every action under one revision, but fails authorization in a tenant whose part
   of `scenario` differs from the conformance scenario."
  [scenario]
  (adapter (partial accept false)
           (fn [acting _]
             (let [tenant-id (:acting/tenant-id acting)]
               (if (= (tenant-part scenario tenant-id) (tenant-part ci/conformance-scenario tenant-id))
                 allow
                 refusal)))))

(defn ^{:stratum 1} revising
  "Allows every action, under a revision derived from the acting tenant's part of
   `scenario`: eight hex digits of its hash. An edit moves only the edited tenant's
   revision."
  [scenario]
  (adapter (partial accept false)
           (fn [acting _]
             (assoc allow :decision/policy-revision
                    (format "%08x" (hash (tenant-part scenario (:acting/tenant-id acting))))))))

(defn ^{:stratum 1} counting
  "Allows every action, under a revision that counts this adapter's authorization calls."
  [_]
  (let [calls (atom 0)]
    (adapter (partial accept false)
             (fn [_ _] (assoc allow :decision/policy-revision (str "call-" (swap! calls inc)))))))

(defn ^{:stratum 1} accepting-apart
  "Allows every action, under one revision for acceptance and another for the rest."
  [_]
  (adapter (partial accept false)
           (fn [_ action]
             (assoc allow :decision/policy-revision (if (= :run/accept action) "r2" "r1")))))

(defn ^{:stratum 1} checks [build] (ci/check-adapter {:build build :material material}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-checks-report-what-an-adapter-gets-wrong
  (let [refusing (checks (constantly (adapter (constantly refusal) (constantly refusal))))]
    (testing "every check is data: an id, a verdict, and what was expected and found"
      (is (every? #(= check-keys (set (keys %))) refusing))
      (is (= 32 (count (set (map :check/id refusing))))))
    (testing "every run action is both allowed and denied by some check"
      (is (every? #(= #{true false} (set (keep (fn [[_ action _ _ allowed?]] (when (= % action) allowed?))
                                                conformance/decisions)))
                  ci/actions)))
    (testing "given an adapter that refuses everything → only the refusal checks pass"
      (is (= refusal-checks (passed refusing))))
    (testing "given an adapter that accepts any principal and allows any action → refusals and denials fail"
      (is (= permissive-checks (passed (checks (constantly (adapter (partial accept false) (constantly allow))))))))
    (testing "given one that also accepts a principal that does not exist → the same-refusal check fails too"
      (is (= (disj permissive-checks :authenticate/principal-unknown)
             (passed (checks (constantly (adapter (partial accept true) (constantly allow))))))))
    (testing "given one whose revision follows each tenant's part of the scenario → the edit checks pass too"
      (is (= (into permissive-checks edit-checks) (passed (checks revising)))))
    (testing "given one whose revision counts its calls → all the permissive checks but the across-calls one"
      (is (= (disj permissive-checks :revision/stable-across-calls) (passed (checks counting)))))
    (testing "given one whose revision differs only for acceptance → the same, the across-calls check fails"
      (is (= (disj permissive-checks :revision/stable-across-calls) (passed (checks accepting-apart)))))))

(deftest ^{:stratum 2} test-each-check-catches-the-adapter-it-was-added-for
  (testing "given an adapter that answers app-b's login as app-a's → the tenant-b login check fails"
    (is (false? (verdict (checks (constantly (adapter (partial accept false) (constantly allow))))
                         :authenticate/tenant-b-principal))))
  (testing "given an adapter that allows only acceptance → the acceptance denial fails, the grant passes"
    (let [results (checks (constantly (adapter (partial accept false)
                                               (fn [_ action] (if (= :run/accept action) allow refusal)))))]
      (is (false? (verdict results :authorize/alice-accept-alice-run-in-tenant-a)))
      (is (true? (verdict results :authorize/dave-accept-dave-run-in-tenant-a)))))
  (testing "given not found for one refused login and unauthorized for the other, no subtypes → not the same"
    (is (false? (verdict (checks (constantly (adapter typed-refusal (constantly refusal))))
                         :authenticate/same-refusal-whether-or-not-the-principal-exists))))
  (testing "given an adapter that fails authorization in each edited tenant → every edit check fails"
    (is (= #{:revision/stable-for-the-same-scenario :revision/stable-across-calls}
           (set (filter #(= "revision" (namespace %)) (passed (checks failing-after-edit))))))))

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
(ns ai.miniforge.execution-grant.issuance-test
  (:require
   [ai.miniforge.execution-grant.core :as core]
   [ai.miniforge.execution-grant.eligibility :as eligibility]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.execution-grant.issuance.schema :as input]
   [ai.miniforge.execution-grant.opsv-issuance-fixtures :as fixtures]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.time Instant]
   [java.util Date UUID]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (Instant/parse "2026-08-07T00:00:00Z"))

(def ^{:stratum 0 :private true} valid-arguments? (m/validator input/Arguments))

(def ^{:stratum 0} workflow-run-id
  (UUID/fromString "b4bd9e4f-57ac-40fb-a724-26f4619a47fe"))

(def ^{:stratum 0} effect-id
  (UUID/fromString "0ccdfbe7-cc0b-4f0f-a8a5-23fb6aa7e061"))

(defn- ^{:stratum 0} tmp-dir []
  (str (.toFile (Files/createTempDirectory
                 "grant-issuance"
                 (into-array FileAttribute [])))))

(defn- ^{:stratum 0} request
  [run-id transaction-id effect-class preflight-type target]
  (merge {:workflow-run/id run-id
          :workflow-run/status :running
          :effect/id transaction-id
          :effect/class effect-class
          :effect/preflight {:preflight/type preflight-type
                             :preflight/result :allow}}
         target))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} issue
  ([request] (issue request now))
  ([request issued-at]
   (grant/issue-for-effect (tmp-dir) request issued-at)))

(defn- ^{:stratum 1} breach-record
  [grant-record]
  {:breach/id (random-uuid)
   :breach/principal (:grant/principal grant-record)
   :breach/grant-id (:grant/id grant-record)
   :breach/effect-class (:grant/effect-class grant-record)
   :breach/axis :constraint/max-count
   :breach/limit 1
   :breach/observed 2
   :breach/detection :detected
   :breach/at now})

(def ^{:stratum 1} merge-request
  (request workflow-run-id
           effect-id
           :effect/merge
           :preflight/merge-readiness
           {:pr/repo "miniforge-ai/miniforge"
            :pr/number 1702
            :pr/head-sha "0123456789abcdef0123456789abcdef01234567"}))

(def ^{:stratum 1} deploy-request
  (request workflow-run-id
           effect-id
           :effect/deploy
           :preflight/deploy-policy-and-dry-run
           {:kustomize-dir "deploy/overlays/production"
            :context nil
            :default-context "gke_miniforge_production"
            :namespace "miniforge"
            :deployment-name "miniforge-api"}))

(def ^{:stratum 1} push-request
  (request workflow-run-id effect-id :effect/push :preflight/push-readiness
           {:git/remote-url "https://github.com/miniforge-ai/miniforge.git"
            :git/branch "task/abc"
            :git/sha "0123456789abcdef0123456789abcdef01234567"
            :git/force? false}))

(def ^{:stratum 1} comment-request
  (request workflow-run-id effect-id :effect/comment :preflight/comment-readiness
           {:pr/repo "miniforge-ai/miniforge" :pr/number 1702
            :github/action :reply
            :github/payload-hash (apply str (repeat 64 "a"))}))

(def ^{:stratum 1} provision-request
  (request workflow-run-id effect-id :effect/provision :preflight/provision-plan
           {:pulumi/stack "dev" :pulumi/stack-dir "infra/gcp"
            :pulumi/plan-hash (apply str (repeat 64 "b"))}))

(def ^{:stratum 1} publish-request
  (request workflow-run-id effect-id :effect/publish :preflight/publish-readiness
           {:publish/tenant-id (UUID/fromString "0a9c3f0e-3f0f-4d55-8f6e-0d1f4b0c7a11")
            :publish/stage-id (UUID/fromString "5f7a1e36-0b3a-4c6e-9a53-6a1f6b1f2d22")
            :publish/operation-key (UUID/fromString "c1b7a6de-94c7-4a0b-8a6f-2f6a7c9d3e33")
            :publish/target "handbook/onboarding"
            :publish/target-revision "7"
            :publish/payload-hash (apply str (repeat 64 "c"))}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} generic-profiles-never-inherit-stopped-recovery-admission-test
  (doseq [request [merge-request deploy-request push-request comment-request provision-request
                   publish-request]
          status fixtures/stopped-statuses]
    (is (false? (valid-arguments? [(assoc request :workflow-run/status status) now])))))

(deftest ^{:stratum 2} issuer-input-is-closed-and-preflight-gated-test
  (testing "callers cannot supply runtime-owned authority fields"
    (doseq [field [:principal :expires-at :constraints :delegable?]]
      (is (= :invalid-input
             (:anomaly/type (issue (assoc merge-request field :forged)))))))
  (testing "the workflow run must be active"
    (is (= :invalid-input
           (:anomaly/type
            (issue (assoc merge-request :workflow-run/status :completed))))))
  (testing "an absent basis fails the boundary before history is read"
    (let [eligibility-read? (atom false)]
      (with-redefs [eligibility/eligible?
                    (fn [& _] (reset! eligibility-read? true))]
        (is (= :invalid-input
               (:anomaly/type (issue (dissoc merge-request :effect/preflight)))))
        (is (false? @eligibility-read?)))))
  (testing "a deny-class preflight is well formed but unauthorized"
    (is (= :unauthorized
           (:anomaly/type
            (issue (assoc merge-request
                          :effect/preflight
                          (assoc (:effect/preflight merge-request)
                                 :preflight/result :deny))))))))

(deftest ^{:stratum 2} issuer-refuses-incomplete-target-scope-test
  (doseq [field [:pr/repo :pr/number :pr/head-sha]]
    (is (= :invalid-input
           (:anomaly/type (issue (dissoc merge-request field))))))
  (testing "an abbreviated head commit cannot bind a merge"
    (is (= :invalid-input
           (:anomaly/type (issue (assoc merge-request :pr/head-sha "0123abc"))))))
  (doseq [field [:kustomize-dir :context :default-context
                 :namespace :deployment-name]]
    (is (= :invalid-input
           (:anomaly/type (issue (dissoc deploy-request field)))))))

(deftest ^{:stratum 2} issuer-refuses-effectively-empty-scope-test
  (doseq [[request field] [[merge-request :pr/repo]
                           [deploy-request :kustomize-dir]
                           [deploy-request :context]
                           [deploy-request :default-context]
                           [deploy-request :namespace]
                           [deploy-request :deployment-name]]]
    (is (= :invalid-input
           (:anomaly/type (issue (assoc request field " ")))))))

(deftest ^{:stratum 2} merge-policy-is-exact-and-runtime-owned-test
  (let [g (issue merge-request)]
    (is (grant/valid? g))
    (is (= :effect/merge (:grant/effect-class g)))
    (is (= (str "runtime:workflow-run/" workflow-run-id)
           (:grant/principal g)))
    (is (= {:effect/id effect-id
            :workflow-run/id workflow-run-id
            :pr/repo "miniforge-ai/miniforge"
            :pr/number 1702
            :pr/head-sha "0123456789abcdef0123456789abcdef01234567"}
           (:grant/scope g)))
    (is (= {:constraint/max-count 1} (:grant/constraints g)))
    (is (false? (:grant/delegable? g)))
    (is (= (.plusSeconds now (* 15 60)) (:grant/expires-at g)))))

(deftest ^{:stratum 2} deploy-policy-binds-a-concrete-context-test
  (let [defaulted (issue deploy-request)
        explicit (issue (assoc deploy-request :context "kind-ci"))]
    (is (= "gke_miniforge_production"
           (get-in defaulted [:grant/scope :context])))
    (is (= "kind-ci" (get-in explicit [:grant/scope :context])))
    (is (= {:effect/id effect-id
            :workflow-run/id workflow-run-id
            :kustomize-dir "deploy/overlays/production"
            :context "gke_miniforge_production"
            :namespace "miniforge"
            :deployment-name "miniforge-api"}
           (:grant/scope defaulted)))
    (is (= (.plusSeconds now (* 30 60)) (:grant/expires-at defaulted)))
    (is (= {:constraint/max-count 1} (:grant/constraints defaulted)))
    (is (false? (:grant/delegable? defaulted)))))

(deftest ^{:stratum 2} issuer-calls-root-grant-factory-test
  (let [called (atom nil)
        issue-root core/issue]
    (with-redefs [core/issue
                  (fn [options issued-at]
                    (reset! called [options issued-at])
                    (issue-root options issued-at))]
      (is (grant/valid? (issue merge-request)))
      (is (= now (second @called)))
      (is (= :effect/merge (:effect-class (first @called)))))))

(deftest ^{:stratum 2} disqualifying-breach-history-refuses-issuance-test
  (let [dir (tmp-dir)
        first-grant (grant/issue-for-effect dir merge-request now)]
    (grant/record-breach! dir (breach-record first-grant))
    (is (= :unauthorized
           (:anomaly/type
            (grant/issue-for-effect dir merge-request now))))))

(deftest ^{:stratum 2} issuer-validates-its-output-test
  (with-redefs [core/issue (fn [& _] {:not :a-grant})]
    (is (= :fault (:anomaly/type (issue merge-request))))))

(deftest ^{:stratum 2} date-issuance-time-produces-an-instant-expiry-test
  (let [g (issue merge-request (Date/from now))]
    (is (= now (:grant/issued-at g)))
    (is (= (.plusSeconds now (* 15 60)) (:grant/expires-at g)))))

(deftest ^{:stratum 2} push-comment-provision-and-publish-grants-bind-their-exact-target-test
  (doseq [[r target-keys] [[push-request [:git/remote-url :git/branch :git/sha :git/force?]]
                           [comment-request [:pr/repo :pr/number :github/action :github/payload-hash]]
                           [provision-request [:pulumi/stack :pulumi/stack-dir :pulumi/plan-hash]]
                           [publish-request [:publish/tenant-id :publish/stage-id :publish/operation-key
                                             :publish/target :publish/target-revision
                                             :publish/payload-hash]]]]
    (let [g (issue r)]
      (is (grant/valid? g) (pr-str (:effect/class r)))
      (is (= (:effect/class r) (:grant/effect-class g)))
      (is (= (select-keys r (into [:effect/id :workflow-run/id] target-keys))
             (:grant/scope g)))
      (is (= {:constraint/max-count 1} (:grant/constraints g)))
      (doseq [field target-keys]
        (is (= :invalid-input (:anomaly/type (issue (dissoc r field))))
            (str "missing " field)))
      (is (= :unauthorized
             (:anomaly/type (issue (assoc-in r [:effect/preflight :preflight/result] :deny))))))))

(deftest ^{:stratum 2} a-publish-grant-covers-only-the-write-it-names-test
  (let [scope    #(dissoc % :workflow-run/status :effect/class :effect/preflight)
        outcome  (fn [granted attempted]
                   (:grant/outcome (grant/authorize (issue granted)
                                                    {:effect/scope (scope attempted) :usage/count 1}
                                                    now)))
        anywhere (assoc publish-request :publish/target-revision nil)]
    (is (= :authorized (outcome publish-request publish-request)))
    (is (= :authorized (outcome anywhere anywhere)))
    (doseq [[field value] {:publish/tenant-id       (random-uuid)
                           :publish/target          "handbook/leave"
                           :publish/target-revision "8"
                           :publish/payload-hash    (apply str (repeat 64 "d"))}]
      (is (= :scope-mismatch (outcome publish-request (assoc publish-request field value)))
          (str field)))
    (testing "a write that expects no revision is another write than one that does"
      (is (= :scope-mismatch (outcome anywhere publish-request)))
      (is (= :scope-mismatch (outcome publish-request anywhere))))))

(comment
  (issue publish-request))

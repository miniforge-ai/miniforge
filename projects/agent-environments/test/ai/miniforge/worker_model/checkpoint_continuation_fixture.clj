;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint-continuation-fixture
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.agent-worker.interface :as worker]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [clojure.java.io :as io]
            [clojure.test :refer [is]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now
  "Fixed fixture clock so admissions and reconciliation are reproducible."
  (Instant/parse "2026-12-18T00:00:00Z"))

(def ^{:stratum 0} config {:config/worker :worker/fake :config/workdir "/work"})

(def ^{:stratum 0} expected "independently checked fixture")

(def ^{:stratum 0} artifact-path "/work/fixture.txt")

(def ^{:stratum 0} first-turn-path
  "The fake worker's first attempt and first turn output path."
  "/work/.miniforge/fake-worker-1-1.txt")

(def ^{:stratum 0} fixture-limits
  "Small positive resource bounds within the fake provider's capabilities."
  {:limits/cpu-millicores 500 :limits/memory-mib 512 :limits/ephemeral-storage-mib 1024})

(defn ^{:stratum 0} with-directory [f]
  (let [dir (.toFile (Files/createTempDirectory "worker-checkpoint" (make-array FileAttribute 0)))]
    (try (f (.getCanonicalPath dir))
         (finally (doseq [entry (reverse (file-seq dir))] (io/delete-file entry))))))

(def ^{:stratum 0} expires
  "All fixture grants and leases outlive the fixed clock."
  (Instant/parse "2026-12-18T00:05:00Z"))

(defn ^{:stratum 0} acceptance-proof [candidate]
  {:proof/receipt-id (random-uuid) :proof/run-id (get-in candidate [:checkpoint/source :worker/run-id])
   :proof/sha256 (hash/content-hash :independent-fixture-receipt)
   :proof/candidate-hash (hash/content-hash candidate) :proof/decision :approve})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} persist! [artifacts _lease path text]
  (let [id (random-uuid)]
    (swap! artifacts assoc id {:path path :destination artifact-path :content text})
    {:artifact/id id}))

(defn ^{:stratum 1} controller [environment]
  (worker/create-controller {:workers {:worker/fake (worker/fake-worker)}
                             :environment environment :clock (constantly now)}))

(defn ^{:stratum 1} submission [{:keys [acting spend]} lease attempt prompt]
  {:submission/binding (worker/bind acting lease spend config attempt)
   :submission/config config :submission/prompt prompt})

(defn ^{:stratum 1} issue [acting class scope]
  (grant/issue {:principal (str (:acting/principal-id acting)) :effect-class class
                :scope scope :expires-at expires} now))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} source-candidate! [{:keys [wc acting spend source environment artifacts] :as f}]
  (let [first-session (worker/start! wc acting spend source (submission f source 1 "incorrect fixture"))]
    (is (= :state/completed (:status/state (worker/inspect wc acting first-session))))
    (is (not= expected (env/read-file environment acting source first-turn-path)))
    (let [session (worker/send-input! wc acting spend first-session expected)
          persisted (worker/persist-artifacts! wc acting session)
          id (some (fn [{:artifact/keys [id]}]
                     (when (= expected (get-in @artifacts [id :content])) id)) persisted)
          reference {:workflow/id (:lease/run-id source) :checkpoint/generation "1766016000000-00000001"
                     :checkpoint/content-hash (hash/content-hash :workflow-fixture) :checkpoint/recorded-at now}]
      (is (uuid? id))
      (is (some #{id} (map :artifact/id (env/artifacts environment acting source))))
      {:checkpoint/source (:session/binding session) :checkpoint/workflow reference
       :checkpoint/artifacts {id (hash/content-hash (get @artifacts id))}})))

(defn ^{:stratum 2} fixture []
  (let [acting {:acting/tenant-id (random-uuid) :acting/principal-id (random-uuid) :acting/established-at (str now)}
        run (random-uuid) task (random-uuid) tenant (:acting/tenant-id acting)
        provision (issue acting :effect/provision {:environment/tenant-id tenant :environment/run-id run})
        spend (issue acting :effect/spend {:worker/tenant-id tenant :worker/run-id run :worker/task-id task})
        artifacts (atom {})
        environment (env/create-controller {:provider (env/fake-provider {}) :ledger (env/memory-ledger)
                                            :clock (constantly now) :emit! (constantly nil)
                                            :persist! (partial persist! artifacts) :current-grant (constantly provision)})
        request {:environment/contract-version env/contract-version :environment/tenant-id tenant
                 :environment/principal-id (:acting/principal-id acting) :environment/run-id run :environment/task-id task
                 :environment/template-hash (hash/content-hash :template) :environment/policy-hash (hash/content-hash :policy)
                 :environment/isolation :isolation/shared-kernel :environment/placement-id (hash/content-hash :source)
                 :environment/limits fixture-limits
                 :environment/expires-at expires}
        source (:environment/lease (env/acquire! environment acting provision request))]
    {:acting acting :environment environment :request request :provision provision :spend spend
     :source source :artifacts artifacts :wc (controller environment)}))

(defn ^{:stratum 2} unknown-effect! [owner acting source]
  (let [dir (grant/model-effect-directory owner)
        id (random-uuid) proposal {:model/binding source}
        issued (issue acting :effect/spend (assoc proposal :effect/id id))
        envelope (effect/sign-envelope {:envelope/id (random-uuid) :envelope/decision :allow})]
    (grant/with-model-owner! owner id true
      (fn [backend]
        (let [tx (effect/save-signed-proposal! dir nil {:effect-id id :effect-class :effect/spend :grant-id (:grant/id issued)
                                                        :owner-store-id (:store/id owner) :envelope-id (:envelope/id envelope)
                                                        :envelope envelope :proposal proposal} now)]
          (effect/commit-guarded! dir tx (constantly now)
                                  (fn [claim!]
                                    (claim! issued #(hash-map :admission/backend backend :admission/expires-at expires
                                                              :admission/current? (partial grant/model-owner-current? owner id backend))))
                                  (constantly {:effect/outcome :unknown-outcome})))))
    (effect/read-record dir id)))

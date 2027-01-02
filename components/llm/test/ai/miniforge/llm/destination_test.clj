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
(ns ai.miniforge.llm.destination-test
  (:require
   [clojure.test :refer [deftest is]]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.llm.protocols.impl.llm-client.settings :as settings]
   [malli.core :as m])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private start (Instant/parse "2027-01-01T00:00:00Z"))

(def ^{:stratum 0} ^:private end (Instant/parse "2027-02-01T00:00:00Z"))

(def ^{:stratum 0} ^:private endpoint "https://proxy.example/v1/chat/completions")

(defn- ^{:stratum 0} catalog [record profile]
  (let [{:keys [tenant-id binding-id account-ref backend model]} (:target record)]
    {:bindings {[tenant-id binding-id] record}
     :verified-providers {[tenant-id account-ref backend model] profile}}))

(defn- ^{:stratum 0} rejected? [result]
  (= :anomalies.llm/ineligible-destination (anomaly/subtype result)))

(defn- ^{:stratum 0} target []
  {:tenant-id (random-uuid)
   :binding-id (random-uuid)
   :account-ref (random-uuid)
   :backend :openai-compat
   :model "example"
   :capability-version "inference@1"})

(defn- ^{:stratum 0} processor [recipient]
  {:recipient recipient
   :tenant-boundary "dedicated"
   :trust-zone :external
   :region :eu
   :retention :zero
   :training-use :forbidden})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private runtime {:base-url endpoint})

(defn- ^{:stratum 1} tenant-binding [selection]
  {:target selection
   :revision 1
   :provider-revision 1
   :valid-from start
   :valid-until end})

(defn- ^{:stratum 1} provider []
  (let [proxy (processor "proxy")
        downstream (processor "processor")]
    {:revision 1
     :verification-ref (random-uuid)
     :valid-from start
     :valid-until end
     :endpoint endpoint
     :route [:intermediary proxy [downstream]]}))

(defn- ^{:stratum 1} resolve-with [record profile config]
  (llm/resolve-model-destination (catalog record profile) (:target record) config start))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-credential-and-grant-separation
  (let [record (tenant-binding (target))]
    (is (m/validate llm/ModelBinding record))
    (doseq [field [:grant :api-key :credentials]]
      (is (not (m/validate llm/ModelBinding (assoc record field "secret")))))))

(deftest ^{:stratum 2} test-closed-descriptor
  (let [record (tenant-binding (target))
        descriptor {:binding record :provider (provider)}]
    (is (m/validate llm/DestinationDescriptor descriptor))
    (doseq [url ["https://secret@proxy.example" "https://proxy.example?key=secret"
                 "https://proxy.example/#secret" "/relative" "https://bad host" "https://proxy.example:65536"]]
      (is (not (m/validate llm/DestinationDescriptor (assoc-in descriptor [:provider :endpoint] url)))))
    (is (not (m/validate llm/DestinationDescriptor (assoc-in descriptor [:provider :api-key] "secret"))))))

(deftest ^{:stratum 2} test-provider-and-binding-expire-independently
  (let [selection (target)
        profile (provider)
        record (tenant-binding selection)
        cutoff (.plusSeconds start 1)]
    (doseq [records [(catalog (assoc record :valid-until cutoff) profile)
                     (catalog record (assoc profile :valid-until cutoff))]]
      (is (:binding-digest (llm/resolve-model-destination records selection runtime start)))
      (is (rejected? (llm/resolve-model-destination records selection runtime cutoff))))))

(deftest ^{:stratum 2} test-current-trusted-records-only
  (let [selection (target)
        profile (provider)
        record (tenant-binding selection)
        records (catalog record profile)
        stale (catalog record (update profile :revision inc))]
    (doseq [when-at [nil (.minusNanos start 1) end]]
      (is (rejected? (llm/resolve-model-destination records selection runtime when-at))))
    (is (= :provider-revision
           (get-in (llm/resolve-model-destination stale selection runtime start) [:anomaly/data :reason])))
    (doseq [attempt [(assoc selection :retention :zero)
                     (assoc selection :endpoint endpoint)
                     (assoc selection :tenant-id (random-uuid))
                     (assoc selection :account-ref (random-uuid))
                     (assoc selection :capability-version "inference@2")]]
      (is (rejected? (llm/resolve-model-destination records attempt runtime start))))))

(deftest ^{:stratum 2} test-account-terms-and-credential-rotation
  (let [a (tenant-binding (target))
        b (assoc-in a [:target :account-ref] (random-uuid))
        profile (provider)
        changed (assoc-in profile [:route 2 0 :retention] {:days 1})
        result (resolve-with a profile (assoc runtime :api-key "first"))
        digest (:binding-digest result)]
    (is (= profile (get-in result [:destination :provider])))
    (is (= digest (hash/content-hash (:destination result))))
    (is (= result (resolve-with a profile (assoc runtime :api-key "second"))))
    (doseq [alternate [(resolve-with b changed runtime)
                       (resolve-with b profile runtime)
                       (resolve-with a changed runtime)]]
      (is (string? (:binding-digest alternate)))
      (is (not= digest (:binding-digest alternate))))))

(deftest ^{:stratum 2} test-effective-endpoint
  (let [record (tenant-binding (target))
        profile (provider)
        loopback "http://localhost:1234/v1/chat/completions"
        redirected {:base-url loopback}]
    (with-redefs [settings/getenv-value (constantly loopback)]
      (is (rejected? (resolve-with record profile {})))
      (is (:binding-digest (resolve-with record profile runtime))))
    (with-redefs [settings/getenv-value (constantly endpoint)]
      (is (:binding-digest (resolve-with record profile {})))
      (is (rejected? (resolve-with record profile redirected))))
    (is (rejected? (resolve-with record profile (assoc runtime :observed-endpoint loopback))))
    (is (rejected? (resolve-with record nil redirected)))))

(deftest ^{:stratum 2} test-fixed-and-observed-endpoints
  (let [fixed (tenant-binding (assoc (target) :backend :openai-api))
        url (get-in llm/backends [:openai-api :api-endpoint])
        profile (assoc (provider) :endpoint url :route [:direct (processor "openai")])
        cli (assoc-in fixed [:target :backend] :codex)]
    (is (:binding-digest (resolve-with fixed profile runtime)))
    (is (rejected? (resolve-with cli profile runtime)))
    (is (:binding-digest (resolve-with cli profile {:observed-endpoint url})))))

(deftest ^{:stratum 2} test-verified-onward-processing
  (let [record (tenant-binding (target))
        profile (provider)]
    (doseq [invalid [(dissoc profile :verification-ref)
                     (assoc-in profile [:route 1 :region] :unknown)
                     (assoc-in profile [:route 2] [])
                     (assoc-in profile [:route 2 0 :recipient] "unknown")
                     (update-in profile [:route 2 0] dissoc :region)
                     (update-in profile [:route 2 0] dissoc :training-use)]]
      (is (rejected? (resolve-with record invalid runtime))))))

(comment
  (provider))

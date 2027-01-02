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
   [ai.miniforge.llm.interface :as llm]
   [malli.core :as m])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private start (Instant/parse "2027-01-01T00:00:00Z"))

(def ^{:stratum 0} ^:private end (Instant/parse "2027-02-01T00:00:00Z"))

(def ^{:stratum 0} ^:private endpoint "https://proxy.example/v1/chat/completions")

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

(comment
  (provider))

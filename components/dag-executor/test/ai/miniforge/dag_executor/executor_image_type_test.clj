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
(ns ai.miniforge.dag-executor.executor-image-type-test
  "`prepare-docker-executor!`'s :image-type: a task image's key, never a
   sidecar's."
  (:require
   [ai.miniforge.dag-executor.executor :as sut]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} docker-only
  "`descriptor/runtime-info` with Docker available and nothing else."
  [d]
  (if (= :docker (descriptor/kind d))
    {:available? true :runtime-version "stub"}
    {:available? false :reason "stubbed unavailable"}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-sidecar-image-is-refused-as-a-tasks-image-type
  (testing "given :image-type :git-helper, a sidecar's image → :unknown-image-key, its message a string naming the
            key and the task images, its data the key, and no image is ensured"
    (doseq [ensure? [true false]]
      (let [ensured (atom [])]
        (with-redefs [descriptor/runtime-info docker-only
                      sut/ensure-image!       (fn [_ image-type] (swap! ensured conj image-type) (result/ok {}))]
          (let [r (sut/prepare-docker-executor! {:ensure-image? ensure? :image-type :git-helper})]
            (is (= :unknown-image-key (get-in r [:error :code])) (str "ensure? " ensure?))
            (is (string? (get-in r [:error :message])) (str "ensure? " ensure?))
            (is (every? #(str/includes? (str (get-in r [:error :message])) %) [":git-helper" ":minimal"]))
            (is (= :git-helper (get-in r [:error :data :key])))
            (is (= [] @ensured)))))))
  (testing "given :image-type :clojure → its image is ensured"
    (let [ensured (atom [])]
      (with-redefs [descriptor/runtime-info docker-only
                    sut/ensure-image!       (fn [_ image-type] (swap! ensured conj image-type) (result/ok {}))]
        (is (result/ok? (sut/prepare-docker-executor! {:image-type :clojure})))
        (is (= [:clojure] @ensured))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.executor-image-type-test))

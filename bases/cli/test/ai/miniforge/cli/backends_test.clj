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
(ns ai.miniforge.cli.backends-test
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.cli.backends.config :as backend-config]
   [ai.miniforge.cli.backends.status :as backend-status]))

;------------------------------------------------------------------------------ Layer 0

;; Resource-backed backend config
(deftest ^{:stratum 0} backend-specs-loaded-from-resource-test
  (testing "backend specs include opencode from resource config"
    (is (= "OpenCode" (get-in backend-config/backend-specs [:opencode :provider]))))

  (testing "current backend fallback comes from resource defaults"
    (is (= :opencode (backend-status/get-current-backend {}))))

  (testing "the backend the config names wins over the shipped default"
    (is (= :claude (backend-status/get-current-backend {:llm {:backend :claude}})))))

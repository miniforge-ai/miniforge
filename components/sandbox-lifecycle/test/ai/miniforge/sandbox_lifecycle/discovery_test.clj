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
(ns ai.miniforge.sandbox-lifecycle.discovery-test
  (:require
   [ai.miniforge.sandbox-lifecycle.interface.discovery :as discovery]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pins {:target "installation" :tenant "org" :operator "local-owner"})

(def ^{:stratum 0} offer
  {"apiVersion" "1.0" "sandboxEventVersions" ["2.0" "1.0"]
   "target" {"id" "installation" "mode" "local" "name" "Machine"}
   "tenant" {"id" "org" "name" "Example"}
   "operator" {"id" "local-owner" "name" "Operator"}
   "operations" ["catalog" "create" "status"] "isolationProfiles" ["shared-kernel"]})

(defn- ^{:stratum 0} encode [data]
  (.getBytes ^String (json/generate-string data) "UTF-8"))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} support-is-scoped
  (let [data (encode offer)
        check #(discovery/negotiate %1 %2 %3 (alength ^bytes data) data)]
    (is (= offer (check pins :create :isolation/shared-kernel)))
    (is (= offer (check pins :catalog nil)))
    (is (= offer (check pins :capabilities nil)))
    (is (= offer (check pins :status nil)))
    (is (nil? (discovery/negotiate pins :catalog nil (dec (alength ^bytes data)) data)))
    (doseq [invalid [nil (assoc pins :extra 1) (into (sorted-map) pins) (dissoc pins :target)
                     (assoc pins :target "Machine") (assoc pins :tenant "other") (assoc pins :operator "Operator")]]
      (is (nil? (check invalid :catalog nil))))
    (doseq [verb [:other/create "create" :reset nil :other/capabilities]]
      (is (nil? (check pins verb nil))))
    (doseq [profile [false :shared-kernel :isolation/dedicated-kernel "shared-kernel"]]
      (is (nil? (check pins :create profile))))))

(deftest ^{:stratum 1} closed-offer
  (let [check #(discovery/negotiate pins :capabilities nil 32768 %)
        empty-offer (assoc offer "operations" [] "isolationProfiles" [])]
    (is (= empty-offer (check (encode empty-offer))))
    (is (= offer (check (encode offer))))
    (is (nil? (discovery/negotiate pins :create nil 4096 (encode empty-offer))))
    (doseq [bad (concat (map #(dissoc offer %) (keys offer))
                        [(assoc offer "apiVersion" "2.0") (assoc offer "grants" [])
                         (assoc offer "sandboxEventVersions" ["1.1" "1.00"])
                         (assoc offer "sandboxEventVersions" ["1.0" "1.0"])
                         (assoc offer "sandboxEventVersions" [1 "1.0"])
                         (assoc offer "operations" ["create" "create"])
                         (assoc offer "operations" ["admin"]) (assoc offer "operations" "create")
                         (assoc offer "isolationProfiles" ["unknown"])
                         (assoc offer "isolationProfiles" ["shared-kernel" "shared-kernel"])
                         (assoc-in offer ["operator" "name"] (apply str (repeat 257 "x")))
                         (assoc-in offer ["operator" "id"] ["local-owner"])
                         (assoc-in offer ["operator" "bearer"] "secret")
                         (assoc-in offer ["target" "mode"] "remote")
                         (assoc-in offer ["operator" "name"] "x\u001b")
                         (assoc-in offer ["tenant" "name"] " ")])]
      (is (nil? (check (encode bad)))))
    (doseq [text [(str "{\"apiVersion\":\"2.0\"," (subs (json/generate-string offer) 1))
                  (str (json/generate-string offer) " {}") (apply str (repeat 20000 "["))]]
      (is (nil? (check (.getBytes ^String text "UTF-8")))))
    (is (nil? (check (byte-array [-1]))))))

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
(ns ai.miniforge.sandbox-admission.fixtures
  (:require
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.relation-checker.interface :as checker])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} tenant (random-uuid))

(def ^{:stratum 0} project (random-uuid))

(def ^{:stratum 0} person (random-uuid))

(def ^{:stratum 0} actor (random-uuid))

(def ^{:stratum 0} issuer "example.invalid")

(defn ^{:stratum 0} role [kind action]
  {:kind kind :includes #{} :deny #{} :own #{} :allow #{action}})

(defn ^{:stratum 0} with-journal [check]
  (let [dir (.toFile (Files/createTempDirectory "sandbox-create-" (make-array FileAttribute 0)))]
    (try
      (check #(ledger/journal-ledger (str dir)))
      (finally (doseq [f (reverse (file-seq dir))] (Files/delete (.toPath f)))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} principal
  {:principal/kind :human :principal/id actor :principal/tenant-id tenant :principal/display-name "Example"})

(def ^{:stratum 1} request
  {:key "orders_1" :version "1.0" :project project :plan-ref "orders"
   :plan-digest (apply str (repeat 64 "a")) :definition (random-uuid) :dataset (random-uuid)})

(def ^{:stratum 1} policy
  {:revision 1 :limits {:depth 1 :fan-out 8 :work 32}
   :sets {[:orders/create 1] (role :sandbox/project :sandbox/create)
          [:orders/plan 1] (role :sandbox/definition :sandbox/plan)
          [:orders/use 1] (role :sandbox/dataset :sandbox/use)
          [:orders/status 1] (assoc (role :sandbox/operation :sandbox/read) :allow #{} :own #{:sandbox/read})}
   :bindings (into {} (for [name ["create" "plan" "use" "status"]]
                        [[tenant issuer name] [{:project project :set [(keyword "orders" name) 1]}]]))})

(defn ^{:stratum 1} snapshot [names]
  {:tenant tenant :revision 1 :mapping-revision 1 :controllers {actor person}
   :assignments {[:tenant person] (set (map #(vector issuer %) names))}})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} context
  {:principal principal :session (random-uuid) :caller "operator"
   :checker (checker/activate policy) :snapshot (snapshot ["create" "plan" "use" "status"])})

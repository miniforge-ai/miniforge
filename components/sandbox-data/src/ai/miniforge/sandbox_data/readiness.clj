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
(ns ai.miniforge.sandbox-data.readiness
  "Confirm a fresh application read between two observations of the seeded revision."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-data.dataset :as dataset]
   [ai.miniforge.sandbox-data.storage :as storage]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import (java.io IOException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} answer?
  (let [plain? #(and (map? %) (not (record? %)) (not (sorted? %)))]
    (m/validator
     [:and [:fn plain?]
      [:map {:closed true}
       [:challenge :uuid] [:tenant :uuid] [:environment :uuid] [:revision pos-int?]
       [:orders [:vector {:max 1}
                 [:and [:fn plain?]
                  [:map {:closed true} [:order :int] [:customer :string] [:due :string]]]]]]])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} observed? [scope rows revision read!]
  (let [challenge (random-uuid)
        required (assoc (select-keys scope [:tenant :environment])
                        :revision revision :orders (storage/joined rows) :challenge challenge)
        actual (read! challenge)]
    (and (answer? actual) (= required actual))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verify! [db scope {:keys [fingerprint rows]} revision read!]
  (try+
    (if (and (= fingerprint (:fingerprint scope))
             (storage/at-baseline? db scope revision rows)
             (observed? scope rows revision read!)
             (storage/at-baseline? db scope revision rows))
      {:ledger/revision revision :fingerprint fingerprint}
      (dataset/unavailable))
    (catch IOException failure
      (let [cause (cleanup/fatal-cause failure)]
        (cond
          (instance? Error cause) (throw cause)
          (instance? InterruptedException cause) (.interrupt (Thread/currentThread)))
        (dataset/unavailable)))))

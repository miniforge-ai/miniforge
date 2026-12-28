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
(ns ai.miniforge.sandbox-admin.settings
  "How often pages refresh, how long a refresh may take, how old a reading may
   be, how large a form, and how long a preview lasts. The shipped values are
   in `portal.edn`; a deployment may override any of them."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Minutes "How long a preview can last: at most a year." [:int {:min 1 :max 525600}])

(def ^{:private true :stratum 0} defaults
  (delay (:sandbox-admin/settings (edn/read-string (slurp (io/resource "config/sandbox-admin/portal.edn"))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Settings
  "A refresh waits at most a day: a browser timer longer than 24 days overflows
   and fires at once, over and over. The default preview must fit the longest."
  (let [seconds [:int {:min 1 :max 86400}]]
    [:and
     [:map {:closed true}
      [:refresh/pending-seconds seconds]
      [:refresh/settled-seconds seconds]
      [:refresh/timeout-ms [:int {:min 1 :max 86400000}]]
      [:observation/stale-after-seconds seconds]
      [:form/max-bytes [:int {:min 1024 :max 1048576}]]
      [:preview/default-minutes Minutes]
      [:preview/max-minutes Minutes]]
     [:fn (fn [{:preview/keys [default-minutes max-minutes]}] (<= default-minutes max-minutes))]]))

(defn ^{:stratum 1} resolved
  "The shipped settings with `overrides` over them."
  [overrides]
  (merge @defaults overrides))

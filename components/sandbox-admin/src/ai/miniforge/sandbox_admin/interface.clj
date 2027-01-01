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
(ns ai.miniforge.sandbox-admin.interface
  "API surface class 2: the Sandbox admin portal as a Ring handler over the v1
   Sandbox API (N5 Sandbox delta). It holds no authority: every page asks the
   service, which decides what this caller may see and do."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-admin.handler :as handler]
   [ai.miniforge.sandbox-admin.preview :as preview]
   [ai.miniforge.sandbox-admin.settings :as settings]
   [ai.miniforge.sandbox-admin.text :refer [t]]
   [malli.core :as m])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Options
  [:map {:closed true}
   [:origin [:re preview/browser-origin]]
   [:authenticate fn?]
   [:clock {:optional true} fn?]
   [:new-key {:optional true} fn?]
   [:settings {:optional true} map?]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} handler
  "The portal's Ring handler, or an invalid-input anomaly.
   `:origin` is the address browsers use; any other Host or Origin is refused.
   `(authenticate request)` returns nil, or this caller's session:
   `:csrf-token`, a secret held only by the session, and `:request!`, which
   sends `{:method :path :headers :body}` to the v1 API with the caller's own
   credentials and returns `{:status :body}`, the body as keyword-keyed data,
   or an anomaly when there was no reply. Credentials stay behind that port.
   Optional `:preview-grants` maps [environment-id preview-id] to a
   dedicated HTTPS origin. Supply only fresh grants verified for the
   current target, tenant and operator on this request. The preview
   service must check audience, expiry and withdrawal on every visit.
   Keep all credentials out of URLs. Omit grants to disable links.
   `:settings` overrides values of `config/sandbox-admin/portal.edn`."
  [options]
  (if (and (m/validate Options options) (m/validate settings/Settings (settings/resolved (:settings options))))
    (handler/handler (merge {:clock #(Instant/now) :new-key #(str (random-uuid))} (update options :settings settings/resolved)))
    (anomaly/anomaly :invalid-input (t :problem/invalid) {})))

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
   [ai.miniforge.sandbox-admin.settings :as settings]
   [ai.miniforge.sandbox-admin.text :refer [t]]
   [malli.core :as m])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} browser-origin
  "An origin as a browser writes it, because the handler compares it with the
   Host and Origin headers as text: a lower-case host name, an IPv4 address or
   the IPv6 loopback, and no port when it is the scheme's default. Any other
   IPv6 address needs a host name: it has many spellings, and browsers send one."
  (let [octet "(?:25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])"
        ipv4  (str octet "(?:\\." octet "){3}")
        names "(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)*[a-z](?:[a-z0-9-]*[a-z0-9])?"
        port  "(?:6553[0-5]|655[0-2][0-9]|65[0-4][0-9]{2}|6[0-4][0-9]{3}|[1-5][0-9]{4}|[1-9][0-9]{0,3})"]
    (re-pattern (str "\\A(?!http://.*:80\\z|https://.*:443\\z)https?://(?:" ipv4 "|\\[::1\\]|" names ")(?::" port ")?\\z"))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Options
  [:map {:closed true}
   [:origin [:re browser-origin]]
   [:authenticate fn?]
   [:clock {:optional true} fn?]
   [:new-key {:optional true} fn?]
   [:settings {:optional true} map?]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} handler
  "The portal's Ring handler, or an invalid-input anomaly.
   `:origin` is the address browsers use; any other Host or Origin is refused.
   `(authenticate request)` returns nil, or this caller's session:
   `:csrf-token`, a secret held only by the session, and `:request!`, which
   sends `{:method :path :headers :body}` to the v1 API with the caller's own
   credentials and returns `{:status :body}`, the body as keyword-keyed data,
   or an anomaly when there was no reply. Credentials stay behind that port.
   `:settings` overrides values of `config/sandbox-admin/portal.edn`."
  [options]
  (if (and (m/validate Options options) (m/validate settings/Settings (settings/resolved (:settings options))))
    (handler/handler (merge {:clock #(Instant/now) :new-key #(str (random-uuid))} (update options :settings settings/resolved)))
    (anomaly/anomaly :invalid-input (t :problem/invalid) {})))

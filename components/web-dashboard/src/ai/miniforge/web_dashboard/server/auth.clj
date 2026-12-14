;; Copyright 2025 miniforge.ai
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
(ns ai.miniforge.web-dashboard.server.auth
  "Dashboard-local authentication and session management."
  (:require
   [clojure.string :as str]
   [cheshire.core :as json]
   [ai.miniforge.web-dashboard.config :as dashboard-config]
   [ai.miniforge.web-dashboard.server.filters :as filters]
   [ai.miniforge.web-dashboard.server.responses :as responses]
   [ai.miniforge.web-dashboard.views.auth :as auth-views]))

;------------------------------------------------------------------------------ Layer 0

;; Pure helpers
(def ^{:stratum 0} ^:private defaults dashboard-config/defaults)

(defn- ^{:stratum 0} utf8-bytes
  [value]
  (.getBytes (str (or value "")) "UTF-8"))

(defn- ^{:stratum 0} env-auth-config
  []
  (let [username (System/getenv "MINIFORGE_WEB_USERNAME")
        password (System/getenv "MINIFORGE_WEB_PASSWORD")]
    (when (and (seq username) (seq password))
      {:users [{:username username
                :password password
                :role :operator}]})))

(defn- ^{:stratum 0} normalize-user-entry
  [[username config]]
  (let [entry (if (map? config) config {:password config})
        uname (get entry :username username)]
    (when (and (seq uname) (seq (:password entry)))
      [uname {:username uname
              :password (:password entry)
              :display-name (get entry :display-name uname)
              :role (get entry :role :operator)}])))

(defn ^{:stratum 0} parse-cookie-header
  "Parse a Cookie header into a string-keyed map."
  [cookie-header]
  (if (str/blank? cookie-header)
    {}
    (reduce (fn [acc cookie-part]
              (let [[raw-name raw-value] (str/split cookie-part #"=" 2)
                    name (some-> raw-name str/trim)
                    value (some-> raw-value str/trim)]
                (if (seq name)
                  (assoc acc name (or value ""))
                  acc)))
            {}
            (str/split cookie-header #";"))))

(defn- ^{:stratum 0} safe-return-to
  "`value` when it is a path on this server, else \"/\". Browsers read a
   backslash as a slash and drop tabs and newlines from a URL, so `/\\x`
   or `/<tab>/x` would leave the site like `//x`: any backslash or
   control character makes the path unsafe."
  [value]
  (let [path (or value "/")]
    (if (and (string? path)
             (str/starts-with? path "/")
             (not (str/starts-with? path "//"))
             (not (str/includes? path "\\"))
             (not (re-find #"[\x00-\x1f\x7f]" path)))
      path
      "/")))

(defn- ^{:stratum 0} url-path
  "The path and query of `url`, or nil when it does not parse. Only the
   path is kept, so a return-to built from it stays on this server."
  [url]
  (try
    (let [uri (java.net.URI. url)]
      (str (.getRawPath uri)
           (when-let [query (.getRawQuery uri)] (str "?" query))))
    (catch Exception _ nil)))

(defn- ^{:stratum 0} redirect-response
  [location & [headers]]
  {:status 302
   :headers (merge {"Location" location} headers)
   :body ""})

(defn- ^{:stratum 0} secure-cookie?
  "True when the session cookie must carry the Secure flag: the dashboard
   is bound to a public address (`:public-bind?`, set at startup) and the
   request reached it over TLS. http-kit does not terminate TLS, so a
   public bind sits behind a TLS proxy; its X-Forwarded-Proto counts only
   when the dashboard is configured to trust it (`:trust-proxy?`)."
  [{:keys [public-bind? trust-proxy?]} req]
  (boolean (and public-bind?
                (or (= :https (:scheme req))
                    (and trust-proxy?
                         (= "https" (str/lower-case
                                     (str/trim (str (get-in req [:headers "x-forwarded-proto"]))))))))))

(defn- ^{:stratum 0} session-cookie-value
  [{:keys [cookie-name session-ttl-ms]} token secure?]
  (str cookie-name "=" token
       "; Path=/; HttpOnly; SameSite=Lax; Max-Age=" (quot session-ttl-ms 1000)
       (when secure? "; Secure")))

(defn- ^{:stratum 0} clear-cookie-value
  [{:keys [cookie-name]} secure?]
  (str cookie-name "=deleted; Path=/; HttpOnly; SameSite=Lax; Max-Age=0"
       (when secure? "; Secure")))

(defn ^{:stratum 0} enabled?
  "True when dashboard login is configured."
  [auth-state]
  (boolean (:enabled? auth-state)))

(defn ^{:stratum 0} public-request?
  "Requests that must stay available without a browser session."
  [{:keys [uri request-method]}]
  (or (= uri "/health")
      (and (= uri "/login") (#{:get :post} request-method))
      (and (= uri "/logout") (= :post request-method))
      (= uri "/ws/events")
      (and (= uri "/api/events/ingest") (= :post request-method))
      (and (= uri "/api/control-plane/agents/register") (= :post request-method))
      (and (.startsWith uri "/api/control-plane/agents/")
           (.endsWith uri "/heartbeat")
           (= :post request-method))
      (.startsWith uri "/css/")
      (.startsWith uri "/js/")
      (.startsWith uri "/img/")))

(def ^{:stratum 0} ^:private mutating-methods
  "HTTP methods that change server state. The dashboard's every write
   route answers one of these; read-only views use GET/HEAD."
  #{:post :put :patch :delete})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} default-cookie-name (:session-cookie-name defaults))

(def ^{:stratum 1} default-session-ttl-ms (:session-ttl-ms defaults))

(defn- ^{:stratum 1} constant-time=
  [left right]
  (java.security.MessageDigest/isEqual (utf8-bytes left) (utf8-bytes right)))

(defn- ^{:stratum 1} normalize-users
  [auth-config]
  (let [users (:users auth-config)]
    (cond
      (and (seq (:username auth-config)) (seq (:password auth-config)))
      {(str (:username auth-config))
       {:username (str (:username auth-config))
        :password (:password auth-config)
        :display-name (or (:display-name auth-config) (str (:username auth-config)))
        :role (get auth-config :role :operator)}}

      (map? users)
      (into {}
            (keep normalize-user-entry)
            users)

      (sequential? users)
      (into {}
            (keep (fn [entry]
                    (when (and (map? entry) (seq (:username entry)) (seq (:password entry)))
                      [(:username entry)
                       {:username (:username entry)
                        :password (:password entry)
                        :display-name (or (:display-name entry) (:username entry))
                        :role (get entry :role :operator)}])))
            users)

      :else
      {})))

(defn- ^{:stratum 1} login-page-response
  [{:keys [error username return-to status]}]
  (assoc (responses/html-response
          (auth-views/login-view {:error error
                                  :username username
                                  :return-to (safe-return-to return-to)}))
         :status (or status 200)))

(defn ^{:stratum 1} mutating-request?
  "True for state-changing requests that must carry an authenticated
   operator session regardless of the global browse-auth toggle
   (issue #1460). A request mutates when it uses a non-idempotent HTTP
   method and is not one of the intentionally public machine/login
   endpoints (event ingest, agent register/heartbeat, login/logout).
   Read-only GET/HEAD views are never mutating, so browsing a no-auth
   dashboard stays open; only the controls need identity."
  [{:keys [request-method] :as req}]
  (and (contains? mutating-methods request-method)
       (not (public-request? req))))

(defn ^{:stratum 1} current-session
  "Return the current valid session map from the request cookie."
  [auth-state req]
  (when (enabled? auth-state)
    (let [token (get (parse-cookie-header (get-in req [:headers "cookie"]))
                     (:cookie-name auth-state))
          session (get @(:sessions auth-state) token)
          now (System/currentTimeMillis)]
      (when session
        (if (< (- now (:last-seen-at session)) (:session-ttl-ms auth-state))
          (let [updated (assoc session :last-seen-at now)]
            (swap! (:sessions auth-state) assoc token updated)
            updated)
          (do
            (swap! (:sessions auth-state) dissoc token)
            nil))))))

(defn ^{:stratum 1} clear-session!
  "Delete any session referenced by the request cookie."
  [auth-state req]
  (when (enabled? auth-state)
    (when-let [token (get (parse-cookie-header (get-in req [:headers "cookie"]))
                          (:cookie-name auth-state))]
      (swap! (:sessions auth-state) dissoc token))))

(defn ^{:stratum 1} unauthorized-response
  "Return an auth challenge response for the current request.
   A page load returns to that page after sign-in. Any other request (an
   API call, a POST, the socket) returns to the page that made it, named
   by htmx's HX-Current-URL or the Referer, or else to /. The request's
   own URI would send the browser to an API endpoint, often POST-only."
  [_auth-state req]
  (let [page? (and (= :get (:request-method req))
                   (not (.startsWith (:uri req) "/api/"))
                   (not= (:uri req) "/ws"))
        return-to (safe-return-to
                   (if page?
                     (str (:uri req)
                          (when-let [qs (:query-string req)]
                            (when (seq qs) (str "?" qs))))
                     (some #(some-> % url-path)
                           [(get-in req [:headers "hx-current-url"])
                            (get-in req [:headers "referer"])])))]
    (if page?
      (redirect-response (str "/login?return-to="
                              (java.net.URLEncoder/encode return-to "UTF-8")))
      {:status 401
       :headers {"Content-Type" "application/json"
                 "HX-Redirect" (str "/login?return-to="
                                    (java.net.URLEncoder/encode return-to "UTF-8"))}
       :body (json/generate-string {:error "authentication-required"})})))

;------------------------------------------------------------------------------ Layer 2

;; State and session lifecycle
(defn ^{:stratum 2} build-auth-state
  "Normalize dashboard auth config.

   Supported inputs:
   - {:username \"admin\" :password \"secret\"}
   - {:users {\"admin\" {:password \"secret\"}}}
   - {:users [{:username \"admin\" :password \"secret\" :role :operator}]}

   Falls back to MINIFORGE_WEB_USERNAME / MINIFORGE_WEB_PASSWORD when unset."
  [auth-config]
  (let [raw-config (or auth-config (env-auth-config) {})
        users (normalize-users raw-config)]
    {:enabled? (boolean (seq users))
     :cookie-name (or (:cookie-name raw-config) default-cookie-name)
     :session-ttl-ms (or (:session-ttl-ms raw-config) default-session-ttl-ms)
     :users users
     :sessions (atom {})}))

(defn ^{:stratum 2} authenticate!
  "Authenticate credentials and create a session when valid."
  [auth-state username password]
  (when (enabled? auth-state)
    (when-let [user (get (:users auth-state) username)]
      (when (constant-time= password (:password user))
        (let [now (System/currentTimeMillis)
              token (str (random-uuid))
              session {:token token
                       :username (:username user)
                       :display-name (:display-name user)
                       :role (:role user)
                       :created-at now
                       :last-seen-at now}]
          (swap! (:sessions auth-state) assoc token session)
          session)))))

;; Request handling
(defn ^{:stratum 2} handle-login-page
  "Serve the login page or redirect an already authenticated user."
  [auth-state req]
  (if-not (enabled? auth-state)
    (redirect-response "/")
    (if (current-session auth-state req)
      (redirect-response "/")
      (login-page-response {:return-to (get (filters/query-string->params (:query-string req))
                                            "return-to"
                                            "/")}))))

(defn ^{:stratum 2} handle-logout
  "Clear the current session and redirect to the login page."
  [auth-state req]
  (clear-session! auth-state req)
  (redirect-response "/login"
                     {"Set-Cookie" (clear-cookie-value auth-state (secure-cookie? auth-state req))}))

(defn ^{:stratum 2} control-unauthorized-response
  "Auth challenge for a state-mutating request that arrived without a
   session (issue #1460). When browse-auth is enabled this is the same
   challenge browsing gets — a redirect / HX-Redirect to the login page,
   so an operator can sign in. When browse-auth is disabled there is no
   login page to send anyone to, so return a plain JSON 401 that names
   the remedy: configure operator credentials. Read-only views stay
   open in both modes; only mutations reach here."
  [auth-state req]
  (if (enabled? auth-state)
    (unauthorized-response auth-state req)
    {:status 401
     :headers {"Content-Type" "application/json"}
     :body (json/generate-string
            {:error "authentication-required"
             :message (str "Control actions require an authenticated operator "
                           "session. Set MINIFORGE_WEB_USERNAME and "
                           "MINIFORGE_WEB_PASSWORD (or configure a :users list) "
                           "to enable operator login.")})}))

;------------------------------------------------------------------------------ Layer 3

(defn ^{:stratum 3} handle-login-submit
  "Process login form submission."
  [auth-state req]
  (let [params (filters/query-string->params (slurp (:body req)))
        username (get params "username")
        password (get params "password")
        return-to (safe-return-to (get params "return-to"))]
    (if-not (enabled? auth-state)
      (redirect-response "/")
      (if-let [session (authenticate! auth-state username password)]
        (redirect-response return-to
                           {"Set-Cookie" (session-cookie-value auth-state (:token session)
                                                               (secure-cookie? auth-state req))})
        (login-page-response {:status 401
                              :error "Invalid username or password."
                              :username username
                              :return-to return-to})))))

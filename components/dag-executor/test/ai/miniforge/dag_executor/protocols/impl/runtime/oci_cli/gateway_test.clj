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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-test
  "The model gateway's launch plan (N11-delta-2 §5.8): refusals, token,
   capsule env, sidecar argv and the gateway's stdout."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.env :as oci-env]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway :as gateway]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch :as launch]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as process]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.model-gateway.interface :as model-gateway]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fake-value
  "A visibly fake API key."
  "sk-ant-api03-FAKE-TEST-VALUE-notarealkey0notarealkey0")

(def ^{:stratum 0} declaration
  {:credential-env "ANTHROPIC_API_KEY" :token-env "ANTHROPIC_AUTH_TOKEN"
   :base-url-env "ANTHROPIC_BASE_URL" :upstream "https://api.anthropic.com"})

(def ^{:stratum 0} names #{"ANTHROPIC_API_KEY" "CLAUDE_CODE_OAUTH_TOKEN"})

(defn- ^{:stratum 0} code [r] (get-in r [:error :code]))

(deftest ^{:stratum 0} test-the-token-is-256-bits-of-base64url
  (let [tokens (repeatedly 50 gateway/new-token)]
    (is (every? #(re-matches #"[A-Za-z0-9_-]{43}" %) tokens))
    (is (= 50 (count (set tokens))))))

(deftest ^{:stratum 0} test-the-sidecar-argv-holds-no-secret-and-is-hardened
  (let [argv (gateway/sidecar-run-args (descriptor/make-descriptor {:runtime-kind :podman})
                                       "sha256:0123" "sc" ["net"] "attempt-1" "/h")]
    (is (= ["run" "-d" "--pull=never" "--name" "sc" "--label" "ai.miniforge.launch-attempt=attempt-1"
            "--network" "net"]
           (subvec argv 0 9)))
    (is (every? (set argv) ["--cap-drop=ALL" "--read-only" "--security-opt=no-new-privileges" "--user"]))
    (is (some #{"/h:/opt/miniforge-gateway:ro"} argv))
    (is (some #{"--http-proxy=false"} argv))
    (is (some #{"--read-only-tmpfs=false"} argv))
    (is (some #{"/run/miniforge-gateway:mode=0700,U,noexec,nosuid,nodev,size=1m"} argv))
    (is (= 1 (count (filter #{"--tmpfs"} argv))) "one tmpfs")
    (is (= 1 (count (filter #{"--mount" "-v" "--volume"} argv))) "one bind")
    (is (not-any? #{"-e" "--env-file"} argv))
    (is (= ["sha256:0123" "bb" "-cp" "/opt/miniforge-gateway/src" "-m" "ai.miniforge.model-gateway.main"
            "/opt/miniforge-gateway/config.edn"]
           (subvec argv (- (count argv) 7)))))
  (testing "given sidecar sc → stdin goes to an owner-only temp file in the tmpfs, then is renamed into place"
    (is (= ["exec" "-i" "sc" "sh" "-c"
            (str "umask 077 && cat > /run/miniforge-gateway/secret.tmp"
                 " && mv /run/miniforge-gateway/secret.tmp /run/miniforge-gateway/secret.edn")]
           (gateway/deliver-args "sc")))))

(deftest ^{:stratum 0} test-no-proxy-keeps-what-it-had-and-gains-the-gateway
  (is (= "sc" (oci-env/merge-no-proxy nil ["sc"])))
  (is (= "sc" (oci-env/merge-no-proxy "" ["sc"])))
  (is (= "localhost,.corp.example.test,sc,10.89.0.2"
         (oci-env/merge-no-proxy "localhost, .corp.example.test,,sc" ["sc" "10.89.0.2"]))))

(deftest ^{:stratum 0} test-the-gateway-stdout-gives-readiness-and-evidence-only-once-drained
  (let [ready   "{:model-gateway/ready true, :port 8790}\n"
        line    "{:route \"POST /v1/messages\", :status 200, :reason nil, :ms 421}\n"
        drained (fn [n] (str "{:model-gateway/drained true, :model-gateway/requests " n "}\n"))]
    (is (gateway/ready? (str ready line)))
    (is (not (gateway/ready? "")))
    (is (= {:evidence/model-gateway [{:route "POST /v1/messages" :status 200 :reason nil :ms 421}]}
           (gateway/evidence (str ready line "not edn {\n" (drained 1)))))
    (is (= {:evidence/model-gateway []} (gateway/evidence (str ready (drained 0)))))
    (doseq [out ["" ready (str ready line) (str ready (drained 1) line)
                 (str ready line (drained 1) "not edn {\n") (str ready line (drained 1) ready)]]
      (is (= {:evidence/model-gateway-unavailable {:reason :not-drained}} (gateway/evidence out)) (pr-str out)))
    (testing "given a blank line after the drained line → not drained, as for any other line after it"
      (doseq [out [(str ready (drained 0) "\n") (str ready line (drained 1) "\r\n\n") (str ready (drained 0) "\n\n")]]
        (is (= {:evidence/model-gateway-unavailable {:reason :not-drained}} (gateway/evidence out)) (pr-str out))))
    (is (= {:evidence/model-gateway-unavailable {:reason :count-mismatch :requests 2 :lines 1}}
           (gateway/evidence (str ready line (drained 2))))
        "a count above the lines read")
    (is (= {:evidence/model-gateway-unavailable {:reason :count-mismatch :requests 1 :lines 2}}
           (gateway/evidence (str ready line line (drained 1))))
        "a count below the lines read")
    (testing "given a drained line with a request line after it on the same line → not drained"
      (is (= {:evidence/model-gateway-unavailable {:reason :not-drained}}
             (gateway/evidence (str ready line (str/trim-newline (drained 1)) line)))))
    (testing "given two request lines on one line before a drained count of 2 → neither is read, so the count does not match"
      (is (= {:evidence/model-gateway-unavailable {:reason :count-mismatch :requests 2 :lines 0}}
             (gateway/evidence (str ready (str/trim-newline line) line (drained 2))))))
    (testing "given an earlier drained line, no request line, and a drained count of 1 → the earlier one is not a request line, so the count does not match"
      (is (= {:evidence/model-gateway-unavailable {:reason :count-mismatch :requests 1 :lines 0}}
             (gateway/evidence (str ready (drained 0) (drained 1))))))
    (testing "given an earlier drained line, one request line, and a drained count of 1 → that request line only"
      (is (= {:evidence/model-gateway [{:route "POST /v1/messages" :status 200 :reason nil :ms 421}]}
             (gateway/evidence (str ready (drained 0) line (drained 1))))))
    (testing "given a lifetime line before the drained line, as the gateway prints both → it is not a request line, so the lines are whole"
      (let [ended    "#:model-gateway{:lifetime-ended true}\n"
            drained' (fn [n] (str "#:model-gateway{:drained true, :requests " n "}\n"))]
        (is (= {:evidence/model-gateway []} (gateway/evidence (str ready ended (drained' 0)))))
        (is (= {:evidence/model-gateway [{:route "POST /v1/messages" :status 200 :reason nil :ms 421}]}
               (gateway/evidence (str ready line ended (drained' 1)))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} resolve-with
  ([process-env] (resolve-with {} process-env))
  ([env-config process-env]
   (gateway/resolve-gateway :claude declaration names env-config process-env)))

(deftest ^{:stratum 1} test-the-launch-plan-holds-the-token-and-no-credential
  (let [capsule  {"ANTHROPIC_BASE_URL" "http://sc:8790" "ANTHROPIC_AUTH_TOKEN" "TOKEN"}
        launch   {:agent-backend :claude
                  :env {"ANTHROPIC_API_KEY" fake-value "CLAUDE_CODE_OAUTH_TOKEN" fake-value
                        "ANTHROPIC_BASE_URL" "https://elsewhere.example.test" "LANG" "C.UTF-8"}
                  :model-gateway/credential-names names
                  :model-gateway/capsule-env capsule
                  :model-gateway/no-proxy ["sc"]}
        image    {"ANTHROPIC_API_KEY" "from-image" "JAVA_HOME" "/opt/java" "no_proxy" "corp.example.test"}]
    (doseq [level [:untrusted :trusted :privileged]
            :let [env (:env (launch/build-launch-plan "sha256:0" (assoc launch :trust-level level) image))]]
      (testing (str "given a " level " plan → the token and the gateway URL, no credential,"
                    " the image's value blanked")
        (is (= "TOKEN" (get env "ANTHROPIC_AUTH_TOKEN")))
        (is (= "http://sc:8790" (get env "ANTHROPIC_BASE_URL")))
        (is (= "" (get env "ANTHROPIC_API_KEY")) "the image's value is blanked")
        (is (not (contains? env "CLAUDE_CODE_OAUTH_TOKEN")))
        (is (= "C.UTF-8" (get env "LANG")))
        (is (= "sc" (get env "NO_PROXY")) "the gateway is never proxied")
        ;; An untrusted capsule's proxy variables are blanked, so it keeps
        ;; nothing of the image's; a trusted one keeps the image's entry.
        (is (= (if (= :untrusted level) "sc" "corp.example.test,sc") (get env "no_proxy")))
        (is (not (str/includes? (pr-str env) "FAKE-TEST-VALUE")))))
    (testing "given the runtime's own NO_PROXY → it is kept, except under an untrusted plan"
      (doseq [level [:untrusted :trusted :privileged]
              :let [runtime {"NO_PROXY" "localhost,.corp" "no_proxy" "localhost"}
                    env     (:env (launch/build-launch-plan
                                   "sha256:0"
                                   (assoc launch :trust-level level :model-gateway/runtime-no-proxy runtime)
                                   image))]]
        (is (= (if (= :untrusted level) "sc" "localhost,.corp,sc") (get env "NO_PROXY")) (str level))
        (is (= (if (= :untrusted level) "sc" "corp.example.test,localhost,sc") (get env "no_proxy"))
            (str level))))))

(deftest ^{:stratum 1} test-a-provider-selector-in-the-capsule-env-is-refused
  (let [providers ["CLAUDE_CODE_USE_BEDROCK" "CLAUDE_CODE_USE_GATEWAY"]
        gate      (fn [level launch-env image-env]
                    (launch/security-gate-check (descriptor/make-descriptor {:runtime-kind :podman})
                                                "docker.io/miniforge/task-runner:latest"
                                                {:agent-backend :claude :trust-level level :env launch-env
                                                 :env-passthrough ["CLAUDE_CODE_USE_GATEWAY"]
                                                 :model-gateway/credential-names names
                                                 :model-gateway/provider-env providers}
                                                (constantly (str "sha256:" (apply str (repeat 64 "a"))))
                                                (constantly image-env)))]
    (doseq [level [:untrusted :trusted :privileged]]
      (testing (str "given a provider variable in the image's ENV at " level " → refused, naming it")
        (let [r (gate level {} {"CLAUDE_CODE_USE_BEDROCK" "1"})]
          (is (= :egress/provider-mode-unsupported (code r)))
          (is (= {:variable "CLAUDE_CODE_USE_BEDROCK"} (get-in r [:error :data])))
          (is (str/includes? (get-in r [:error :message]) "CLAUDE_CODE_USE_BEDROCK")))))
    (testing "given a provider variable passed through, even under an untrusted plan → refused, naming it"
      (is (= {:variable "CLAUDE_CODE_USE_GATEWAY"}
             (get-in (gate :untrusted {"CLAUDE_CODE_USE_GATEWAY" "true"} {}) [:error :data]))))
    (testing "given a provider variable in a trusted launch env → refused, naming it"
      (is (= {:variable "CLAUDE_CODE_USE_BEDROCK"}
             (get-in (gate :trusted {"CLAUDE_CODE_USE_BEDROCK" "1"} {}) [:error :data]))))
    (testing "given a provider variable blank, or blanked by the launch over the image's value → the launch proceeds"
      (is (result/ok? (gate :trusted {"CLAUDE_CODE_USE_BEDROCK" " "} {})))
      (is (result/ok? (gate :trusted {"CLAUDE_CODE_USE_BEDROCK" ""} {"CLAUDE_CODE_USE_BEDROCK" "1"}))))))

(deftest ^{:stratum 1} test-a-gateway-launch-with-an-unreadable-image-env-is-refused
  (doseq [level [:trusted :privileged]]
    (let [r (launch/security-gate-check (descriptor/make-descriptor {:runtime-kind :podman})
                                        "docker.io/miniforge/task-runner:latest"
                                        {:agent-backend :claude :trust-level level
                                         :model-gateway/credential-names names}
                                        (constantly (str "sha256:" (apply str (repeat 64 "a"))))
                                        (constantly nil))]
      (is (= :security-policy-violation (code r)) (str level))
      (is (str/includes? (get-in r [:error :message]) "cannot blank a credential") (str level)))))

(deftest ^{:stratum 1} test-a-declared-drain-time-past-the-gateways-bound-is-refused
  (let [resolve (fn [drain] (gateway/resolve-gateway :claude (assoc declaration :drain-ms drain)
                                                     names {} {"ANTHROPIC_API_KEY" fake-value}))]
    (testing "given a declared :drain-ms at the gateway's bound → resolved, the drain time kept"
      (is (= model-gateway/max-drain-ms (get-in (resolve model-gateway/max-drain-ms) [:data :declaration :drain-ms]))))
    (testing "given a declared :drain-ms one past the bound, or Long/MAX_VALUE → refused, naming the backend and the bound"
      (doseq [drain [(inc model-gateway/max-drain-ms) Long/MAX_VALUE]]
        (let [r (resolve drain)]
          (is (= :egress/gateway-drain-invalid (code r)) (str drain))
          (is (str/includes? (get-in r [:error :message]) "claude") (str drain))
          (is (str/includes? (get-in r [:error :message]) "2147483647") (str drain))
          (is (not (str/includes? (pr-str r) "FAKE-TEST-VALUE")) (str drain))))))
  (testing "given the bound as the drain time → a stop grace in whole seconds that fits 32 bits"
    (is (= 2147485 (gateway/stop-grace-s model-gateway/max-drain-ms)))
    (is (<= (gateway/stop-grace-s model-gateway/max-drain-ms) Integer/MAX_VALUE))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-served-credential-resolves-without-printing-its-value
  (let [r (resolve-with {"ANTHROPIC_API_KEY" fake-value})]
    (is (result/ok? r))
    (is (= fake-value ((get-in r [:data :value]))))
    (is (= "https://api.anthropic.com" (get-in r [:data :upstream])))
    (is (not (str/includes? (pr-str r) "FAKE-TEST-VALUE")))))

(deftest ^{:stratum 2} test-the-launch-env-counts-only-under-a-trusted-plan
  (let [env {:env {:ANTHROPIC_API_KEY fake-value}}]
    (is (= :egress/credential-not-substitutable (code (resolve-with env {}))))
    (is (result/ok? (resolve-with (assoc env :trust-level :trusted) {})))))

(deftest ^{:stratum 2} test-refusals-name-the-variable-never-the-value
  (testing "given no declaration → not substitutable, naming the backend"
    (let [r (gateway/resolve-gateway :codex nil #{"OPENAI_API_KEY"} {} {"OPENAI_API_KEY" fake-value})]
      (is (= :egress/credential-not-substitutable (code r)))
      (is (str/includes? (get-in r [:error :message]) "codex"))))
  (testing "given only another of the backend's credentials set → not substitutable, naming it"
    (let [r (resolve-with {"CLAUDE_CODE_OAUTH_TOKEN" fake-value})]
      (is (= :egress/credential-not-substitutable (code r)))
      (is (str/includes? (get-in r [:error :message]) "CLAUDE_CODE_OAUTH_TOKEN"))))
  (testing "given no value → not substitutable"
    (is (= :egress/credential-not-substitutable (code (resolve-with {"ANTHROPIC_API_KEY" " "})))))
  (testing "given a value outside the character set → refused"
    (is (= :egress/credential-charset (code (resolve-with {"ANTHROPIC_API_KEY" (str fake-value "\n")}))))
    (is (= :egress/credential-charset (code (resolve-with {"ANTHROPIC_API_KEY" (str fake-value "+/=")})))))
  (testing "given a value shorter than 16 bytes → refused, naming the variable, not the value"
    (let [r (resolve-with {"ANTHROPIC_API_KEY" "sk-ant-short"})]
      (is (= :egress/credential-too-short (code r)))
      (is (str/includes? (get-in r [:error :message]) "ANTHROPIC_API_KEY"))
      (is (not (str/includes? (pr-str r) "sk-ant-short")))))
  (testing "given an upstream override that is not an https URL with a host, or has a query or fragment → refused"
    (doseq [url ["http://localhost:4000" "https:///missing-host" "https://exa mple.test" "https:"
                 "https://gw.example.test?tenant=a" "https://gw.example.test#frag"
                 "https://gw.example.test?" "https://gw.example.test#"]]
      (is (= :egress/gateway-upstream-invalid
             (code (resolve-with {"ANTHROPIC_API_KEY" fake-value "ANTHROPIC_BASE_URL" url})))
          url)))
  (testing "given an upstream override with userinfo, a lone user or an empty one → refused, naming the variable only"
    (doseq [url ["https://FAKE-USER:FAKE-PASS@gw.example.test" "https://FAKE-USER@gw.example.test/anthropic"
                 "https://@gw.example.test"]]
      (let [r (resolve-with {"ANTHROPIC_API_KEY" fake-value "ANTHROPIC_BASE_URL" url})]
        (is (= :egress/gateway-upstream-invalid (code r)) url)
        (is (str/includes? (get-in r [:error :message]) "ANTHROPIC_BASE_URL") url)
        (is (not (str/includes? (pr-str r) "gw.example.test")) url)
        (is (not (str/includes? (pr-str r) "FAKE-USER")) url))))
  (testing "given an upstream override whose port is 0 or above 65535 → refused"
    (doseq [url ["https://gw.example.test:0" "https://gw.example.test:99999/anthropic"]]
      (is (= :egress/gateway-upstream-invalid
             (code (resolve-with {"ANTHROPIC_API_KEY" fake-value "ANTHROPIC_BASE_URL" url})))
          url)))
  (doseq [r [(resolve-with {"CLAUDE_CODE_OAUTH_TOKEN" fake-value})
             (resolve-with {"ANTHROPIC_API_KEY" (str fake-value "+")})]]
    (is (not (str/includes? (pr-str r) "FAKE-TEST-VALUE")))))

(deftest ^{:stratum 2} test-an-https-override-replaces-the-upstream
  (is (= "https://gw.example.test/anthropic"
         (get-in (resolve-with {"ANTHROPIC_API_KEY" fake-value
                                "ANTHROPIC_BASE_URL" "https://gw.example.test/anthropic/"})
                 [:data :upstream])))
  (is (= "HTTPS://gw.example.test"
         (get-in (resolve-with {"ANTHROPIC_API_KEY" fake-value "ANTHROPIC_BASE_URL" "HTTPS://gw.example.test"})
                 [:data :upstream]))
      "the scheme is matched without case")
  (testing "given an override with port 8443 → accepted, the port kept"
    (is (= "https://gw.example.test:8443/anthropic"
           (get-in (resolve-with {"ANTHROPIC_API_KEY" fake-value
                                  "ANTHROPIC_BASE_URL" "https://gw.example.test:8443/anthropic"})
                   [:data :upstream])))))

(deftest ^{:stratum 2} test-the-secret-is-readable-whatever-the-printer-bindings
  (let [resolved (:data (resolve-with {"ANTHROPIC_API_KEY" fake-value}))
        printed  (binding [*print-level* 0 *print-length* 1]
                   (String. ^bytes (gateway/secret-bytes resolved "TOKEN") "UTF-8"))]
    (is (= {:token "TOKEN" :value fake-value} (edn/read-string printed)))))

(deftest ^{:stratum 2} test-the-capsule-gets-the-url-and-the-token-only
  (let [g   (:data (resolve-with {"ANTHROPIC_API_KEY" fake-value}))
        env (gateway/capsule-env g "miniforge-task-0123abcd-gateway" "TOKEN")]
    (is (= {"ANTHROPIC_BASE_URL" "http://miniforge-task-0123abcd-gateway:8790"
            "ANTHROPIC_AUTH_TOKEN" "TOKEN"}
           env))
    (is (not (str/includes? (pr-str (gateway/gateway-config g 725000)) "FAKE-TEST-VALUE")))
    (is (= {:token "TOKEN" :value fake-value}
           (edn/read-string (String. ^bytes (gateway/secret-bytes g "TOKEN") "UTF-8"))))))

(deftest ^{:stratum 2} test-the-gateway-config-carries-the-declarations-secret-wait
  (let [g (:data (resolve-with {"ANTHROPIC_API_KEY" fake-value}))]
    (testing "given a declaration without :secret-wait-ms → the gateway's config holds the fallback"
      (is (= gateway/default-secret-wait-ms (:secret-wait-ms (gateway/gateway-config g 725000)))))
    (testing "given a declaration with :secret-wait-ms 45000 → the gateway's config holds 45000"
      (is (= 45000 (:secret-wait-ms (gateway/gateway-config (assoc-in g [:declaration :secret-wait-ms] 45000) 725000)))))))

(deftest ^{:stratum 2} test-the-resolved-gateway-carries-the-declarations-build-ceiling
  (testing "given a declaration without :build-timeout-ms → the resolved gateway holds the fallback"
    (is (= gateway/default-build-timeout-ms
           (:build-timeout-ms (:data (resolve-with {"ANTHROPIC_API_KEY" fake-value}))))))
  (testing "given a declaration with :build-timeout-ms 1800000 → the resolved gateway holds 1800000"
    (is (= 1800000
           (:build-timeout-ms (:data (gateway/resolve-gateway :claude (assoc declaration :build-timeout-ms 1800000)
                                                              names {} {"ANTHROPIC_API_KEY" fake-value})))))))

(deftest ^{:stratum 2} test-the-lifetime-is-the-limit-plus-the-drain-time-plus-the-release-bound
  (let [g     (:data (resolve-with {"ANTHROPIC_API_KEY" fake-value}))
        added (+ gateway/default-drain-ms process/default-release-timeout-ms)]
    (testing "given a 10-minute limit and no declared :drain-ms → the limit, 5000 and 120000"
      (is (= (+ 600000 5000 120000) (gateway/lifetime-ms g 600000))))
    (testing "given a declaration with :drain-ms 12500 → that drain time is added"
      (is (= (+ 600000 12500 120000) (gateway/lifetime-ms (assoc-in g [:declaration :drain-ms] 12500) 600000))))
    (testing "given the longest task timeout's limit → Long/MAX_VALUE, a positive long"
      (is (= Long/MAX_VALUE (gateway/lifetime-ms g (* (quot Long/MAX_VALUE 1000) 1000)))))
    (testing "given limits whose sum reaches Long/MAX_VALUE or one below it → that sum"
      (is (= Long/MAX_VALUE (gateway/lifetime-ms g (- Long/MAX_VALUE added))))
      (is (= (dec Long/MAX_VALUE) (gateway/lifetime-ms g (- Long/MAX_VALUE added 1)))))
    (testing "given limits whose sum would pass Long/MAX_VALUE → Long/MAX_VALUE, never a wrapped value"
      (is (= Long/MAX_VALUE (gateway/lifetime-ms g (- Long/MAX_VALUE added -1))))
      (is (= Long/MAX_VALUE (gateway/lifetime-ms g Long/MAX_VALUE))))
    (testing "given a declared :drain-ms of Long/MAX_VALUE, which the schema accepts → Long/MAX_VALUE, not a throw"
      (is (= Long/MAX_VALUE (gateway/lifetime-ms (assoc-in g [:declaration :drain-ms] Long/MAX_VALUE) 600000))))
    (testing "given a limit that is not an integer → nil"
      (doseq [v [nil 1.5 "600000"]]
        (is (nil? (gateway/lifetime-ms g v)) (pr-str v))))
    (testing "given a lifetime → the gateway's config holds it"
      (is (= 725000 (:lifetime-ms (gateway/gateway-config g 725000)))))))

(deftest ^{:stratum 2} test-the-gateway-config-carries-the-declarations-drain-time
  (let [g (:data (resolve-with {"ANTHROPIC_API_KEY" fake-value}))]
    (testing "given a declaration without :drain-ms → the gateway's config holds the fallback"
      (is (= gateway/default-drain-ms (:drain-ms (gateway/gateway-config g 725000)))))
    (testing "given a declaration with :drain-ms 12500 → the gateway's config holds 12500"
      (is (= 12500 (:drain-ms (gateway/gateway-config (assoc-in g [:declaration :drain-ms] 12500) 725000)))))))

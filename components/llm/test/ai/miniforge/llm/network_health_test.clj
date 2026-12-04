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
(ns ai.miniforge.llm.network-health-test
  "Tests for `ai.miniforge.llm.network-health` — the URL-driven
   connectivity probe primitive that PR-B will schedule alongside the
   progress monitor."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.llm.network-health :as nh]
   [ai.miniforge.llm.protocols.impl.llm-client :as impl]
   [ai.miniforge.llm.protocols.impl.llm-client.settings :as settings])
  (:import
   (java.io EOFException)
   (java.net SocketTimeoutException)
   (java.security.cert CertPathBuilderException CertPathValidatorException
                       CertificateException)
   (javax.net.ssl SSLHandshakeException)))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Factories
(def ^{:stratum 0} ^:private no-proxy-env
  "Environment passed to `probe-network` so these tests send the
   direct request whatever proxy variables the machine running them has."
  {})

(defn- ^{:stratum 0} healthy?
  "The probe of `url` reports `:healthy`."
  [url opts]
  (= :healthy (nh/probe-network url opts)))

(defn- ^{:stratum 0} unreachable?
  "The probe of `url` reports `:unreachable`."
  [url opts]
  (= :unreachable (nh/probe-network url opts)))

(defn- ^{:stratum 0} untrusted?
  "The probe of `url` reports `:probe-untrusted`."
  [url opts]
  (= :probe-untrusted (nh/probe-network url opts)))

(def ^{:stratum 0} ^:private no-trust-anchor-message
  "What the JDK says when no certificate in its trust store anchors the
   server's chain: a TLS-inspecting proxy's CA missing from the store."
  "PKIX path building failed: unable to find valid certification path to requested target")

(defn- ^{:stratum 0} tls-failure
  "The SSLHandshakeException http-kit surfaces for a handshake that failed
   with `cause`."
  [^Throwable cause]
  (doto (SSLHandshakeException. (ex-message cause))
    (.initCause cause)))

(defn- ^{:stratum 0} stub-http-client
  "Build an http-client stub matching `org.httpkit.client/request`'s
   shape (called with a request-map, returns a deref-able). The stub
   `response` is what the caller's `@(http-client ...)` returns.

   When `:capture` is a non-nil atom, the request map is `swap!`'d into
   it as `:last-request` so a test can assert what was sent."
  [response & {:keys [capture]}]
  (fn [request-map]
    (when capture
      (swap! capture assoc :last-request request-map))
    (delay response)))

(defn- ^{:stratum 0} throwing-http-client
  "Build an http-client stub that throws `ex` synchronously (mirroring
   http-kit's documented dual-mode behavior where connection failures
   can surface as a *thrown* exception rather than an `:error` map)."
  [ex]
  (fn [_request-map]
    (throw ex)))

(defn- ^{:stratum 0} throwing-on-deref-http-client
  "Build an http-client stub that returns a deref-able whose `@` throws.
   http-kit can also surface failures this way for callers that drop
   into Java-thread land."
  [ex]
  (fn [_request-map]
    (reify clojure.lang.IDeref
      (deref [_] (throw ex)))))

;------------------------------------------------------------------------------ Probe-endpoint resolution (lives in llm-client/backends)
(deftest ^{:stratum 0} probe-endpoint-for-test
  ;; Co-located with the rest of each backend's config in
  ;; `llm-client/backends` — comment review on PR #1051 moved the
  ;; lookup out of network-health so the probe primitive stays
  ;; URL-driven and backend-agnostic. No environment variables, so a
  ;; base URL set on the machine running the tests does not apply.
  (with-redefs [settings/getenv-value (constantly nil)]
    (testing "known backends resolve to provider-specific URLs"
      (is (= "https://api.anthropic.com/" (impl/probe-endpoint-for :claude)))
      (is (= "https://api.openai.com/"    (impl/probe-endpoint-for :codex)))
      (is (= "https://api2.cursor.sh/"    (impl/probe-endpoint-for :cursor)))
      (is (= "http://localhost:11434/api/version"
             (impl/probe-endpoint-for :ollama)))
      (is (= "http://localhost:1234/v1/models"
             (impl/probe-endpoint-for :openai-compat)))
      (is (= "https://openrouter.ai/api/v1/models"
             (impl/probe-endpoint-for :openrouter)))
      (is (= "https://api.anthropic.com/" (impl/probe-endpoint-for :opencode))
          "OpenCode defaults to Anthropic — the typical provider routing"))

    (testing "unknown backend falls through to the generic connectivity URL"
      (is (= "https://1.1.1.1/" (impl/probe-endpoint-for :unrecognized-backend)))
      (is (= "https://1.1.1.1/" (impl/probe-endpoint-for nil))
          "nil backend key still resolves to the generic fallback"))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} certificate-failures
  "The certificate failures a TLS client raises, keyed by what its trust
   store objected to. The JDK's own no-trust-anchor chain is
   ValidatorException caused by SunCertPathBuilderException; java.base
   does not export those sun.* classes, so their public parents stand in."
  []
  {:no-trust-anchor (CertificateException.
                     no-trust-anchor-message
                     (CertPathBuilderException. no-trust-anchor-message))
   :expired (CertPathValidatorException. "validity check failed")
   :hostname-mismatch (CertificateException.
                       "No subject alternative DNS name matching api.example.com found.")})

(defn- ^{:stratum 1} handshake-drops
  "TLS handshakes cut short by the network, not refused by the trust store:
   they must stay `:unreachable`."
  []
  {:peer-closed (tls-failure (EOFException. "SSL peer shut down incorrectly"))
   :read-timeout (tls-failure (SocketTimeoutException. "Read timed out"))})

(defn- ^{:stratum 1} cyclic-failure
  "An SSLHandshakeException whose cause chain loops back on itself and
   never reaches a certificate failure."
  []
  (let [inner (Exception. "inner")
        outer (tls-failure inner)]
    (.initCause inner outer)
    outer))

;------------------------------------------------------------------------------ probe-network (URL-driven)
(deftest ^{:stratum 1} probe-network-treats-any-http-response-as-up-test
  ;; Connectivity is about TCP/TLS reach + an HTTP exchange; any status
  ;; code proves the network completed a round trip. 4xx is the common
  ;; case for an unauthenticated HEAD on api.anthropic.com (returns 405
  ;; method-not-allowed), and 5xx still proves connectivity.
  (let [test-url "https://api.example.com/"]
    (testing "2xx response → healthy"
      (is (healthy?
            test-url
            {:env no-proxy-env :http-client (stub-http-client {:status 200 :body ""})})))

    (testing "4xx response → healthy (server reachable, just rejected the request)"
      (is (healthy?
            test-url
            {:env no-proxy-env :http-client (stub-http-client {:status 405 :body "Method Not Allowed"})}))
      (is (healthy?
            test-url
            {:env no-proxy-env :http-client (stub-http-client {:status 401 :body "Unauthorized"})})))

    (testing "5xx response → healthy (provider degraded but network is up)"
      (is (healthy?
            test-url
            {:env no-proxy-env :http-client (stub-http-client {:status 503 :body "Service Unavailable"})})))

    (testing "3xx redirect response → healthy"
      (is (healthy?
            test-url
            {:env no-proxy-env :http-client (stub-http-client {:status 301 :body ""
                                             :headers {"Location" "https://elsewhere"}})})))))

(deftest ^{:stratum 1} probe-network-treats-connection-failure-as-down-test
  (let [test-url "https://api.example.com/"]
    (testing ":error key (connection refused, DNS failure, etc.) → false"
      (is (true? (unreachable?
                    test-url
                    {:env no-proxy-env :http-client (stub-http-client
                                    {:error (java.net.ConnectException. "Connection refused")})}))))

    (testing "unknown-host exception → false"
      (is (true? (unreachable?
                    test-url
                    {:env no-proxy-env :http-client (stub-http-client
                                    {:error (java.net.UnknownHostException. "no such host")})}))))

    (testing "timeout exception → false"
      (is (true? (unreachable?
                    test-url
                    {:env no-proxy-env :http-client (stub-http-client
                                    {:error (java.net.SocketTimeoutException. "timeout")})}))))

    (testing "response missing :status field → false"
      (is (true? (unreachable?
                    test-url
                    {:env no-proxy-env :http-client (stub-http-client {:body "anomalous"})}))))

    (testing "non-map response → false"
      (is (true? (unreachable?
                    test-url
                    {:env no-proxy-env :http-client (stub-http-client nil)})))
      (is (true? (unreachable?
                    test-url
                    {:env no-proxy-env :http-client (stub-http-client "not-a-map")}))))))

(deftest ^{:stratum 1} probe-network-treats-thrown-exception-as-down-test
  ;; Regression for PR #1051 comment review: http-kit can surface
  ;; connection failures as a *thrown* exception rather than an
  ;; `:error` map. The probe must catch both shapes — otherwise it
  ;; would throw and the PR-B scheduler loop's `(try ... (catch ...))`
  ;; would have to absorb the failure shape network-health was
  ;; supposed to encapsulate.
  (let [test-url "https://api.example.com/"]
    (testing "synchronous exception from the http-client → false"
      (is (true? (unreachable?
                    test-url
                    {:env no-proxy-env :http-client (throwing-http-client
                                    (java.net.ConnectException. "Connection refused"))}))))

    (testing "exception on @deref → false"
      (is (true? (unreachable?
                    test-url
                    {:env no-proxy-env :http-client (throwing-on-deref-http-client
                                    (java.net.SocketTimeoutException. "timeout"))}))))

    (testing "RuntimeException from either path → false (defensive)"
      (is (true? (unreachable?
                    test-url
                    {:env no-proxy-env :http-client (throwing-http-client
                                    (RuntimeException. "DNS resolver crash"))})))
      (is (true? (unreachable?
                    test-url
                    {:env no-proxy-env :http-client (throwing-on-deref-http-client
                                    (RuntimeException. "wat"))}))))))

;------------------------------------------------------------------------------ Request shape
(deftest ^{:stratum 1} probe-network-sends-head-request-test
  (testing "probe uses HEAD method against the URL it was given"
    (let [capture (atom {})]
      (nh/probe-network
        "https://api.anthropic.com/"
        {:env no-proxy-env :http-client (stub-http-client {:status 200} :capture capture)})
      (is (= :head (get-in @capture [:last-request :method])))
      (is (= "https://api.anthropic.com/"
             (get-in @capture [:last-request :url]))
          "URL is the one the caller passed in — no internal mapping"))))

(deftest ^{:stratum 1} probe-network-default-timeout-test
  (testing "default-probe-timeout-ms is propagated to the http-client"
    (let [capture (atom {})]
      (nh/probe-network
        "https://api.example.com/"
        {:env no-proxy-env :http-client (stub-http-client {:status 200} :capture capture)})
      (is (= nh/default-probe-timeout-ms
             (get-in @capture [:last-request :timeout]))))))

(deftest ^{:stratum 1} probe-network-custom-timeout-test
  (testing ":timeout-ms in opts overrides the default"
    (let [capture (atom {})]
      (nh/probe-network
        "https://api.example.com/"
        {:timeout-ms  500
         :http-client (stub-http-client {:status 200} :capture capture)})
      (is (= 500 (get-in @capture [:last-request :timeout]))))))

;------------------------------------------------------------------------------ Layer 2

;------------------------------------------------------------------------------ TLS trust failures
(deftest ^{:stratum 2} probe-network-reports-trust-failure-as-untrusted-test
  ;; A TLS-inspecting proxy's CA missing from the probe's trust store
  ;; (Babashka ignores JAVA_TOOL_OPTIONS) failed every probe and killed a
  ;; healthy agent as a network drop.
  (let [test-url "https://api.anthropic.com/"]
    (doseq [[kind failure] (certificate-failures)]
      (testing (str "TLS handshake refused for " (name kind) " in :error → :probe-untrusted")
        (is (untrusted?
              test-url
              {:env no-proxy-env :http-client (stub-http-client {:error (tls-failure failure)})})))

      (testing (str "TLS handshake refused for " (name kind) ", thrown → :probe-untrusted")
        (is (untrusted?
              test-url
              {:env no-proxy-env :http-client (throwing-http-client (tls-failure failure))}))
        (is (untrusted?
              test-url
              {:env no-proxy-env
               :http-client (throwing-on-deref-http-client (tls-failure failure))}))))

    (testing "a certificate failure outside a TLS handshake is not a trust failure"
      (is (unreachable?
            test-url
            {:env no-proxy-env
             :http-client (stub-http-client {:error (:no-trust-anchor (certificate-failures))})})))))

(deftest ^{:stratum 2} probe-network-keeps-handshake-drops-unreachable-test
  (let [test-url "https://api.anthropic.com/"]
    (doseq [[kind failure] (handshake-drops)]
      (testing (str "TLS handshake cut short by " (name kind) " → :unreachable")
        (is (unreachable?
              test-url
              {:env no-proxy-env :http-client (stub-http-client {:error failure})}))
        (is (unreachable?
              test-url
              {:env no-proxy-env :http-client (throwing-http-client failure)}))))

    (testing "a cause chain that loops back on itself ends → :unreachable"
      (is (unreachable?
            test-url
            {:env no-proxy-env :http-client (stub-http-client {:error (cyclic-failure)})})))))

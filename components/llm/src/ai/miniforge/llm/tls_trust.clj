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
(ns ai.miniforge.llm.tls-trust
  "Tells a TLS handshake that the client's trust store refused apart from a
   network failure. Exceptions are matched by class name: Babashka cannot
   resolve the java.security.cert classes as symbols, so naming them would
   stop this namespace loading there.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private tls-exception-classes
  "Names of the exception class the JDK raises for a failed TLS handshake
   (`SSLHandshakeException` extends it)."
  #{"javax.net.ssl.SSLException"})

(def ^{:stratum 0} ^:private certificate-failure-classes
  "Names of the exceptions a TLS client raises when its trust store
   rejects the server's certificate chain. The JDK raises sun.* subclasses
   of these (`ValidatorException`, `SunCertPathBuilderException`)."
  #{"java.security.cert.CertificateException"
    "java.security.cert.CertPathBuilderException"
    "java.security.cert.CertPathValidatorException"})

(def ^{:stratum 0} ^:private max-cause-depth
  "How many links of an exception's cause chain are read. A TLS trust
   failure is three deep; the bound keeps a cyclic chain (A caused by B
   caused by A) from spinning the caller's thread forever."
  16)

(defn- ^{:stratum 0} instance-of-named?
  [class-names x]
  (let [klass (class x)]
    (boolean (some #(class-names (.getName ^Class %))
                   (cons klass (supers klass))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} cause-chain
  "`ex` followed by its causes, outermost first."
  [ex]
  (->> (iterate ex-cause ex)
       (take-while some?)
       (take max-cause-depth)))

(defn- ^{:stratum 1} tls-exception?
  [x]
  (instance-of-named? tls-exception-classes x))

(defn- ^{:stratum 1} certificate-failure?
  [x]
  (instance-of-named? certificate-failure-classes x))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} trust-failure?
  "True when `ex` is a TLS handshake that the client's trust store refused:
   an SSLException caused by a certificate failure (no trusted anchor, an
   expired certificate, a hostname mismatch). The client reached the
   server, so it says nothing about the network. False for anything else,
   a TLS failure with another cause (the peer closing the connection
   mid-handshake, a read timeout) included."
  [ex]
  (->> (cause-chain ex)
       (drop-while (complement tls-exception?))
       rest
       (some certificate-failure?)
       boolean))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (trust-failure? (javax.net.ssl.SSLException.
                   "PKIX path building failed"
                   (java.security.cert.CertificateException. "no trusted anchor")))
  ;; => true
  (trust-failure? (javax.net.ssl.SSLException.
                   "Read timed out"
                   (java.net.SocketTimeoutException. "Read timed out")))
  ;; => false
  :leave-this-here)

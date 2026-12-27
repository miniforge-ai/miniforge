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
(ns ai.miniforge.sandbox-cli.application-test
  (:require
   [ai.miniforge.sandbox-cli.application :as app]
   [ai.miniforge.sandbox-cli.locale :as locale]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import (java.io ByteArrayInputStream IOException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} settings {:version "0.1.0-test" :limit 1024})

(defn- ^{:stratum 0} input [] (ByteArrayInputStream. (.getBytes "{}" "UTF-8")))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} offline-help-and-version
  (doseq [[arg expected] [["--help" "stdin"] ["--version" "0.1.0-test"]]]
    (let [in (input)
          result (app/run! settings ["--locale" "en-US" "--json" arg] in)]
      (is (zero? (:exit result)))
      (is (str/includes? (:stdout result) expected))
      (is (= 2 (.available in))))))

(deftest ^{:stratum 1} flags-cannot-choose-another-service
  (let [seen (atom [])
        call! (fn [request] (swap! seen conj request) {:outcome :read :value {"definitions" []}})
        run #(app/run! (assoc settings :call! call!) % (input))]
    (doseq [args [["--json" "--json" "catalog"] ["--locale" "fake" "catalog"]
                  ["--service" "other" "catalog"] ["unknown" "--version"] []
                  ["--locale"] ["--locale" "en-US" "--locale" "en-US" "catalog"]]]
      (is (= 2 (:exit (run args)))))
    (is (empty? @seen))
    (is (= 3 (:exit (app/run! settings ["catalog"] (input)))))
    (is (= 0 (:exit (run ["--json" "--locale" "en-US" "catalog"]))))
    (is (= [[:catalog]] @seen))))

(deftest ^{:stratum 1} no-retry-on-uncertainty
  (let [calls (atom 0)
        send! (fn [_] (swap! calls inc) (throw (IOException. "private")))
        config (assoc settings :call! send!)
        result (app/run! config ["--json" "create" "--key" "Key"] (input))]
    (is (= 1 (:exit result)))
    (is (= "uncertain" (get-in (json/parse-string (:stdout result)) ["error" "code"])))
    (is (not (str/includes? (:stdout result) "private")))
    (is (= 1 @calls))))

(deftest ^{:stratum 1} command-information-stays-offline
  (doseq [verb ["catalog" "create" "exec" "status" "events"]
          flag ["--help" "--version"]]
    (let [in (input)
          configured (assoc settings :call! (fn [_] (is false)))
          run! #(app/run! configured % in)]
      (is (= 0 (:exit (run! [verb flag]))))
      (is (= (run! [flag]) (run! ["--locale" "fr-FR" verb "--json" flag])))
      (is (= 2 (.available in))))))

(deftest ^{:stratum 1} cancellation-does-not-send
  (let [calls (atom 0)
        configured (assoc settings :call! (fn [_] (swap! calls inc) {:outcome :read :value {"data" []}}))
        in (input)]
    (try
      (.interrupt (Thread/currentThread))
      (let [result (app/run! configured ["create" "--key" "K"] in)
            interrupted? (Thread/interrupted)]
        (is interrupted?)
        (is (= 130 (:exit result)))
        (is (zero? @calls))
        (is (= 2 (.available in))))
      (finally (Thread/interrupted)))))

(deftest ^{:stratum 1} fail-before-reading-input
  (let [in (input)]
    (is (= 3 (:exit (app/run! settings ["create" "--key" "K"] in))))
    (is (= 2 (.available in)))))

(deftest ^{:stratum 1} select-locale-in-precedence-order
  (is (= "en-US" (locale/select-tag "en-us" "ja" "fr" "de")))
  (is (= "ja" (locale/select-tag nil "ja" "fr" "de")))
  (is (= "fr" (locale/select-tag nil nil "fr" "de")))
  (is (= "de" (locale/select-tag nil nil nil "de")))
  (is (= "en-US" (locale/select-tag nil nil nil "")))
  (is (= ((locale/translator "en-US" nil) :invalid) ((locale/translator "de" nil) :invalid)))
  (is (= 2 (:exit (app/run! settings ["--locale" "../private" "--help"] (input))))))

(deftest ^{:stratum 1} restore-interruption-after-delivery
  (let [calls (atom 0)
        call! (fn [_] (swap! calls inc) (throw (InterruptedException. "private")))]
    (try
      (let [result (app/run! (assoc settings :call! call!) ["create" "--key" "K"] (input))
            interrupted? (Thread/interrupted)]
        (is interrupted?)
        (is (= 1 @calls))
        (is (= 130 (:exit result)))
        (is (not (str/includes? (:stdout result) "private"))))
      (finally (Thread/interrupted)))))

(deftest ^{:stratum 1} preserve-opaque-arguments
  (let [seen (atom [])
        send! (fn [cmd] (swap! seen conj cmd) {:outcome :read :value {"ok" true}})
        run #(app/run! (assoc settings :call! send!) % (input))]
    (doseq [token ["--help" "--json" "--locale" "--version" "--"]]
      (is (zero? (:exit (run ["inspect" "--" token]))))
      (is (= [:inspect token] (last @seen)))
      (is (zero? (:exit (run ["--json" "--locale" "en-US" "clone" "--" token "--key" token]))))
      (is (= [:clone token token] (some-> @seen last pop))))))

(deftest ^{:stratum 1} interruption-during-input-or-delivery
  (doseq [reading? [true false]]
    (let [calls (atom 0)
          send! (fn [_]
                  (swap! calls inc)
                  (.interrupt (Thread/currentThread))
                  {:outcome :accepted :value {"ok" true}})
          in (if reading?
               (proxy [java.io.InputStream] []
                 (read [& _]
                   (.interrupt (Thread/currentThread))
                   (throw (IOException. "private"))))
               (input))]
      (try
        (let [result (app/run! (assoc settings :call! send!) ["create" "--key" "K"] in)
              interrupted? (Thread/interrupted)]
          (is interrupted?)
          (is (= (if reading? 0 1) @calls))
          (is (= 130 (:exit result)))
          (is (= "interrupted" (get-in (json/parse-string (:stdout result)) ["error" "code"]))))
        (finally (Thread/interrupted))))))

(deftest ^{:stratum 1} failed-input-is-never-sent
  (doseq [failure [(IOException. "private") (java.net.SocketTimeoutException. "private")]]
    (let [in (proxy [java.io.InputStream] [] (read [& _] (throw failure)))
          calls (atom 0)
          config (assoc settings :call! (fn [_] (swap! calls inc)))]
      (try
        (let [result (app/run! config ["create" "--key" "K"] in)
              interrupted? (Thread/interrupted)]
          (is (false? interrupted?))
          (is (zero? @calls))
          (is (= 1 (:exit result)))
          (is (= "input" (get-in (json/parse-string (:stdout result)) ["error" "code"])))
          (is (not (str/includes? (:stdout result) "private"))))
        (finally (Thread/interrupted))))))

(deftest ^{:stratum 1} interrupted-pipe-restores-the-flag
  (with-open [writer (java.io.PipedOutputStream.)
              pipe (java.io.PipedInputStream. writer)]
    (let [in (proxy [java.io.InputStream] []
               (read [& _]
                 ;; Interrupt after the preflight check, just before the empty pipe waits.
                 (.interrupt (Thread/currentThread))
                 (.read pipe)))
          calls (atom 0)
          config (assoc settings :call! (fn [_] (swap! calls inc)))]
      (try
        (let [result (app/run! config ["create" "--key" "K"] in)
              interrupted? (Thread/interrupted)]
          (is interrupted?)
          (is (zero? @calls))
          (is (= 130 (:exit result)))
          (is (= "interrupted" (get-in (json/parse-string (:stdout result)) ["error" "code"]))))
        (finally (Thread/interrupted))))))

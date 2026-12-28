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
(ns ai.miniforge.sandbox-cli.application
  "API surface class 2. One bounded, nonstreaming mfs invocation."
  (:refer-clojure :exclude [run!])
  (:require
   [ai.miniforge.sandbox-cli.command :as command]
   [ai.miniforge.sandbox-cli.locale :as locale]
   [ai.miniforge.sandbox-cli.output :as output]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} options [argv]
  (loop [[option value :as args] argv verb nil json? false tag nil]
    (case option
      "--" (when (and verb value) [(into [verb] (subvec args 1)) tag])
      "--json" (when-not json? (recur (subvec args 1) verb true tag))
      "--locale" (when (and (nil? tag) (locale/tag? value))
                   (recur (subvec args 2) verb json? value))
      ("--help" "--version") (when (= 1 (count args)) [[option] tag])
      (cond
        verb [(into [verb] args) tag]
        (command/known? option) (recur (subvec args 1) option json? tag)
        :else nil))))

(defn- ^{:stratum 0} after-io [result]
  (if (.isInterrupted (Thread/currentThread)) {:outcome :interrupted} result))

(defn- ^{:stratum 0} submit! [args input limit call!]
  (let [cmd (try
              (command/read-command args input limit)
              (catch java.io.IOException e
                ;; Babashka does not expose this class. Its timeout subclasses
                ;; do not establish interruption. An empty pipe clears the flag.
                (when (= "java.io.InterruptedIOException" (.getName (class e)))
                  (.interrupt (Thread/currentThread)))
                :input))]
    (cond
      (.isInterrupted (Thread/currentThread)) {:outcome :interrupted}
      (= :input cmd) {:outcome :input}
      (nil? cmd) {:outcome :invalid}
      :else (call! cmd))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} invoke! [{:keys [version limit call!]} args input translate]
  (cond
    (not (seq args)) {:outcome :invalid}
    (= ["--help"] args) {:outcome :read :value {"help" (translate :help)}}
    (= ["--version"] args) (if (string? version)
                             {:outcome :read :value {"version" version}}
                             {:outcome :configuration})
    (.isInterrupted (Thread/currentThread)) {:outcome :interrupted}
    (not (and (fn? call!) (pos-int? limit) (< limit Integer/MAX_VALUE))) {:outcome :configuration}
    :else (after-io (submit! args input limit call!))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run!
  "Supply trusted build and deployment settings, argument vector and stdin.
   The client handles negotiation, signing, transport and response validation.
   Never resend a mutation here, including after lost acknowledgments."
  [settings argv input]
  (let [[args tag] (when (and (vector? argv) (<= 1 (count argv) 9) (every? string? argv)) (options argv))
        opts (when (and (map? settings) (not (sorted? settings))) settings)
        translate (locale/translator tag (:locale opts))]
    (try
      (output/render translate (invoke! opts args input translate))
      (catch InterruptedException _
        (.interrupt (Thread/currentThread))
        (output/render translate {:outcome :interrupted}))
      (catch Exception _ (output/render translate (after-io {:outcome :uncertain}))))))

(comment (run! {} ["--help"] System/in))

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
(ns ai.miniforge.llm.system-prompt-overflow-test
  "A system prompt too long for one argv string on the host reaches an
   overflow backend at the head of the prompt, never as that argument."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.llm.protocols.impl.llm-client :as impl]
   [ai.miniforge.llm.protocols.impl.llm-client.system-prompt-overflow :as overflow]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private linux-cap
  "Linux's cap on one argument, in bytes: 128 KiB less the NUL that ends
   the string."
  (dec (* 128 1024)))

(def ^{:stratum 0} ^:private long-system-prompt
  "A system prompt past Linux's 128 KiB limit on one argv string."
  (apply str (repeat 140000 "s")))

(def ^{:stratum 0} ^:private accented-system-prompt
  "A system prompt under the cap in characters and past it in UTF-8 bytes."
  (apply str (repeat 70000 "é")))

(def ^{:stratum 0} ^:private codex
  "The codex backend's config, `:args-fn` included."
  (get impl/backends :codex))

(def ^{:stratum 0} ^:private instructions-setting
  "Start of the argument that carries codex's system prompt."
  "developer_instructions=")

(defn- ^{:stratum 0} utf8-length
  [^String arg]
  (alength (.getBytes arg "UTF-8")))

(defn- ^{:stratum 0} recording-codex-client
  "A codex client whose exec-fn and stream-exec-fn record each command and
   the stdin it is started with in `seen`."
  [seen]
  (let [record! (fn [cmd opts]
                  (swap! seen conj {:cmd cmd :stdin (:stdin opts)})
                  {:out "" :err "" :exit 0})]
    (llm/create-client
     {:backend :codex
      :stream-exec-fn (fn [cmd _on-line opts] (record! cmd opts))
      :exec-fn (fn ([cmd] (record! cmd nil)) ([cmd opts] (record! cmd opts)))})))

(defn- ^{:stratum 0} complete-stream
  [client request]
  (llm/complete-stream client request (constantly nil)))

(deftest ^{:stratum 0} in-prompt-test
  (testing "given a request with :prompt → the system message is written before it"
    (is (= {:prompt "[System]: s\n\np"}
           (overflow/in-prompt {:prompt "p" :system "s"}))))
  (testing "given a request with :messages → the system message leads them"
    (is (= {:messages [{:role "system" :content "s"} {:role "user" :content "u"}]}
           (overflow/in-prompt {:messages [{:role "user" :content "u"}] :system "s"})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} instructions-arg
  "The argument of `cmd` that carries the system prompt, or nil."
  [cmd]
  (first (filter #(str/starts-with? % instructions-setting) cmd)))

(def ^{:stratum 1} ^:private calls
  "Each way a client starts the CLI, by name, as a function of the client
   and the request."
  [["complete" llm/complete]
   ["complete-stream" complete-stream]])

(defn- ^{:stratum 1} first-start
  "The command and stdin of the first CLI start `call!` makes for `request`
   through a recording codex client, on a host whose cap on one argument
   is `cap`."
  [call! request cap]
  (let [seen (atom [])]
    (with-redefs [overflow/host-arg-cap (constantly cap)]
      (call! (recording-codex-client seen) request))
    (first @seen)))

(deftest ^{:stratum 1} codex-backend-declares-prompt-overflow-test
  (testing "given the codex backend → an oversized system prompt goes in the prompt"
    (is (= :prompt (:system-prompt-overflow codex)))))

(deftest ^{:stratum 1} arg-cap-bytes-test
  (testing "given Linux → one argument holds 128 KiB less its NUL"
    (is (= linux-cap (get overflow/arg-cap-bytes "Linux"))))
  (testing "given an OS that caps only the whole command → no cap"
    (is (nil? (get overflow/arg-cap-bytes "Mac OS X")))
    (is (nil? (get overflow/arg-cap-bytes "Windows 11")))))

(deftest ^{:stratum 1} prompt-delivery?-test
  (testing "given an overflow backend and a system prompt past the cap → prompt delivery"
    (is (true? (overflow/prompt-delivery? codex {:system long-system-prompt} linux-cap))))
  (testing "given one past the cap only as UTF-8 bytes → prompt delivery"
    (is (< (count accented-system-prompt) linux-cap))
    (is (true? (overflow/prompt-delivery? codex {:system accented-system-prompt} linux-cap))))
  (testing "given a system prompt that fits, or none → argv"
    (is (false? (overflow/prompt-delivery? codex {:system "You are terse."} linux-cap)))
    (is (false? (overflow/prompt-delivery? codex {} linux-cap))))
  (testing "given an OS with no cap → argv"
    (is (false? (overflow/prompt-delivery? codex {:system long-system-prompt} nil))))
  (testing "given a backend that declares no overflow → argv"
    (is (false? (overflow/prompt-delivery? (dissoc codex :system-prompt-overflow)
                                           {:system long-system-prompt} linux-cap)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} codex-call-sends-a-long-system-prompt-in-the-prompt-test
  (doseq [[label call!] calls]
    (testing (str "given " label " on Linux with a system prompt past 128 KiB → it leads stdin and no argument is past the cap")
      (let [{:keys [cmd stdin]} (first-start call! {:prompt "p" :system long-system-prompt} linux-cap)]
        (is (= (str "[System]: " long-system-prompt "\n\np") stdin))
        (is (nil? (instructions-arg cmd)))
        (is (every? #(<= (utf8-length %) linux-cap) cmd))))))

(deftest ^{:stratum 2} codex-call-keeps-a-system-prompt-that-fits-in-argv-test
  (doseq [[label call!] calls]
    (testing (str "given " label " on Linux with a short system prompt → it stays in developer_instructions")
      (let [{:keys [cmd stdin]} (first-start call! {:prompt "p" :system "You are terse."} linux-cap)]
        (is (= "developer_instructions=\"You are terse.\"" (instructions-arg cmd)))
        (is (= "p" stdin))))
    (testing (str "given " label " on an OS with no cap and a long system prompt → it stays in developer_instructions")
      (let [{:keys [cmd stdin]} (first-start call! {:prompt "p" :system long-system-prompt} nil)]
        (is (some? (instructions-arg cmd)))
        (is (= "p" stdin))))))

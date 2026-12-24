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
(ns ai.miniforge.llm.system-prompt-test
  "The system prompt reaches a file-delivery backend through a temp file,
   never as one argv string."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.llm.protocols.impl.llm-client :as impl]
   [ai.miniforge.llm.protocols.impl.llm-client.capsule-exec :as capsule-exec]
   [ai.miniforge.llm.protocols.impl.llm-client.completion :as completion]
   [ai.miniforge.llm.protocols.impl.llm-client.system-prompt :as system-prompt]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private by-file
  "A backend config that takes the system prompt from a file."
  {:system-prompt-via :file})

(def ^{:stratum 0} ^:private long-system-prompt
  "A system prompt past Linux's 128 KiB limit on one argv string."
  (apply str (repeat 140000 "s")))

(defn- ^{:stratum 0} recording-claude-client
  "A claude client whose exec-fn and stream-exec-fn record each command and
   the system prompt file's text as the CLI would read it, at exec time."
  [calls]
  (let [record! (fn [cmd]
                  (let [path (second (drop-while #(not= "--system-prompt-file" %) cmd))]
                    (swap! calls conj {:cmd cmd :path path :text (some-> path slurp)})
                    {:out "ok" :err "" :exit 0}))]
    (llm/create-client
     {:backend :claude
      :stream-exec-fn (fn [cmd _on-line _opts] (record! cmd))
      :exec-fn (fn ([cmd] (record! cmd)) ([cmd _opts] (record! cmd)))})))

(defn- ^{:stratum 0} flag-value
  "The argument after `flag` in `cmd`, or nil."
  [cmd flag]
  (second (drop-while #(not= flag %) cmd)))

(deftest ^{:stratum 0} claude-backend-declares-system-prompt-via-file-test
  (testing "given the claude backend → it takes the system prompt from a file"
    (is (= :file (:system-prompt-via (get impl/backends :claude))))))

(defn- ^{:stratum 0} recording-capsule
  "A capsule map whose executor records each command it is given (to
   `execute!` or for an exec argv) in `calls`, each file copied in as
   [capsule-path text] in `copies`, and each session written ([:write id
   files]) or removed ([:remove id]) in `sessions`. Its exec argv runs
   `true` on the host. Its :session-dir gives a session's directory under a
   made-up root, so a client that names the real mount without asking fails."
  [calls copies sessions]
  {:write-session-files!  (fn [_executor _env-id id files]
                            (swap! sessions conj [:write id files])
                            {:ok? true :data {:dir (str "/session-root/" id)}})
   :remove-session-files! (fn [_executor _env-id id]
                            (swap! sessions conj [:remove id])
                            {:ok? true :data {:removed? true}})
   :session-dir (fn [id] (str "/session-root/" id))
   :execute!  (fn [_executor _env-id cmd _opts]
                (swap! calls conj cmd)
                {:ok? true :data {:stdout "ok" :exit-code 0}})
   :exec-argv (fn [_executor _env-id cmd _opts]
                (swap! calls conj cmd)
                {:ok? true :data {:argv ["sh" "-c" "true"]}})
   :copy-to!  (fn [_executor _env-id local remote]
                (swap! copies conj [remote (slurp local)])
                {:ok? true :data {}})
   :executor :executor :env-id "env-1" :workdir "/workspace"})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} recording-capsule-exec-fn
  "A `capsule-exec-fn` over `recording-capsule`."
  ([calls] (recording-capsule-exec-fn calls (atom []) (atom [])))
  ([calls copies sessions]
   (capsule-exec/capsule-exec-fn (recording-capsule calls copies sessions))))

(deftest ^{:stratum 1} file-delivery?-test
  (testing "given a file backend and a system prompt → file delivery"
    (is (true? (system-prompt/file-delivery? by-file {:system "s"}))))
  (testing "given no system prompt, an argv backend, or a file already written → none"
    (is (false? (system-prompt/file-delivery? by-file {})))
    (is (false? (system-prompt/file-delivery? {} {:system "s"})))
    (is (false? (system-prompt/file-delivery? by-file {:system "s" :system-prompt-file "/f"})))))

(deftest ^{:stratum 1} call-with-system-prompt-writes-then-deletes-test
  (testing "given a file backend → f reads the prompt from the file, gone once f returns"
    (let [seen (atom nil)
          result (system-prompt/call-with-system-prompt
                  by-file {:system "You are terse."}
                  (fn [request]
                    (reset! seen (:system-prompt-file request))
                    (slurp (:system-prompt-file request))))]
      (is (= "You are terse." result))
      (is (false? (.exists (java.io.File. ^String @seen))))))
  (testing "given f throws → the file is deleted and the error propagates"
    (let [seen (atom nil)]
      (is (thrown? clojure.lang.ExceptionInfo
                   (system-prompt/call-with-system-prompt
                    by-file {:system "s"}
                    (fn [request]
                      (reset! seen (:system-prompt-file request))
                      (throw (ex-info "boom" {}))))))
      (is (false? (.exists (java.io.File. ^String @seen))))))
  (testing "given an argv backend → f gets the request unchanged"
    (is (= {:system "s"} (system-prompt/call-with-system-prompt {} {:system "s"} identity)))))

(deftest ^{:stratum 1} claude-call-sends-a-long-system-prompt-by-file-test
  (doseq [[label call!] [["complete" #(llm/complete % {:prompt "p" :system long-system-prompt})]
                         ["complete-stream" #(llm/complete-stream % {:prompt "p" :system long-system-prompt}
                                                                 (constantly nil))]]]
    (testing (str "given " label " with a system prompt past 128 KiB → the CLI reads it from a file")
      (let [calls (atom [])
            _ (call! (recording-claude-client calls))
            {:keys [cmd path text]} (first @calls)]
        (is (some? path))
        (is (= long-system-prompt text))
        (is (not-any? #{"--system-prompt" long-system-prompt} cmd))
        (is (not (some-> path java.io.File. .exists)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} capsule-exec?-test
  (testing "given a capsule exec-fn, also through create-client's wrapper → capsule"
    (let [exec (recording-capsule-exec-fn (atom []))]
      (is (true? (completion/capsule-exec? exec)))
      (is (true? (completion/capsule-exec? (completion/normalize-exec-fn exec))))))
  (testing "given the host exec-fn → not a capsule"
    (is (false? (completion/capsule-exec? impl/default-exec-fn)))
    (is (false? (completion/capsule-exec? (completion/normalize-exec-fn impl/default-exec-fn))))))

(deftest ^{:stratum 2} capsule-client-writes-the-system-prompt-in-the-capsule-test
  (doseq [[label call!] [["complete" #(llm/complete % {:prompt "p" :system long-system-prompt})]
                         ["complete-stream" #(llm/complete-stream % {:prompt "p" :system long-system-prompt
                                                                  :empty-stream-fallback? false}
                                                                 (constantly nil))]]]
    (testing (str "given " label " on a claude client whose CLI runs in a task capsule, and a system prompt past"
                  " 128 KiB → the CLI reads it from the call's read-only session file, removed after the call")
      (let [calls (atom [])
            copies (atom [])
            sessions (atom [])
            capsule (recording-capsule calls copies sessions)
            _ (call! (llm/create-client {:backend :claude
                                         :exec-fn (capsule-exec/capsule-exec-fn capsule)
                                         :stream-exec-fn (capsule-exec/capsule-stream-exec-fn capsule)}))
            [[_ id files] removal :as all] @sessions
            cli (first @calls)]
        (is (= 2 (count all)))
        (is (str/starts-with? id "system-"))
        (is (= {"system-prompt.txt" long-system-prompt} files))
        (is (= (str "/session-root/" id "/system-prompt.txt") (flag-value cli "--system-prompt-file")))
        (is (not-any? #{"--system-prompt" long-system-prompt} cli))
        (is (not-any? #(str/includes? (second %) long-system-prompt) @copies) "not copied to a writable path")
        (is (= [:remove id] removal)))))
  (testing "given two calls on one capsule → each has its own session"
    (let [sessions (atom [])
          client (llm/create-client {:backend :claude
                                     :exec-fn (recording-capsule-exec-fn (atom []) (atom []) sessions)})]
      (dotimes [_ 2] (llm/complete client {:prompt "p" :system "You are terse."}))
      (let [[[_ a] [_ a'] [_ b] [_ b']] @sessions]
        (is (= [a b] [a' b']) "each removal is its own call's")
        (is (not= a b)))))
  (testing "given a capsule stream that comes back empty → its buffered fallback writes the session again"
    (let [calls (atom [])
          sessions (atom [])
          capsule (recording-capsule calls (atom []) sessions)
          _ (llm/complete-stream (llm/create-client {:backend :claude
                                                     :exec-fn (capsule-exec/capsule-exec-fn capsule)
                                                     :stream-exec-fn (capsule-exec/capsule-stream-exec-fn capsule)})
                                 {:prompt "p" :system "You are terse."}
                                 (constantly nil))
          [[_ id] :as all] @sessions
          file (str "/session-root/" id "/system-prompt.txt")]
      (is (= [:write :remove :write :remove] (mapv first all)))
      (is (apply = (map second all)))
      (is (= [file file] (mapv #(flag-value % "--system-prompt-file") @calls)) "the stream, then the fallback")))
  (testing "given a capsule client with no session directory → the call is refused before the CLI runs"
    (let [calls (atom [])
          capsule (dissoc (recording-capsule calls (atom []) (atom [])) :session-dir)
          response (llm/complete (llm/create-client {:backend :claude :exec-fn (capsule-exec/capsule-exec-fn capsule)})
                                 {:prompt "p" :system "You are terse."})]
      (is (empty? @calls))
      (is (false? (:success response)))))
  (testing "given a backend that takes the system prompt in argv (codex) → it stays there, and no session is written"
    (let [calls (atom [])
          sessions (atom [])
          _ (llm/complete (llm/create-client {:backend :codex
                                              :exec-fn (recording-capsule-exec-fn calls (atom []) sessions)})
                          {:prompt "p" :system "You are terse."})]
      (is (= 1 (count @calls)))
      (is (some #(str/includes? % "You are terse.") (first @calls)))
      (is (empty? @sessions))))
  (testing "given a session to resume → a capsule call starts a new one, a host call resumes it"
    (let [calls (atom [])
          _ (llm/complete (llm/create-client {:backend :claude :exec-fn (recording-capsule-exec-fn calls)})
                          {:prompt "p" :resume "session-1"})
          host (atom [])
          _ (llm/complete (recording-claude-client host) {:prompt "p" :resume "session-1"})]
      (is (not-any? #{"--resume" "session-1"} (first @calls)))
      (is (= "session-1" (second (drop-while #(not= "--resume" %) (:cmd (first @host)))))))))

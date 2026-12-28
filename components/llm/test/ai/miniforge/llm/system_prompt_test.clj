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
   [ai.miniforge.llm.protocols.impl.llm-client.system-prompt :as system-prompt]))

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

(defn- ^{:stratum 0} recording-capsule-exec-fn
  "A `capsule-exec-fn` whose executor records each command it is given."
  [calls]
  (capsule-exec/capsule-exec-fn {:execute! (fn [_executor _env-id cmd _opts]
                                             (swap! calls conj cmd)
                                             {:ok? true :data {:stdout "ok" :exit-code 0}})
                                 :copy-to! (fn [& _] {:ok? true :data {}})
                                 :executor :executor :env-id "env-1" :workdir "/workspace"}))

(deftest ^{:stratum 0} claude-backend-declares-system-prompt-via-file-test
  (testing "given the claude backend → it takes the system prompt from a file"
    (is (= :file (:system-prompt-via (get impl/backends :claude))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} capsule-exec?-test
  (testing "given a capsule exec-fn, also through create-client's wrapper → capsule"
    (let [exec (recording-capsule-exec-fn (atom []))]
      (is (true? (completion/capsule-exec? exec)))
      (is (true? (completion/capsule-exec? (completion/normalize-exec-fn exec))))))
  (testing "given the host exec-fn → not a capsule"
    (is (false? (completion/capsule-exec? impl/default-exec-fn)))
    (is (false? (completion/capsule-exec? (completion/normalize-exec-fn impl/default-exec-fn))))))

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

(deftest ^{:stratum 1} capsule-client-keeps-the-system-prompt-in-argv-test
  (testing "given a client whose exec-fn runs the CLI in a task capsule → the prompt stays in argv, since the capsule need not see a file this process writes"
    (let [calls (atom [])
          _ (llm/complete (llm/create-client {:backend :claude
                                              :exec-fn (recording-capsule-exec-fn calls)})
                          {:prompt "p" :system "You are terse."})
          cmd (first @calls)]
      (is (= "You are terse." (second (drop-while #(not= "--system-prompt" %) cmd))))
      (is (not-any? #{"--system-prompt-file"} cmd))))
  (testing "given a session to resume → a capsule call starts a new one, a host call resumes it"
    (let [calls (atom [])
          _ (llm/complete (llm/create-client {:backend :claude :exec-fn (recording-capsule-exec-fn calls)})
                          {:prompt "p" :resume "session-1"})
          host (atom [])
          _ (llm/complete (recording-claude-client host) {:prompt "p" :resume "session-1"})]
      (is (not-any? #{"--resume" "session-1"} (first @calls)))
      (is (= "session-1" (second (drop-while #(not= "--resume" %) (:cmd (first @host)))))))))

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
(ns ai.miniforge.phase-software-factory.capsule-checkout-test
  "A governed run reads implement's files from the capsule's checkout, each
   cut to a byte cap. The capsule's capped reads (`gate/capsule-file-head`
   and `gate/capsule-file-bytes`) are stubbed with ones that read a map, as
   `head -c` would; their shell is covered by the gate's tests and
   `capsule_checkout_shell_integration_test`."
  (:require
   [ai.miniforge.context-pack.interface :as context-pack]
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase-software-factory.capsule-checkout :as sut]
   [ai.miniforge.phase-software-factory.capsule-reads-config :as capsule-reads]
   [ai.miniforge.phase-software-factory.implement-context :as impl-context]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.nio.charset StandardCharsets)
   (java.util Arrays Base64)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} stubbed-ctx
  "A governed run's context. Its execute-fn is never called where the
   capped read is stubbed."
  {:execution/mode            :governed
   :execution/execute-fn      (fn [& _] (throw (ex-info "the capsule's exec is stubbed" {})))
   :execution/executor        :executor
   :execution/environment-id  "env-1"
   :execution/worktree-path   "/host/worktree"
   :execution/capsule-workdir "/workspace"})

(defn- ^{:stratum 0} with-capsule-files
  "Call `f` with `gate/capsule-file-head` and `gate/capsule-file-bytes`
   reading `files` ({path content}, a string or bytes) as `head -c` of the
   cap and one byte would, and an atom of the caps they were called with."
  [files f]
  (let [caps (atom [])]
    (with-redefs [gate/capsule-file-head  (fn [_ctx path max-bytes]
                                            (swap! caps conj max-bytes)
                                            (when-let [text (get files path)]
                                              (subs text 0 (min (count text) (inc max-bytes)))))
                  gate/capsule-file-bytes (fn [_ctx path max-bytes]
                                            (swap! caps conj max-bytes)
                                            (when-let [content (get files path)]
                                              (let [^bytes b (if (string? content)
                                                               (.getBytes ^String content StandardCharsets/UTF_8)
                                                               content)]
                                                (Arrays/copyOf b (int (min (alength b) (inc max-bytes)))))))]
      (f caps))))

(defn- ^{:stratum 0} b64
  "The first `n` bytes of `text`'s UTF-8 in base64, as `gate/capsule-file-bytes`
   gets them from the capsule."
  [^String text n]
  (let [b (.getBytes text StandardCharsets/UTF_8)]
    (.encodeToString (Base64/getEncoder) (Arrays/copyOf b (int (min (alength b) n))))))

(defn- ^{:stratum 0} repeated
  "`n` copies of the character `c`, as a string."
  [n c]
  (apply str (repeat n c)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-file-past-the-byte-cap-is-read-and-kept-only-to-the-cap
  (let [cap    (sut/max-bytes-per-file)
        target (sut/capsule-target stubbed-ctx "/host/worktree")]
    (with-capsule-files {"big.clj" (repeated (* 3 cap) "x") "fits.clj" (repeated cap "y")}
      (fn [caps]
        (testing "given the default cap → the most files read at the cap fit the implement budget"
          (is (pos? cap))
          (is (<= (* cap (:max-files phase/file-context-limits))
                  (* (context-pack/phase-budget :implement) context-pack/chars-per-token))))
        (testing "given a file past the cap → read with the cap, the cap kept, truncated"
          (is (= [{:path "big.clj" :content (repeated cap "x") :truncated? true :lines 1}]
                 (sut/load-files-in-scope target ["big.clj"] {})))
          (is (= [cap] @caps)))
        (testing "given a file of exactly the cap → kept whole, not truncated"
          (is (= [false cap]
                 ((juxt :truncated? (comp count :content))
                  (first (sut/load-files-in-scope target ["fits.clj"] {}))))))
        (testing "given a cap in opts → it replaces the default"
          (reset! caps [])
          (is (= "xxx" (:content (first (sut/load-files-in-scope target ["big.clj"] {:max-bytes-per-file 3})))))
          (is (= [3] @caps)))))))

(deftest ^{:stratum 1} test-a-governed-implement-reads-its-files-from-the-capsule-within-the-cap
  (let [cap      (sut/max-bytes-per-file)
        pack     {:existing-files [{:path "src/a.clj" :content "pack"}]}
        existing #(mapv (juxt :path :content :truncated?)
                        (impl-context/resolve-existing-files % pack "/host/worktree" ["src/a.clj" "src/big.clj"]))]
    (with-capsule-files {"src/a.clj" "edited" "src/big.clj" (repeated (inc cap) "x")}
      (fn [caps]
        (testing "given a governed run → the capsule's files, each cut to the cap; the pack unread"
          (is (= [["src/a.clj" "edited" false] ["src/big.clj" (repeated cap "x") true]]
                 (existing stubbed-ctx)))
          (is (= [cap cap] @caps)))
        (testing "given a host run → the pack, and the capsule unread"
          (reset! caps [])
          (is (= [["src/a.clj" "pack" nil]] (existing (dissoc stubbed-ctx :execution/mode))))
          (is (empty? @caps)))))))

(deftest ^{:stratum 1} test-a-governed-change-is-read-whole-or-refused
  (let [target    (sut/capsule-target stubbed-ctx "/host/worktree")
        files     {"src/a.clj" "abcd" "src/new.clj" "ab" "src/big.clj" "abcde" "src/wide.clj" "\u00e9\u00e9\u00e9"}
        rehydrate (partial sut/rehydrate-files target)]
    (with-capsule-files files
      (fn [caps]
        (testing "given the shipped config → each file is read with capsule-reads.edn's cap"
          (rehydrate ["src/a.clj"] nil)
          (is (= [(:capsule/max-file-bytes capsule-reads/reads)] @caps)))))
    (with-redefs [capsule-reads/reads (assoc capsule-reads/reads :capsule/max-file-bytes 4)]
      (with-capsule-files files
        (fn [caps]
          (testing "given files within the cap → read whole with their actions; a deletion is not read"
            (is (= [{:path "src/a.clj" :content "abcd" :action :modify}
                    {:path "src/new.clj" :content "ab" :action :create}
                    {:path "gone.clj" :content "" :action :delete}]
                   (rehydrate ["src/a.clj" "src/new.clj" "gone.clj"] [:modify :create :delete])))
            (is (= [4 4] @caps)))
          (testing "given no actions → :modify"
            (is (= [:modify] (mapv :action (rehydrate ["src/a.clj"] nil)))))
          (testing "given a file one byte over the cap → refused, naming the file and the cap"
            (let [refusal (rehydrate ["src/a.clj" "src/big.clj"] nil)]
              (is (= [:exhausted {:limit :capsule/max-file-bytes :paths ["src/big.clj"] :max-bytes 4}]
                     [(:anomaly/type refusal) (:anomaly/data refusal)]))
              (is (= (messages/t :capsule/file-over-cap {:paths "\"src/big.clj\"" :max-bytes 4})
                     (:anomaly/message refusal)))))
          (testing "given a file within the cap in characters but over it in UTF-8 bytes → refused"
            (is (= ["src/wide.clj"] (get-in (rehydrate ["src/wide.clj"] nil) [:anomaly/data :paths]))))
          (testing "given a file it cannot read → refused, naming it"
            (let [refusal (rehydrate ["src/a.clj" "missing.clj" "src/big.clj"] nil)]
              (is (= [:unavailable {:paths ["missing.clj"]}]
                     [(:anomaly/type refusal) (:anomaly/data refusal)]))
              (is (= (messages/t :capsule/unreadable-files {:paths "\"missing.clj\""})
                     (:anomaly/message refusal))))))))))

(deftest ^{:stratum 1} test-a-read-that-fails-is-refused-not-taken-for-a-missing-file
  (let [rehydrate #(sut/rehydrate-files (sut/capsule-target (assoc stubbed-ctx :execution/execute-fn %)
                                                            "/host/worktree")
                                        ["src/a.clj"] [:modify])]
    (testing "given the real capped read and a capsule exec that fails or times out, exits
              nonzero for the file, or throws → refused, naming the file"
      (doseq [[outcome exec] [[:failed  (fn [& _] {:ok? false :error {:message "timed out"}})]
                              [:nonzero (fn [& _] {:ok? true :data {:exit-code 1 :stdout "" :stderr "read error"}})]
                              [:throws  (fn [& _] (throw (ex-info "exec failed" {})))]]]
        (let [refusal (rehydrate exec)]
          (is (= [:unavailable {:paths ["src/a.clj"]}]
                 [(:anomaly/type refusal) (:anomaly/data refusal)])
              (name outcome)))))
    (testing "given the same read answered → the file, so the refusals above are the exec's"
      (is (= [{:path "src/a.clj" :content "abc" :action :modify}]
             (rehydrate (fn [& _] {:ok? true :data {:exit-code 0 :stdout (b64 "abc" 3)}})))))))

(deftest ^{:stratum 1} test-a-change-past-the-file-count-is-refused-before-any-read
  (let [calls  (atom 0)
        exec   (fn [& _] (swap! calls inc) {:ok? true :data {:exit-code 0 :stdout (b64 "ab" 2)}})
        target (sut/capsule-target (assoc stubbed-ctx :execution/execute-fn exec) "/host/worktree")]
    (with-redefs [capsule-reads/reads (assoc capsule-reads/reads :capsule/max-files 2)]
      (testing "given one path more than :capsule/max-files → refused, naming the limit; the capsule not run"
        (let [refusal (sut/rehydrate-files target ["a.clj" "b.clj" "gone.clj"] [:modify :modify :delete])]
          (is (= [:exhausted {:limit :capsule/max-files :max-files 2 :file-count 3}]
                 [(:anomaly/type refusal) (:anomaly/data refusal)]))
          (is (= (messages/t :capsule/too-many-files {:file-count 3 :max-files 2})
                 (:anomaly/message refusal)))
          (is (zero? @calls))))
      (testing "given one path more than :capsule/max-files and actions that throw when realized → refused
                before the actions are touched"
        (let [actions (lazy-seq (throw (ex-info "actions realized" {})))]
          (is (= :exhausted (:anomaly/type (sut/rehydrate-files target ["a.clj" "b.clj" "c.clj"] actions))))))
      (testing "given :capsule/max-files paths → each read"
        (is (= ["ab" "ab"] (mapv :content (sut/rehydrate-files target ["a.clj" "b.clj"] nil))))
        (is (= 2 @calls))))))

(deftest ^{:stratum 1} test-a-change-past-the-total-stops-at-the-file-that-passes-it
  (let [target (sut/capsule-target stubbed-ctx "/host/worktree")
        limits (assoc capsule-reads/reads :capsule/max-file-bytes 4 :capsule/max-total-bytes 6)]
    (with-redefs [capsule-reads/reads limits]
      (with-capsule-files {"a.clj" "abcd" "b.clj" "abcd" "c.clj" "ab"}
        (fn [caps]
          (testing "given a second file past what is left of the total → refused, naming it and its limit; c.clj unread"
            (let [refusal (sut/rehydrate-files target ["a.clj" "b.clj" "c.clj"] nil)]
              (is (= [:exhausted {:limit :capsule/max-total-bytes :paths ["b.clj"] :max-bytes 6}]
                     [(:anomaly/type refusal) (:anomaly/data refusal)]))
              (is (= (messages/t :capsule/change-over-total {:paths "\"b.clj\"" :max-bytes 6})
                     (:anomaly/message refusal)))
              (is (= [4 2] @caps) "each read asks for at most what is left")))
          (testing "given files that make exactly the total → read whole"
            (reset! caps [])
            (is (= ["abcd" "ab"] (mapv :content (sut/rehydrate-files target ["a.clj" "c.clj"] nil))))
            (is (= [4 2] @caps))))))))

(deftest ^{:stratum 1} test-a-total-used-up-exactly-reads-the-next-file-at-no-bytes
  (let [files  {"a.clj" "abcd" "c.clj" "ab" "empty.clj" "" "one.clj" "x"}
        asked  (atom [])
        ;; The real capped read runs; this exec answers its `head -c N` as
        ;; the shell would, from `files`, and records each N.
        exec   (fn [_executor _env-id command _opts]
                 (let [[_ path n] (re-find #"'([^']*)' '(\d+)'$" command)]
                   (swap! asked conj n)
                   {:ok? true :data {:exit-code 0 :stdout (b64 (get files path) (parse-long n))}}))
        target (sut/capsule-target (assoc stubbed-ctx :execution/execute-fn exec) "/host/worktree")
        limits (assoc capsule-reads/reads :capsule/max-file-bytes 4 :capsule/max-total-bytes 6)]
    (with-redefs [capsule-reads/reads limits]
      (testing "given files that use up the total, then an empty file → all taken; the last read is head -c 1"
        (is (= ["abcd" "ab" ""] (mapv :content (sut/rehydrate-files target ["a.clj" "c.clj" "empty.clj"] nil))))
        (is (= ["5" "3" "1"] @asked)))
      (testing "given files that use up the total, then a one-byte file → refused past the total"
        (reset! asked [])
        (let [refusal (sut/rehydrate-files target ["a.clj" "c.clj" "one.clj"] nil)]
          (is (= [:exhausted {:limit :capsule/max-total-bytes :paths ["one.clj"] :max-bytes 6}]
                 [(:anomaly/type refusal) (:anomaly/data refusal)]))
          (is (= ["5" "3" "1"] @asked)))))))

(deftest ^{:stratum 1} test-a-limit-counts-the-bytes-read-not-their-decoded-text
  (let [target (sut/capsule-target stubbed-ctx "/host/worktree")
        ff     (byte-array 3 (byte -1))
        limits #(assoc capsule-reads/reads :capsule/max-file-bytes %1 :capsule/max-total-bytes %2)]
    (testing "given a read cut inside a character by what is left of the total → refused past the total"
      (with-redefs [capsule-reads/reads (limits 6 6)]
        (with-capsule-files {"a.clj" "ab" "w.clj" "\u00e9\u00e9\u00e9"}
          (fn [caps]
            (let [refusal (sut/rehydrate-files target ["a.clj" "w.clj"] nil)]
              (is (= [:exhausted {:limit :capsule/max-total-bytes :paths ["w.clj"] :max-bytes 6}]
                     [(:anomaly/type refusal) (:anomaly/data refusal)]))
              (is (= [6 4] @caps)))))))
    (testing "given files of bytes that are not UTF-8, within both limits → taken, each counted at its length"
      (with-redefs [capsule-reads/reads (limits 4 6)]
        (with-capsule-files {"x.bin" ff "y.bin" ff}
          (fn [_]
            (is (= ["\ufffd\ufffd\ufffd" "\ufffd\ufffd\ufffd"]
                   (mapv :content (sut/rehydrate-files target ["x.bin" "y.bin"] nil))))))))))

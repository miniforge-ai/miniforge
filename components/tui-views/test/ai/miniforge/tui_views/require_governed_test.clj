;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.require-governed-test
  "Under a user config that requires governed execution, the TUI's chat
   starts no agent CLI on the host: its client refuses the call, and the
   chat shows why."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.tui-views.interface :as sut]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} chat-reply
  "The chat's reply to one message, with the config requiring governed
   execution when `required?`. The chat's client is made as `sut/llm-client`
   makes it, with exec functions that throw instead of starting a host
   process."
  [required?]
  (let [host-start (fn [& _] (throw (ex-info "host start reached" {})))]
    (with-redefs [config/user-config-requires-governed? (constantly required?)
                  sut/llm-client (delay (llm/create-client {:exec-fn host-start :stream-exec-fn host-start}))]
      (-> (sut/handle-chat-send {:message "hi" :context {} :history []}) second :content))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-chat-under-a-config-that-requires-governed
  (testing "given that config → the chat shows the refusal, naming the config; no CLI starts"
    (let [content (chat-reply true)]
      (is (str/includes? content "[:execution :require-governed?]"))
      (is (not (str/includes? content "host start reached")))))
  (testing "given no such config → the call reaches the host CLI start, as before"
    (is (str/includes? (chat-reply false) "host start reached"))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.tui-views.require-governed-test)
  :leave-this-here)

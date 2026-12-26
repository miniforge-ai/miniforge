;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.semantic-analyzer.judge
  "One judge call against one file: build the prompt, invoke the LLM, parse
   the answer into canonical violations.

   Two modes sit side by side — one rule per call (`analyze-file`) and many
   rules per call (`analyze-file-batched`). Both are the primitives the
   scope namespaces (`changed-files`, `core`) combine.

   A call that fails, or an answer that does not parse, is a judge failure:
   one violation per rule asked about, never an empty result.

   The caller of a batched call keeps the answers it accepts in an atom,
   {[rule path content] violations}, with `keep-verdicts!`, and reads them
   with `kept-verdicts`. A judge asked the same question twice can answer
   differently, and an unchanged file must not pass one round of a gate and
   fail the next.

   Layer 0: one judge call and its outcome; the verdicts kept for a file
   Layer 1: the single-rule and batched judge calls (over Layer 0)
   Layer 2: the repo-file variant of the single-rule call (over Layer 1)"
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.compliance-scanner.interface :as scanner]
   [ai.miniforge.semantic-analyzer.limits :as limits]
   [ai.miniforge.semantic-analyzer.parsing :as parsing]
   [ai.miniforge.semantic-analyzer.prompts :as prompts]
   [ai.miniforge.semantic-analyzer.selection :as selection]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} judge-call
  "Ask the judge once with a built prompt, at `limits/judge-effort`.
   Returns {:raws [...]} with the parsed findings, or {:failure kw :detail str}
   when the call failed (`:success false`) or its answer did not parse."
  [llm-client complete-fn {:keys [system user]}]
  (let [response (complete-fn llm-client {:system   system
                                          :messages [{:role "user" :content user}]
                                          :effort   limits/judge-effort})
        content  (str (get response :content ""))
        raws     (parsing/parse-judge-response content)]
    (cond
      (false? (:success response))
      {:failure :call-failed
       :detail  (str (get-in response [:error :message] (:error response)))}

      (nil? raws)
      {:failure :unparseable
       :detail  (subs content 0 (min limits/judge-answer-excerpt-chars (count content)))}

      :else
      {:raws raws})))

(defn ^{:stratum 0} kept-verdicts
  "{rule violations} for the `rules` the `verdicts` atom has an answer for on
   this very path and content, with no violations for a rule the file passed.
   Empty when `verdicts` is nil."
  [verdicts rules file-path file-content]
  (let [answers (some-> verdicts deref)]
    (into {}
          (keep (fn [rule]
                  (when-let [violations (get answers [rule file-path file-content])]
                    [rule violations])))
          rules)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} kept-or
  "`violations` about `rules` on this path and content, except that a rule
   the `verdicts` atom holds a verdict for reports that verdict in place of
   its own violations. A violation tagged with no rule stays. `violations`
   when `verdicts` is nil."
  [verdicts rules file-path file-content violations]
  (let [kept     (kept-verdicts verdicts rules file-path file-content)
        kept-ids (into #{} (map :rule/id) (keys kept))]
    (into (into [] (mapcat val) kept)
          (remove (comp kept-ids :rule/id))
          violations)))

(defn ^{:stratum 1} analyze-file
  [llm-client complete-fn rule file-path file-content]
  (let [{:keys [raws failure detail]}
        (judge-call llm-client complete-fn
                    (prompts/build-judge-prompt rule file-path file-content))]
    (if failure
      [(parsing/judge-failure-violation rule file-path failure detail)]
      (parsing/judge-response->violations rule file-path raws))))

(defn ^{:stratum 1} analyze-file-batched
  "One judge call: a single file against MANY rules. Returns canonical violation
   maps. A violation tagged with a rule in the batch is attributed to it. A
   violation the model leaves UNPLACEABLE — no `:rule-id`, or one not in the
   batch — is FAIL-CLOSED: attributed to every rule in the batch, so a real
   finding the model forgot (or mis-)tagged is never silently dropped. It blocks
   until fixed, even if over-attributed. (With a single-rule batch this is just
   that rule.) Over-attribution is the safe direction for an acting gate;
   dropping would be a silent enforcement hole. A judge failure likewise
   blocks every rule in the batch."
  [llm-client complete-fn rules file-path file-content]
  (let [by-id (into {} (map (juxt :rule/id identity)) rules)
        {:keys [raws failure detail]}
        (judge-call llm-client complete-fn
                    (prompts/build-batched-prompt rules file-path file-content))]
    (if failure
      (mapv #(parsing/judge-failure-violation % file-path failure detail) rules)
      (vec (mapcat
            (fn [v]
              (if-let [rule (get by-id (parsing/->model-kw (:rule-id v)))]
                [(parsing/raw->violation rule file-path v)]
                (mapv #(parsing/raw->violation % file-path v) rules)))
            raws)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} keep-verdicts!
  "Keep `violations`, an accepted answer about `rules` on this path and
   content, in the `verdicts` atom: each rule's violations, none for a rule
   the file passed. A judge failure is no verdict, so an answer holding one
   keeps nothing. A verdict already kept stays: the first answer stands.
   Returns the violations the atom now holds for `rules`, so a caller whose
   answer came second reports the one kept. For an answer holding a judge
   failure, returns it with each rule the atom holds a verdict for reporting
   that verdict (see `kept-or`); `violations` when `verdicts` is nil."
  [verdicts rules file-path file-content violations]
  (if (and verdicts (not-any? :semantic/judge-failure violations))
    (let [by-rule (parsing/index-by-rule {} violations)
          answers (into {}
                        (map (fn [rule]
                               [[rule file-path file-content] (get by-rule (:rule/id rule) [])]))
                        rules)
          held    (swap! verdicts (partial merge-with (fn [kept _later] kept)) answers)]
      (into [] (mapcat #(get held [% file-path file-content])) rules))
    (kept-or verdicts rules file-path file-content violations)))

(defn ^{:stratum 2} analyze-file-in-repo
  "Analyze a single file from the repo against a rule. Selection left
   links out, so a file that is now a symbolic link, or under a directory
   that is, was changed after selection. It is not read or sent, since it
   could reach a file Git does not track, such as an ignored `.env`: it gets
   a `:symlink` judge-failure violation, which blocks the rule like any
   file the judge did not judge. A file that cannot be read for another
   reason gets an `:unreadable` one."
  [llm-client complete-fn repo-path rule f]
  (let [rel-path (selection/relativize repo-path f)
        content  (scanner/read-in-repo repo-path rel-path)]
    (if (anomaly/anomaly? content)
      [(if (= :symlink (get (:anomaly/data content) :reason))
         (parsing/judge-failure-violation rule rel-path :symlink rel-path)
         (parsing/judge-failure-violation rule rel-path :unreadable (:anomaly/message content)))]
      (analyze-file llm-client complete-fn rule rel-path content))))

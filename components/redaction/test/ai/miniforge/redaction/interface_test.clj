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
(ns ai.miniforge.redaction.interface-test
  "N3 §8 conformance — N3.SD.1 (never emit excluded values), N3.SD.3
   (substitute the marker, never omit the key)."
  (:require
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.redaction.interface :as sut]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private marker
  ;; Deliberately the literal from N3 §8.2, not (sut/marker). Reading the
  ;; marker from the policy under test would make every assertion below
  ;; agree with whatever the config says, including a config that has
  ;; drifted off the spec. The test below pins the two together.
  "[REDACTED]")

(deftest ^{:stratum 0} redaction-is-idempotent-test
  (testing "re-redacting a redacted value changes nothing"
    (let [event {:message "token sk-abcdefghijklmnopqrst" :password "p"}
          once  (sut/redact event)]
      (is (= once (sut/redact once)))
      (is (sut/clean? once)))))

(deftest ^{:stratum 0} clean-detects-unredacted-secrets-test
  (is (not (sut/clean? {:password "x"})))
  (is (not (sut/clean? "AKIAIOSFODNN7EXAMPLE")))
  (is (sut/clean? {:workflow/id "abc" :message "nothing secret here"})))

(deftest ^{:stratum 0} non-string-scalars-pass-through-test
  (testing "identifiers, counters and enums are :public class (N3 §8.4)"
    (let [event {:event/sequence-number 42 :event/type :workflow/started
                 :ok? true :ratio 0.5 :nothing nil}]
      (is (= event (sut/redact event))))))

(defrecord ^{:stratum 0} PayloadRecord [password note])

(defrecord ^{:stratum 0} Wrapper [inner])

(deftest ^{:stratum 0} secret-key?-answers-by-name-test
  (testing "a name the key patterns call secret is one, keyword or string,
            whatever its value; a reference to a secret (a _NAME suffix) or
            an ordinary name is not, and a non-name answers falsy"
    (is (true? (sut/secret-key? "DBPASSWORD")))
    (is (true? (sut/secret-key? :github_token)))
    (is (false? (sut/secret-key? "GITHUB_TOKEN_NAME")))
    (is (false? (sut/secret-key? "JAVA_HOME")))
    (is (not (sut/secret-key? 42)))))

(deftest ^{:stratum 0} secret-string?-answers-for-non-strings-test
  (testing "a predicate on the interface answers rather than throws"
    ;; Only a string can carry a secret by shape, so the answer for
    ;; anything else is no — not an NPE.
    (is (false? (sut/secret-string? nil)))
    (is (false? (sut/secret-string? 42)))
    (is (false? (sut/secret-string? :keyword)))
    (is (false? (sut/secret-string? {:a 1})))
    (is (true? (sut/secret-string? "AKIAIOSFODNN7EXAMPLE")))))

(defn- ^{:stratum 0} strings-in
  "Every string reachable from X — values, keys, and metadata — as text.

   Independent of printing, so it sees what pr-str hides."
  [x]
  (concat
   (when-let [m (meta x)] (strings-in m))
   (cond
     (string? x)  [x]
     (keyword? x) [(str x)]
     (symbol? x)  [(str x)]
     (map? x)     (mapcat (fn [[k v]] (concat (strings-in k) (strings-in v))) x)
     (coll? x)    (mapcat strings-in x)
     :else        [])))

(deftest ^{:stratum 0} redacted-events-still-round-trip-test
  (testing "redaction never makes an event unreadable"
    ;; N3 §4.3 makes every event durable, so a redacted event must still
    ;; serialize and read back. Naming a keyword "[REDACTED]" prints as
    ;; :[REDACTED], which edn/read-string rejects — a redacted key comes
    ;; back as a string for exactly this reason.
    (doseq [event [{"AKIAIOSFODNN7EXAMPLE" :v}
                   {(keyword "ghp_abcdefghijklmnopqrstuvwxyz0123") :v}
                   {(keyword "auth" "sk-abcdefghijklmnopqrst") :v}
                   {(symbol "xoxb-abcdefghijklmnop") :v}
                   {:password "p" :nested {:items ["AKIAIOSFODNN7EXAMPLE"]}}]]
      (let [text (pr-str (sut/redact event))]
        (is (some? (edn/read-string text))
            (str "did not read back: " text))
        (is (not (str/includes? text "AKIA"))
            (str "secret survived: " text))))))

(deftest ^{:stratum 0} boundary-cases-test
  (testing "redaction covers Clojure data, and stops there"
    ;; Not an endorsement — a record of where the guarantee ends. N3 §4.3
    ;; makes every event durable, so a conformant event contains only
    ;; values that survive pr-str and edn/read-string; none of these do.
    ;; If one ever appears in an event, this test is where to start.
    (let [secret "AKIAIOSFODNN7EXAMPLE"]
      (doseq [[what v] {"java.util.List" (doto (java.util.ArrayList.) (.add secret))
                        "java.util.Map"  (doto (java.util.HashMap.) (.put "k" secret))
                        "array"          (into-array String [secret])
                        "atom"           (atom secret)}]
        (is (identical? v (sut/redact v))
            (str what " is passed through, not walked"))))))

(deftest ^{:stratum 0} collision-disambiguation-keeps-the-collection-kind-test
  (testing "disambiguating a collection key does not coerce it"
    ;; (conj (vec k) ...) would turn every colliding collection key into
    ;; a vector — the coercion the branch exists to avoid.
    (let [a "AKIAIOSFODNN7EXAMPLE"
          b "AKIAJJJJJJJJJJJJJJJJ"]
      (doseq [[kind build pred]
              [["vector" vector                                              vector?]
               ["set"    hash-set                                            set?]
               ["queue"  #(into clojure.lang.PersistentQueue/EMPTY [%])
                #(instance? clojure.lang.PersistentQueue %)]
               ;; a list arrives as a seq from redact's seq branch, so
               ;; seq-ness is what survives here, not the concrete class
               ["list"   list                                                seq?]]]
        (let [out (sut/redact {(build a) :first (build b) :second})]
          (is (= 2 (count out)) (str kind ": both entries survive"))
          (is (every? pred (keys out)) (str kind ": both keys keep the kind"))
          (is (= #{:first :second} (set (vals out)))))))))

(deftest ^{:stratum 0} collision-search-does-not-restart-for-every-secret-key
  (doseq [input [(into {} (map (fn [i] [(format "AKIA%016d" i) i]) (range 1000)))
                 (into {} (for [i (range 500) secret ["AKIAIOSFODNN7EXAMPLE" (sut/marker)]]
                            [{:value secret :ai.miniforge.redaction.core/disambiguator i}
                             [i secret]]))]]
    (let [size (count input)
          probes (atom 0)
          original-contains? contains?
          output (with-redefs [clojure.core/contains? (fn [coll key]
                                                        (swap! probes inc)
                                                        (original-contains? coll key))]
                   (sut/redact input))]
      (is (= size (count output)))
      (is (= (frequencies (map sut/redact (vals input))) (frequencies (vals output))))
      (is (sut/clean? output))
      (is (< @probes (* 10 size)) "Collision lookup work must grow linearly."))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} marker-is-the-one-N3-mandates-test
  (testing "N3 §8.2 names the marker; the config may not choose another"
    (is (= marker (sut/marker)))))

(deftest ^{:stratum 1} secret-naming-key-redacts-its-value-test
  (testing "a password is detectable only by its key — no value pattern matches it"
    (is (= {:password marker} (sut/redact {:password "hunter2"})))
    (is (= {:api-key marker} (sut/redact {:api-key "plainish"})))
    (is (= {"AWS_SECRET_ACCESS_KEY" marker}
           (sut/redact {"AWS_SECRET_ACCESS_KEY" "abc"}))))
  (testing "the key survives — an omitted key hides that the field existed"
    (is (contains? (sut/redact {:token "x"}) :token))))

(deftest ^{:stratum 1} secret-shaped-values-redact-anywhere-test
  (testing "recognised credential shapes"
    (is (= marker (sut/redact "AKIAIOSFODNN7EXAMPLE")))
    (is (= marker (sut/redact "sk-abcdefghijklmnopqrst")))
    (is (= marker (sut/redact "ghp_abcdefghijklmnopqrstuvwxyz0123")))
    (is (str/includes? (sut/redact "-----BEGIN RSA PRIVATE KEY-----") marker)))
  (testing "a PEM block loses its key material, not just its header"
    ;; Replacing the BEGIN line alone left the base64 body — the part
    ;; that is actually the key — sitting in the event.
    (let [body "MIIEpAIBAAKCAQEAvxQ8kZ2mNqR7wTc3d4e5f6g7h8i9j0kLmNoPqRsTuVwX"]
      (doseq [pem [(str "-----BEGIN RSA PRIVATE KEY-----\n" body
                        "\n-----END RSA PRIVATE KEY-----")
                   (str "-----BEGIN PRIVATE KEY-----\n" body
                        "\n-----END PRIVATE KEY-----")
                   ;; truncated: a key without its END marker is still a key
                   (str "-----BEGIN OPENSSH PRIVATE KEY-----\n" body)]]
        (let [out (sut/redact pem)]
          (is (str/includes? out marker))
          (is (not (str/includes? out body))
              "the base64 key material must not survive")))))
  (testing "connection string with inline credentials"
    (is (str/includes? (sut/redact "postgres://user:pw@host/db") marker))
    (is (not (str/includes? (sut/redact "redis://:s3cret@redis:6379/0") "s3cret"))
        "a password with an empty user name is still a credential")))

(deftest ^{:stratum 1} free-text-keeps-its-sentence-test
  (testing "only the secret is replaced, so the message stays auditable"
    (let [out (sut/redact "Running deploy.sh with AKIAIOSFODNN7EXAMPLE now")]
      (is (str/includes? out "Running deploy.sh"))
      (is (str/includes? out "now"))
      (is (str/includes? out marker))
      (is (not (str/includes? out "AKIAIOSFODNN7EXAMPLE"))))))

(deftest ^{:stratum 1} nested-structures-are-walked-test
  (testing "N3 §8.1 covers any event field, however deeply nested"
    (let [event {:event/type :tool/invoked
                 :tool/args  {:command "deploy.sh"
                              :env     {:API_TOKEN "sk-abcdefghijklmnopqrst"}}
                 :items      [{:secret "s"} #{"AKIAIOSFODNN7EXAMPLE"}]}
          out   (sut/redact event)]
      (is (= marker (get-in out [:tool/args :env :API_TOKEN])))
      (is (= "deploy.sh" (get-in out [:tool/args :command]))
          "non-secret values are untouched")
      (is (= marker (get-in out [:items 0 :secret])))
      (is (contains? (get-in out [:items 1]) marker)))))

(deftest ^{:stratum 1} records-survive-redaction-test
  (testing "a record in an event payload redacts without throwing"
    ;; (empty a-record) throws UnsupportedOperationException, so rebuilding
    ;; a map onto (empty x) would crash publish! for any record payload.
    (let [out (sut/redact (->PayloadRecord "hunter2" "ok"))]
      (is (instance? PayloadRecord out) "the record type is preserved")
      (is (= marker (:password out)))
      (is (= "ok" (:note out))))))

(deftest ^{:stratum 1} other-collections-are-walked-test
  (testing "a collection outside the enumerated types is still walked"
    ;; PersistentQueue is coll? but none of map?, vector?, set? or seq?.
    ;; Enumerating concrete types leaks; this pins the fallback.
    (let [q   (into clojure.lang.PersistentQueue/EMPTY
                    ["AKIAIOSFODNN7EXAMPLE" "ok"])
          out (:q (sut/redact {:q q}))]
      (is (instance? clojure.lang.PersistentQueue out)
          "the collection type is preserved")
      (is (= [marker "ok"] (vec out))))))

(deftest ^{:stratum 1} seqs-are-redacted-eagerly-test
  (testing "no lazy seq defers redaction past emission"
    ;; A lazy seq would leave the un-redacted value reachable from its
    ;; closure, so the event would carry the secret §8.1 forbids while
    ;; still looking redacted.
    (let [src (map identity ["AKIAIOSFODNN7EXAMPLE" "plain"])
          out (:items (sut/redact {:items src}))]
      (is (list? out) "redaction produces a concrete list, not deferred work")
      (is (= [marker "plain"] (vec out))))))

(deftest ^{:stratum 1} counts-are-not-secrets-test
  (testing "a token count is a number, not a bearer token"
    ;; Miniforge tracks LLM token usage on nearly every event. Replacing
    ;; 42 with a string broke the web dashboard with a ClassCastException
    ;; before this rule existed.
    (let [out (sut/redact {:metrics {:tokens 42 :max-tokens 8000}
                           :input_tokens 17
                           :password "hunter2"})]
      (is (= 42 (get-in out [:metrics :tokens])))
      (is (= 8000 (get-in out [:metrics :max-tokens])))
      (is (= 17 (:input_tokens out)))
      (is (= marker (:password out)) "textual secrets are still redacted"))))

(deftest ^{:stratum 1} references-to-secrets-are-not-secrets-test
  (testing "a qualifier suffix makes the key a reference, not the secret"
    (let [out (sut/redact {:auth/credential-id  "cred-7"
                           :auth/token-endpoint "https://idp.example/token"
                           :session-cookie-name "sid"
                           :auth/token          "ghp_abcdefghijklmnopqrstuvwxyz0123"})]
      (is (= "cred-7" (:auth/credential-id out)))
      (is (= "https://idp.example/token" (:auth/token-endpoint out)))
      (is (= "sid" (:session-cookie-name out)))
      (is (= marker (:auth/token out))
          "an unqualified secret key is still redacted wholesale"))))

(deftest ^{:stratum 1} excluded-keys-are-still-shape-scanned-test
  (testing "excluding a key from the wholesale rule does not skip its value"
    ;; This is what makes the exclusion list safe: only the key rule is
    ;; disabled, so a secret hiding inside an excluded key is still caught.
    (let [out (sut/redact {:token-endpoint "https://x/AKIAIOSFODNN7EXAMPLE"})]
      (is (str/includes? (:token-endpoint out) marker))
      (is (not (str/includes? (:token-endpoint out) "AKIAIOSFODNN7EXAMPLE"))))))

(deftest ^{:stratum 1} no-container-lets-a-secret-through-test
  (testing "a secret survives no container type, at any nesting depth"
    ;; Defects found in review were all this shape: redaction that
    ;; looked correct but silently missed a container. Checking against
    ;; `clean?` would not catch them, since `clean?` walks with the same
    ;; code that missed them and agrees with itself.
    ;;
    ;; `strings-in` collects every string reachable from the structure,
    ;; keys and metadata included, without going through pr-str — which
    ;; prints a PersistentQueue as #object[...] and drops metadata
    ;; entirely, hiding a surviving secret in both places.
    (let [secret     "AKIAIOSFODNN7EXAMPLE"
          containers [identity
                      #(hash-map % :held-as-a-key)
                      ;; namespace position only makes sense for a string
                      #(if (string? %)
                         (hash-map (keyword % "v") :held-in-a-namespace)
                         (hash-map % :held-in-a-namespace))
                      #(hash-map (with-meta (symbol "sym") {:note %}) :held-in-key-meta)
                      #(with-meta {:carrier true} {:note %})
                      vector
                      list
                      #(hash-set %)
                      #(hash-map :v %)
                      #(sorted-map :v %)
                      #(array-map :v %)
                      #(->Wrapper %)
                      #(doall (map identity [%]))
                      #(into clojure.lang.PersistentQueue/EMPTY [%])
                      #(lazy-seq [%])]]
      (doseq [outer containers
              inner containers]
        (let [nested (outer (inner secret))
              out    (str/join " " (strings-in (sut/redact nested)))]
          (is (not (str/includes? out secret))
              (str "secret survived " (pr-str nested)))
          (is (str/includes? out marker)
              (str "no marker in " out)))))))

(deftest ^{:stratum 1} colliding-secret-keys-keep-their-values-test
  (testing "two secrets redact to the same marker without losing an entry"
    ;; The keys were secret; the values they held were not. Collapsing
    ;; them would silently drop data, which is the exact class of defect
    ;; this component keeps producing — something that looks right.
    (let [m   {"AKIAIOSFODNN7EXAMPLE" :first
               "AKIAJJJJJJJJJJJJJJJJ" :second
               "AKIAKKKKKKKKKKKKKKKK" :third}
          out (sut/redact m)]
      (is (= (count m) (count out)) "no entry is lost")
      (is (= (set (vals m)) (set (vals out))) "every value survives")
      (is (every? #(str/starts-with? % marker) (keys out))
          "every key is marked redacted")
      (is (not-any? #(str/includes? % "AKIA") (keys out))
          "no secret survives in a key"))))

(deftest ^{:stratum 1} secrets-inside-keys-test
  (testing "a keyword's namespace is as exposed as its name"
    (let [out (sut/redact {(keyword "AKIAIOSFODNN7EXAMPLE" "v") :held})]
      (is (= {"[REDACTED]/v" :held} out))))

  (testing "a symbol key's metadata is walked"
    ;; Only symbols among scalar keys can carry metadata — keywords and
    ;; strings are not IObj — but a symbol key's metadata is as reachable
    ;; as any value's.
    (let [out (sut/redact {(with-meta 'sym {:note "AKIAIOSFODNN7EXAMPLE"}) :v})]
      (is (= [{:note marker}] (map meta (keys out))))))

  (testing "colliding keys keep their type"
    ;; Appending to the string form would turn a vector key into a string
    ;; containing a printed vector — two keys from one collision ending
    ;; up as different types.
    (let [out (sut/redact {["AKIAIOSFODNN7EXAMPLE"] :a
                           ["AKIAJJJJJJJJJJJJJJJJ"] :b})]
      (is (= 2 (count out)) "both entries survive")
      (is (every? vector? (keys out)) "both keys are still vectors")
      (is (= #{:a :b} (set (vals out)))))))

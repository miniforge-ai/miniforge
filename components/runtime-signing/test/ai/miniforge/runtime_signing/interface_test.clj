;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.interface-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.runtime-signing.key-file :as key-file]
   [ai.miniforge.runtime-signing.key-material :as material]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file FileAlreadyExistsException Files LinkOption]
   [java.nio.file.attribute FileAttribute PosixFilePermissions]
   [java.sql Timestamp]
   [java.time Instant]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(defrecord ^{:stratum 0} ^:private Point [x])

(def ^{:stratum 0} grant
  {:grant/id #uuid "00000000-0000-0000-0000-000000000001"
   :grant/scope {:pr/repo "miniforge-ai/miniforge" :pr/number 7}
   :grant/expires-at (Instant/parse "2026-10-29T00:15:00Z")})

(def ^{:stratum 0} linear-time-budget-ns
  "Five seconds. Encoding 30 levels of nested map keys takes milliseconds;
   the earlier double encoding of each key took minutes."
  5000000000)

(def ^{:stratum 0} fifo-wait-ms
  "How long a key load may take on a FIFO before the test counts it as hung."
  5000)

(defn- ^{:stratum 0} key-file []
  (io/file (.toFile (Files/createTempDirectory "signing" (into-array FileAttribute [])))
           "keys" "runtime-signing.key"))

(defn- ^{:stratum 0} nan
  "A NaN boxed afresh on each call, so two of them are distinct objects."
  []
  (Double/valueOf (/ 0.0 (double (count [])))))

(defn- ^{:stratum 0} mode [file]
  (PosixFilePermissions/toString
   (Files/getPosixFilePermissions (.toPath file)
                                  (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-new-key-is-owner-only-and-stable-test
  (let [file (key-file)
        created (signing/load-or-create-key! file)]
    (is (= 32 (alength ^bytes created)))
    (is (= "rw-------" (mode file)) "created owner-only, not through the umask")
    (is (= (seq created) (seq (signing/load-or-create-key! file)))
        "an existing key is read back, never replaced")))

(deftest ^{:stratum 1} an-unsafe-key-file-is-refused-test
  (testing "given a key readable by other users → refused"
    (let [file (key-file)]
      (signing/load-or-create-key! file)
      (Files/setPosixFilePermissions (.toPath file) (PosixFilePermissions/fromString "rw-r--r--"))
      (is (anomaly/anomaly? (signing/load-or-create-key! file)))))
  (testing "given a symbolic link in place of the key → refused"
    (let [target (key-file)
          link (io/file (.getParentFile (.getParentFile target)) "linked.key")]
      (signing/load-or-create-key! target)
      (Files/createSymbolicLink (.toPath link) (.toPath target) (into-array FileAttribute []))
      (is (anomaly/anomaly? (signing/load-or-create-key! link)))))
  (testing "given a key directory other users can write → refused"
    (let [file (key-file)]
      (signing/load-or-create-key! file)
      (Files/setPosixFilePermissions (.toPath (.getParentFile file))
                                     (PosixFilePermissions/fromString "rwxrwxrwx"))
      (is (anomaly/anomaly? (signing/load-or-create-key! file)))))
  (testing "given no key yet and a key directory other users can write → refused before anything is written in it"
    (let [file (key-file)
          dir (.getParentFile file)]
      (.mkdirs dir)
      (Files/setPosixFilePermissions (.toPath dir) (PosixFilePermissions/fromString "rwxrwxrwx"))
      (is (anomaly/anomaly? (signing/load-or-create-key! file)))
      (is (empty? (.list dir)))))
  (testing "given a FIFO in place of the key → refused without blocking"
    (let [file (key-file)]
      (.mkdirs (.getParentFile file))
      (.waitFor (.start (ProcessBuilder. ["mkfifo" (str file)])))
      (is (anomaly/anomaly? (deref (future (signing/load-or-create-key! file)) fifo-wait-ms :hung)))))
  (testing "given malformed key text → refused"
    (let [file (key-file)]
      (signing/load-or-create-key! file)
      (spit file "not a key")
      (is (anomaly/anomaly? (signing/load-or-create-key! file)))))
  (testing "given a valid key followed by padding and garbage → refused"
    (let [file (key-file)]
      (signing/load-or-create-key! file)
      (spit file (str (apply str (repeat 64 "a")) (apply str (repeat 192 " ")) "garbage"))
      (is (anomaly/anomaly? (signing/load-or-create-key! file))))))

(deftest ^{:stratum 1} printer-bindings-do-not-change-signatures-test
  (let [k (signing/load-or-create-key! (key-file))
        signature (signing/sign k grant)]
    (binding [*print-length* 0 *print-level* 1 *print-namespace-maps* true
              *print-readably* false]
      (is (= signature (signing/sign k grant)))
      (is (not (signing/signed? k (assoc grant :grant/id (random-uuid)) signature))
          "a truncating printer must not make two grants sign alike")
      (is (not= (signing/sign k {:a "x, :b y"}) (signing/sign k {:a "x" :b "y"}))
          "unquoted strings must not make two maps sign alike"))))

(deftest ^{:stratum 1} distinct-values-never-share-a-signature-test
  (let [k (signing/load-or-create-key! (key-file))
        at (Instant/parse "2026-10-29T00:00:00Z")]
    (is (not= (signing/sign k #{1 1.0}) (signing/sign k #{1})))
    (is (not= (signing/sign k [1]) (signing/sign k [1.0])))
    (is (not= (signing/sign k {:x nil}) (signing/sign k {:x (symbol "nil")})))
    (is (not= (signing/sign k [(symbol "a b")]) (signing/sign k ['a 'b])))
    (is (not= (signing/sign k [:a/b]) (signing/sign k [(keyword nil "a/b")])))
    (is (thrown? Exception (signing/sign k {:x (str (char 0xd800))}))
        "malformed text is refused, not replaced with ?")
    (is (false? (signing/signed? k {:x (str (char 0xd800))} (signing/sign k {:x "?"}))))
    (let [nested (reduce (fn [inner _] {inner 1}) {:leaf 1} (range 30))
          started (System/nanoTime)]
      (is (string? (signing/sign k nested)))
      (is (< (- (System/nanoTime) started) linear-time-budget-ns)
          "map keys nested 30 deep sign in linear, not exponential, time"))
    (let [deep (reduce (fn [inner _] [inner]) 1 (range 100000))]
      (is (thrown? IllegalArgumentException (signing/sign k deep)))
      (is (false? (signing/signed? k deep (apply str (repeat 64 "0"))))
          "deeply nested untrusted input is refused, not a stack overflow"))
    (let [nans (hash-set (nan) (nan))]
      (is (= 2 (count nans)) "NaN is not equal to itself, so the set keeps both")
      (is (thrown? IllegalArgumentException (signing/sign k nans)))
      (is (false? (signing/signed? k nans (apply str (repeat 64 "0"))))))
    (testing "two separate NaN values are unequal → each is refused, so neither signature verifies the other"
      (is (not= {:x (nan)} {:x (nan)}))
      (is (thrown? IllegalArgumentException (signing/sign k {:x (nan)})))
      (is (false? (signing/signed? k {:x (nan)} (apply str (repeat 64 "0")))))
      (is (string? (signing/sign k {:x ##Inf})) "infinities equal themselves and still sign"))
    (testing "an Instant and a Date at the same moment are unequal → never one signature"
      (is (not= (signing/sign k #{at}) (signing/sign k #{(Date/from at)})))
      (is (false? (signing/signed? k {:x (Date/from at)} (signing/sign k {:x at}))))
      (is (string? (signing/sign k #{at (Date/from at)}))))
    (testing "a Timestamp is unequal to the Date at its moment → refused, never the Date's signature"
      (let [ts (Timestamp. (.toEpochMilli at))]
        (is (not= ts (Date/from at)))
        (is (thrown? IllegalArgumentException (signing/sign k {:x ts})))
        (is (false? (signing/signed? k {:x ts} (signing/sign k {:x (Date/from at)}))))
        (is (thrown? IllegalArgumentException (signing/sign k {:x (java.sql.Date. (.toEpochMilli at))})))))
    (testing "a record is unequal to the map of its fields → refused, never that map's signature"
      (is (not= (->Point 1) {:x 1}))
      (is (thrown? IllegalArgumentException (signing/sign k (->Point 1))))
      (is (thrown? IllegalArgumentException (signing/sign k {:nested [(->Point 1)]})))
      (is (false? (signing/signed? k (->Point 1) (signing/sign k {:x 1})))))
    (testing "a Float reads back from EDN as a different Double → refused"
      (is (not= (float 0.1) (read-string (pr-str (float 0.1)))))
      (is (thrown? IllegalArgumentException (signing/sign k {:x (float 0.1)})))
      (is (string? (signing/sign k {:x 0.1}))))))

(deftest ^{:stratum 1} signatures-bind-the-exact-value-test
  (let [k (signing/load-or-create-key! (key-file))
        signature (signing/sign k grant)]
    (is (signing/signed? k grant signature))
    (is (signing/signed? k (into {} (reverse (seq grant))) signature)
        "key order does not change the canonical value")
    (is (not (signing/signed? k (assoc-in grant [:grant/scope :pr/number] 8) signature)))
    (is (not (signing/signed? (signing/load-or-create-key! (key-file)) grant signature))
        "another runtime's key does not verify")
    (is (not (signing/signed? k grant nil)))
    (is (not (signing/signed? k grant (apply str (repeat 64 "0")))))))

(deftest ^{:stratum 1} within-depth-agrees-with-sign-test
  (let [k (signing/load-or-create-key! (key-file))]
    (doseq [[label wrap] [[:vector vector] [:set hash-set] [:map-key #(hash-map % 1)] [:map-value #(hash-map :v %)]]
            :let [nest (fn [levels] (reduce (fn [inner _] (wrap inner)) 1 (range levels)))]]
      (testing (str (name label) " nested 64 deep signs and 65 deep is refused, as within-depth? says")
        (is (and (signing/within-depth? (nest 64)) (string? (signing/sign k (nest 64)))))
        (is (not (signing/within-depth? (nest 65))))
        (is (thrown? IllegalArgumentException (signing/sign k (nest 65))))))
    (is (false? (signing/within-depth? (reduce (fn [inner _] [inner]) 1 (range 100000))))
        "a value deeper than the stack allows is refused, not a stack overflow")))

(deftest ^{:stratum 1} a-failed-owner-probe-is-not-remembered-test
  (with-redefs [material/known-owner (atom nil)]
    (let [dir (.getParent (.toPath (key-file)))]
      (is (thrown? Exception (material/process-owner dir))
          "no such directory yet, so the probe cannot be created")
      (Files/createDirectories dir (into-array FileAttribute []))
      (is (= (Files/getOwner dir (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
             (material/process-owner dir))
          "a later probe in a writable directory still finds the owner"))))

(deftest ^{:stratum 1} the-owner-probe-stays-out-of-the-key-directory-test
  (testing "given a key in a directory this process cannot write and no remembered owner → the key loads"
    (let [file (key-file)
          created (signing/load-or-create-key! file)]
      (Files/setPosixFilePermissions (.toPath (.getParentFile file)) (PosixFilePermissions/fromString "r-x------"))
      (with-redefs [material/known-owner (atom nil)]
        (is (= (seq created) (seq (signing/load-or-create-key! file))))))))

(deftest ^{:stratum 1} every-load-forces-the-key-directory-test
  (testing "given a key another process linked → loading it forces its directory before returning it"
    (let [file (key-file)
          created (signing/load-or-create-key! file)
          synced (atom [])]
      (with-redefs [durability/sync-ancestry! (fn [dir] (swap! synced conj dir) {:synced dir})]
        (is (= (seq created) (seq (signing/load-or-create-key! file)))))
      (is (= [(.getParentFile (.getAbsoluteFile file))] @synced))))
  (testing "given a directory that cannot be forced → no key is returned"
    (let [file (key-file)]
      (signing/load-or-create-key! file)
      (with-redefs [durability/sync-ancestry! (fn [_] (anomaly/anomaly :unavailable "sync failed" {}))]
        (is (anomaly/anomaly? (signing/load-or-create-key! file))))))
  (testing "given no key yet and a directory that cannot be forced → no key is returned"
    (with-redefs [durability/sync-ancestry! (fn [_] (anomaly/anomaly :unavailable "sync failed" {}))]
      (is (anomaly/anomaly? (signing/load-or-create-key! (key-file))))))
  (testing "given a file system without POSIX modes (Windows) → the key loads without forcing its directory"
    (let [file (key-file)
          synced (atom 0)]
      (with-redefs [material/posix-file-system? (constantly false)
                    durability/sync-ancestry! (fn [_] (swap! synced inc) (anomaly/anomaly :unavailable "no sync" {}))]
        (let [created (signing/load-or-create-key! file)]
          (is (not (anomaly/anomaly? created)))
          (is (= (seq created) (seq (signing/load-or-create-key! file))))))
      (is (zero? @synced)))))

(deftest ^{:stratum 1} a-key-is-never-written-into-an-existing-file-test
  (testing "given a file already at the temporary name → creation fails and the file is untouched"
    (let [file (key-file)
          _ (.mkdirs (.getParentFile file))
          _ (spit file "placed")]
      (is (thrown? FileAlreadyExistsException
                   (#'key-file/write-new! true (.toPath file) (.getBytes "secret"))))
      (is (= "placed" (slurp file))))))

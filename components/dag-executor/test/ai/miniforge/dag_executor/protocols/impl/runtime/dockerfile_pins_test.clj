;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.protocols.impl.runtime.dockerfile-pins-test
  "Every bundled task-image Dockerfile pins what it downloads: each image it
   names by registry, tag and digest, and each file it fetches by a sha256
   checked after the fetch in the same RUN. Nothing is piped into a shell
   or an interpreter."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pinned-ref
  "An image reference with a registry (a dot in its first segment), a tag
   and a sha256 digest."
  #"^[a-z0-9-]+\.[a-z0-9.-]+/[^\s@:]+:[^\s@:]+@sha256:[a-f0-9]{64}$")

(def ^{:stratum 0} download
  "A curl or wget in command position, up to the end of its command. A
   package list that names curl is not one; a URL held in a variable, or
   placed after the options, still is."
  #"(?:^RUN\s+|&&\s*|;\s*|\|\s*|\(\s*|\[\s*\")(?:curl|wget)\b[^&|;]*")

(def ^{:stratum 0} check
  "A sha256 check: `sha256sum -c` or `--check`."
  #"\bsha256sum\s+(?:-c|--check)\b")

(def ^{:stratum 0} piped-to-interpreter
  "A pipe into a shell or an interpreter, through sudo or env or a path.
   `| sha256sum` is not one."
  #"\|\s*(?:(?:sudo|env)\s+)*(?:\S*/)?(?:(?:ba|da|z)?sh|python\d*|node|perl|ruby)\b")

(def ^{:stratum 0} masked-check
  "What lets a failed check pass: `||` in the RUN, or `--ignore-missing`."
  #"\|\||--ignore-missing")

(def ^{:stratum 0} checked-fetch
  "A fetch checked after it, the shape each bundled download uses."
  "RUN curl -fsSLo /x https://example.test/x && echo \"$s  /x\" | sha256sum -c -\n")

(defn- ^{:stratum 0} instructions
  "The Dockerfile `text`'s instructions, trimmed, with blank and comment
   lines dropped, continuation lines joined (whitespace after the `\\` is
   allowed), and the instruction keyword upper-cased."
  [text]
  (->> (str/split-lines text)
       (remove #(or (str/blank? %) (str/starts-with? (str/trim %) "#")))
       (str/join "\n")
       (#(str/replace % #"\\[ \t]*\n" " "))
       str/split-lines
       (map #(str/replace-first (str/trim %) #"^\S+" str/upper-case))))

(defn- ^{:stratum 0} image-refs
  "Each image reference in `steps` that is not an earlier stage's name:
   FROM's first argument after its flags, and each `--from=` or `from=`."
  [steps]
  (let [stages (set (keep #(second (re-find #"(?i)^FROM\s.*\sAS\s+(\S+)$" %)) steps))
        froms  (keep #(when (str/starts-with? % "FROM ")
                        (first (remove (fn [t] (str/starts-with? t "--"))
                                       (rest (str/split % #"\s+")))))
                     steps)
        others (mapcat #(map second (re-seq #"\bfrom=([^\s,]+)" %)) steps)]
    (remove #(or (stages %) (= "scratch" %)) (concat froms others))))

(defn- ^{:stratum 0} dockerfiles
  "Each bundled Dockerfile's image key and text."
  []
  (for [[image-key {:keys [dockerfile]}] (images/task-runner-images)]
    [image-key (slurp (io/resource dockerfile))]))

(defn- ^{:stratum 0} unmatched?
  "True when some download has no check after it to match it, given the
   download count of each piece a RUN's checks split it into: counting
   from the end, the downloads outnumber the checks after them."
  [downloads-per-piece]
  (->> (reverse downloads-per-piece)
       (reductions +)
       (map-indexed (fn [checks-after downloads] (> downloads checks-after)))
       (some true?)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-instruction-reader
  (testing "given continuations, blank and comment lines, a lower-case keyword → one joined instruction each"
    (is (= ["FROM a" "RUN curl x &&    sha256sum -c -"]
           (instructions "from a\n# note\n\nrun curl x && \\  \n  # inner\n\n  sha256sum -c -\n")))))

(defn- ^{:stratum 1} violations
  "Each way the Dockerfile `text` downloads something unpinned, as a
   string naming the problem and the instruction."
  [text]
  (let [steps (instructions text)
        runs  (filter #(str/starts-with? % "RUN ") steps)]
    (concat
     (for [ref (image-refs steps) :when (not (re-matches pinned-ref ref))]
       (str "image not pinned by registry, tag and digest: " ref))
     (for [s steps :when (re-find #"^ADD\s.*(?:://|git@)" s)]
       (str "remote ADD: " s))
     (for [s steps :when (re-find piped-to-interpreter s)]
       (str "piped into a shell or interpreter: " s))
     (for [r runs :when (unmatched? (map #(count (re-seq download %)) (str/split r check -1)))]
       (str "download with no sha256 check after it: " r))
     (for [r runs :when (and (re-find download r) (re-find masked-check r))]
       (str "a failed check can pass: " r)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-every-task-image-pins-its-downloads
  (testing "given the image catalog → both bundled Dockerfiles are read"
    (is (= #{:minimal :clojure} (set (map first (dockerfiles))))))
  (doseq [[image-key text] (dockerfiles)]
    (testing (str "given " (name image-key) " → no unpinned image, download or piped install")
      (is (empty? (violations text))))))

(deftest ^{:stratum 2} test-a-checked-fetch-from-a-pinned-image-passes
  (testing "given a pinned FROM, a stage name and a fetch checked after it → no violation"
    (is (empty? (violations (str "FROM docker.io/library/alpine:3.19@sha256:" (apply str (repeat 64 "a"))
                                 " AS base\nFROM base\nCOPY --from=base /a /a\n"
                                 "RUN apk add curl jq\n" checked-fetch))))))

(deftest ^{:stratum 2} test-each-unpinned-download-is-caught
  (doseq [[label text]
          [["an image with no digest" "FROM docker.io/library/alpine:3.19\n"]
           ["a short image name" (str "FROM alpine:3.19@sha256:" (apply str (repeat 64 "a")) "\n")]
           ["a FROM with a platform flag" "FROM --platform=linux/arm64 docker.io/library/alpine:3.19\n"]
           ["an image in COPY --from" "COPY --from=docker.io/library/alpine:3.19 /a /a\n"]
           ["an image in a RUN mount" "RUN --mount=type=bind,from=alpine,target=/m true\n"]
           ["a remote ADD" "ADD https://example.test/x /x\n"]
           ["curl piped to bash" "RUN curl -fsSL https://example.test/i | bash -\n"]
           ["a file piped to sudo sh" "RUN cat /i.sh | sudo /bin/sh\n"]
           ["a file piped to python" "RUN cat /i.py | env python3\n"]
           ["an unchecked curl" "RUN apk add curl && curl -fsSLo /x https://example.test/x\n"]
           ["a curl with its URL first" "RUN curl https://example.test/x -o /x\n"]
           ["an unchecked wget" "RUN wget -qO /x https://example.test/x\n"]
           ["a lower-case run" "run curl -fsSLo /x https://example.test/x\n"]
           ["an exec-form curl" "RUN [\"curl\", \"-fsSLo\", \"/x\", \"https://example.test/x\"]\n"]
           ["a curl on a continuation line" "RUN true && \\ \n\n    curl -fsSLo /x https://example.test/x\n"]
           ["a check before the fetch" "RUN echo \"$s  /x\" | sha256sum -c - && curl -fsSLo /x https://example.test/x\n"]
           ["two fetches, one check" (str/replace checked-fetch "&& echo" "&& curl -fsSLo /y https://example.test/y && echo")]
           ["a check that cannot fail" (str/replace checked-fetch "-c -" "-c - || true")]
           ["a check that skips missing files" (str/replace checked-fetch "-c -" "-c --ignore-missing -")]]]
    (testing (str "given " label " → a violation")
      (is (seq (violations text)) text))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.dockerfile-pins-test)
  :leave-this-here)

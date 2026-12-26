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
(ns ai.miniforge.pr-lifecycle.fix-helpers-test
  "Which helper commands the fix loop refuses: shell syntax, a program
   that does not resolve outside the worktree and its git dirs, a path
   inside them as written, a word naming one, git given a config option,
   ssh given -F or an -o setting off its list, an unsafe PATH or exec
   path, an ext:: transport, a remote's vcs, each key the host git guard
   watches, a link chain through the worktree, a PATH file the shell or
   git skips that hides the one they run. Files in a temp layout stand
   in for PATH, git's exec path and the home directory."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [ai.miniforge.pr-lifecycle.fix-helper-rules :as rules]
   [ai.miniforge.pr-lifecycle.fix-helpers :as sut]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} layout!
  "A temp directory, returned as a string, holding the worktree repo/
   (git dir repo/.git, scripts/x, scripts/key, x.js, and links bin/x to
   opt/gh and d to opt/tools, both outside), a git dir outside it
   (gitdir/hooks/x), PATH programs bin/{git-lfs,sh,ssh,node,python3,perl,
   env,stdbuf,xargs,git} and bin/py, a link to bin/python3, an exec path
   exec/git-credential-osxkeychain, opt/gh, opt/tools/helper.py,
   .ssh/id_ed25519, a sibling repo-other/x, and link, a symbolic link to
   repo/scripts/x. Every file is executable by its owner, as programs on
   PATH must be."
  []
  (let [base (str (fs/create-temp-dir {:prefix "fix-helpers-"}))]
    (doseq [rel ["repo/.git/HEAD" "repo/scripts/x" "repo/scripts/key" "repo/x.js" "gitdir/hooks/x"
                 "bin/git-lfs" "bin/sh" "bin/ssh" "bin/node" "bin/python3" "bin/perl" "bin/env"
                 "bin/stdbuf" "bin/xargs" "bin/git"
                 "exec/git-credential-osxkeychain" "opt/gh" "opt/tools/helper.py" ".ssh/id_ed25519"
                 "repo-other/x"]
            :let [f (io/file base rel)]]
      (io/make-parents f)
      (spit f "")
      (.setExecutable f true))
    (fs/create-sym-link (fs/path base "link") (fs/path base "repo" "scripts" "x"))
    (fs/create-sym-link (fs/path base "bin" "py") (fs/path base "bin" "python3"))
    (fs/create-dirs (fs/path base "repo" "bin"))
    (fs/create-sym-link (fs/path base "repo" "bin" "x") (fs/path base "opt" "gh"))
    (fs/create-sym-link (fs/path base "repo" "d") (fs/path base "opt" "tools"))
    base))

(defn- ^{:stratum 0} ctx
  "The context of base/repo, with git dirs repo/.git and gitdir, HOME
   base, PATH `path` and exec path base/exec."
  [base path]
  (sut/context (str base "/repo") [(str base "/repo/.git") (str base "/gitdir")]
               {"HOME" base "PATH" path} (str base "/exec")))

(deftest ^{:stratum 0} test-the-rules-file-is-checked-against-its-schema
  (testing "given the shipped rules → they load; given a key left out, an unknown key, a name list that is not a vector of strings, an empty or whitespace-only name or option, an ssh setting neither :value nor :path, or no link limit → each throws"
    (is (seq (:fix-helpers/interpreters @rules/helper-rules)))
    (doseq [bad [(dissoc @rules/helper-rules :fix-helpers/git-options)
                 (assoc @rules/helper-rules :fix-helpers/extra [])
                 (assoc @rules/helper-rules :fix-helpers/interpreters "sh")
                 (assoc-in @rules/helper-rules [:fix-helpers/code-options :long] [""])
                 (assoc @rules/helper-rules :fix-helpers/ssh-refused-options "")
                 (assoc @rules/helper-rules :fix-helpers/interpreters [" "])
                 (assoc-in @rules/helper-rules [:fix-helpers/code-options :long] ["\t"])
                 (assoc-in @rules/helper-rules [:fix-helpers/code-options :short] " ")
                 (assoc @rules/helper-rules :fix-helpers/ssh-argument-options " ")
                 (assoc @rules/helper-rules :fix-helpers/ssh-config-keys {"Port" :command})
                 (assoc @rules/helper-rules :fix-helpers/ssh-config-keys {" " :value})
                 (assoc @rules/helper-rules :fix-helpers/max-links 0)]]
      (is (thrown? Exception (rules/checked-rules (pr-str bad))) (pr-str (keys bad))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-each-key-the-guard-watches-is-a-program-key
  (testing "given a key of each kind the host git guard watches (`dag/command-config-keys`), set to a worktree program → each a program key, and refused"
    (let [base (layout!)
          c (ctx base (str base "/bin"))
          ks ["core.hookspath" "core.fsmonitor" "core.sshcommand" "core.askpass" "core.gitproxy" "core.pager"
              "core.editor" "core.alternaterefscommand" "gc.recentobjectshook" "uploadpack.packobjectshook"
              "hook.lint.command" "hook.command" "include.path" "includeif.gitdir:/work/.path" "sequence.editor"
              "pager.log" "alias.st" "interactive.difffilter" "credential.helper"
              "credential.https://example.invalid.helper" "gpg.program" "gpg.ssh.program"
              "gpg.ssh.defaultkeycommand" "filter.lfs.clean" "filter.lfs.smudge" "filter.lfs.process"
              "diff.external" "diff.pdf.textconv" "diff.pdf.command" "merge.ours.driver" "difftool.vim.cmd"
              "mergetool.vim.path" "tar.tar.xz.command" "remote.origin.uploadpack" "remote.origin.receivepack"
              "remote.origin.vcs" "man.viewer" "man.custom.cmd" "browser.firefox.path" "web.browser"
              "help.browser" "instaweb.browser" "instaweb.httpd" "guitool.lint.cmd" "trailer.sign.command"
              "trailer.sign.cmd" "imap.tunnel" "sendemail.tocmd" "sendemail.work.cccmd" "sendemail.headercmd"
              "sendemail.sendmailcmd" "sendemail.smtpserver"]]
      (try
        (is (every? (fn [p] (some #(re-matches (re-pattern p) %) ks)) dag/command-config-keys)
            "a key here for each of the guard's patterns")
        (doseq [k ks]
          (is (sut/program-key? k) k)
          (is (sut/refused? c k (cond (str/starts-with? k "alias.") "!scripts/x"
                                      (str/ends-with? k ".smtpserver") "~/repo/scripts/x"
                                      :else "scripts/x"))
              k))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-each-way-around-the-helper-check-is-refused
  (testing "given shell syntax, a worktree file reached through ~, an interpreter, an option, a case change or a link, a git dir, an unresolved name, the added keys, ext::, a credential helper found only as a bare program, a credential alias, an interpreter loading code from the worktree, also behind a launcher not on the list, an interpreter reading its stdin, also behind a launcher, a hook command, a key with a line separator, a remote's vcs, ssh given -F anywhere in a cluster, a setting not on the list, in any case or form, also in a cluster or after the host, or none, or a path setting naming the worktree or a git dir, also by a bare name, a send-email server that is a worktree path, a worktree file joined after a later letter of a cluster, a leading ! for a key that is not an alias or credential helper, a non-shell alias giving git a config option, also quoted, or naming a worktree or git dir path, or that git cannot split → each refused"
    (let [base (layout!)
          c (ctx base (str base "/bin"))
          _ (fs/create-sym-link (fs/path base "stdin") (fs/path "/dev/stdin"))]
      (try
        (doseq [[k v] [["filter.x.clean" "$PWD/scripts/x"]
                       ["filter.x.clean" "git-lfs filter-process $PWD/x"]
                       ["filter.x.clean" "git-lfs `scripts/x`"]
                       ["filter.x.clean" "git-lfs ~/repo/scripts/x"]
                       ["filter.x.clean" "node x.js"]
                       ["filter.x.clean" (str/replace (str base "/repo/scripts/x") "/repo/" "/REPO/")]
                       ["filter.x.clean" (str base "/link")]
                       ["filter.x.clean" "scripts/x"]
                       ["filter.x.clean" (str "sh " base "/gitdir/hooks/x")]
                       ["filter.x.clean" "~other/x"]
                       ["core.sshcommand" "ssh -i./scripts/key"]
                       ["core.sshcommand" "ssh -oIdentityFile=scripts/key"]
                       ["credential.helper" "nosuch"]
                       ["credential.https://example.invalid.helper" "!sh scripts/x"]
                       ["core.editor" "node x.js"]
                       ["sequence.editor" "scripts/x"]
                       ["core.pager" "scripts/x"]
                       ["pager.log" "scripts/x"]
                       ["interactive.difffilter" "node x.js"]
                       ["uploadpack.packobjectshook" "scripts/x"]
                       ["remote.origin.url" "ext::sh -c x"]
                       ["url.ext::sh -c x.insteadof" "https://example.invalid/"]
                       ["credential.helper" "git-lfs"]
                       ["alias.credential-x" "!sh ./x"]
                       ["alias.credential-x" "status"]
                       ["alias.x" "!sh ./scripts/x"]
                       ["filter.x.clean" "python3 -m mod"]
                       ["filter.x.clean" "node x"]
                       ["filter.x.clean" "perl -Ilib x.pl"]
                       ["filter.x.clean" "sh -c '. ./x'"]
                       ["filter.x.clean" (str "python3 -m " base "/opt/gh")]
                       ["filter.x.clean" (str "sh -ec " base "/opt/gh")]
                       ["filter.x.clean" (str "node --require=" base "/opt/gh " base "/opt/tools/helper.py")]
                       ["filter.x.clean" "py -m mod"]
                       ["filter.x.clean" "env python3 -m mod"]
                       ["filter.run.clean" "sh %f"]
                       ["filter.x.clean" "sh"]
                       ["diff.x.textconv" "python3"]
                       ["filter.x.clean" "stdbuf -o0 python3 -m mod"]
                       ["filter.x.clean" "stdbuf py -m mod"]
                       ["filter.x.clean" "xargs -I% %"]
                       ["filter.x.clean" "sh -s /dev/null"]
                       ["filter.x.clean" (str "sh -s " base "/opt/tools/helper.py")]
                       ["filter.x.clean" (str "python3 -i " base "/opt/tools/helper.py")]
                       ["filter.x.clean" (str "python3 - " base "/opt/tools/helper.py")]
                       ["filter.x.clean" (str "node --interactive " base "/opt/tools/helper.py")]
                       ["filter.x.clean" "sh /dev/stdin"]
                       ["filter.x.clean" (str "sh " base "/stdin")]
                       ["filter.x.clean" (str base "/opt/gh ~nosuchuser/x")]
                       ["filter.x.smudge" "scripts/x"]
                       ["core.askpass" "scripts/x"]
                       ["core.gitproxy" "scripts/x"]
                       ["core.fsmonitor" "scripts/x"]
                       ["gpg.program" "scripts/x"]
                       ["gpg.ssh.defaultkeycommand" "scripts/x"]
                       ["diff.external" "scripts/x"]
                       ["diff.x.command" "scripts/x"]
                       ["merge.x.driver" "scripts/x"]
                       ["remote.origin.receivepack" "scripts/x"]
                       ["remote.origin.uploadpack" "scripts/x"]
                       ["remote.origin.pushurl" "ext::sh -c x"]
                       ["url.ext::sh -c x.pushinsteadof" "https://example.invalid/"]
                       ["alias.l" "!git -c core.pager=less log"]
                       ["filter.x.clean" (str base "/opt/gh git -c a=b")]
                       ["filter.x.clean" (str "env " base "/bin/sh")]
                       ["hook.x.command" "scripts/x"]
                       ["hook.command" "scripts/x"]
                       ["filter.a\u2028b.clean" "scripts/x"]
                       ["remote.a\u2028b.url" "ext::sh -c x"]
                       ["url.ext::a\u2028b.insteadof" "https://example.invalid/"]
                       ["remote.origin.vcs" "git-lfs"]
                       ["core.sshcommand" "ssh -o ProxyCommand=nc"]
                       ["core.sshcommand" "ssh -vF /etc/ssh/ssh_config"]
                       ["core.sshcommand" "ssh -voProxyCommand=nc"]
                       ["core.sshcommand" "ssh -o ProxyCommand nc"]
                       ["core.sshcommand" "ssh -o proxycommand=nc"]
                       ["core.sshcommand" "ssh -o PermitLocalCommand=yes"]
                       ["core.sshcommand" "ssh -p 22 -o"]
                       ["core.sshcommand" (str "ssh -o IdentityFile=" base "/repo/key")]
                       ["core.sshcommand" "ssh -o IdentityFile scripts/key"]
                       ["core.sshcommand" (str "ssh -oUserKnownHostsFile=" base "/gitdir/known")]
                       ["core.sshcommand" "ssh -o IdentityFile=id_key"]
                       ["core.sshcommand" "ssh -o UserKnownHostsFile known"]
                       ["core.sshcommand" "ssh git@example.invalid -F /etc/ssh/x"]
                       ["filter.x.clean" (str base "/opt/gh -vFx.js")]
                       ["sendemail.smtpserver" (str base "/repo/scripts/x")]
                       ["filter.x.clean" "!/usr/bin/ssh"]
                       ["filter.x.clean" (str "!" base "/opt/gh")]
                       ["core.pager" (str "!" base "/opt/gh")]
                       ["alias.x" "-c core.sshCommand=./scripts/x ls-remote origin"]
                       ["alias.x" "\"-c\" core.pager=x log"]
                       ["alias.x" "--exec-path=/usr/lib log"]
                       ["alias.x" "log 'unclosed"]
                       ["alias.x" "\\-c core.pager=x log"]
                       ["alias.x" "-C scripts/sub status"]
                       ["alias.x" (str "--git-dir=" base "/gitdir log")]]]
          (is (sut/refused? c k v) (pr-str [k v])))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-each-listed-rule-refuses-a-helper
  (testing "given each shell character alone; each code option and interpreter, with a script outside; each project runner, whatever its arguments; git with each config option → each refused"
    (let [base (layout!)
          c (ctx base (str base "/bin"))
          gh (str base "/opt/gh ")
          script (str " " base "/opt/tools/helper.py")]
      (try
        (doseq [v (concat (map #(str gh "a" % "b") "$`;|&()<>\n\r\\\"'*?[]{}")
                          (map #(str "python3 -" % script) "cemrIMpsifEl")
                          (map #(str "node --" % script) ["eval" "require" "import" "loader" "experimental-loader"
                                                          "print" "rcfile" "init-file" "interactive" "file" "exec"
                                                          "load" "include"])
                          [(str gh "lua -lmod" script) (str gh "gawk --file=-" script)]
                          (map #(str gh % " mod") ["sh" "bash" "dash" "zsh" "ksh" "python3.12" "node" "perl5" "ruby3"
                                                   "php8" "lua5.4" "Rscript" "pwsh" "tclsh8.6" "env" "nice" "nohup"
                                                   "timeout" "xargs" "awk" "gawk" "mawk" "nawk" "sed" "gsed"
                                                   "expect" "osascript" "java" "go" "deno" "bun"
                                                   "ksh93" "mksh" "oksh" "ash" "yash" "posh" "csh" "tcsh" "fish"
                                                   "busybox" "pypy3" "micropython" "jython" "nodejs" "jruby"
                                                   "luajit" "wish8.6"])
                          (map #(str gh % script) ["bb" "clojure" "clj" "lein" "npm" "npx" "yarn" "pnpm" "corepack"
                                                   "deno" "bun" "cargo" "mvn" "gradlew" "ant" "sbt" "rake" "bundle"
                                                   "composer" "mix" "dotnet" "just" "task" "poetry" "pipenv" "uvx"
                                                   "tox" "nox" "make" "gmake"])
                          (map #(str "git " % " log") ["-c" "--config-env" "--config-env=core.pager=PAGER"
                                                       "--exec-path" "--exec-path=/usr/lib"]))]
          (is (sut/refused? c "filter.x.clean" v) (pr-str v)))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-a-path-is-inside-by-where-it-is-written
  (testing "given a program or word whose path passes through the worktree or a git dir as written: a link there to a file outside, a path with .., also one that stays outside or that a link outside takes back into the worktree, a file not there yet, a relative path, a bare word naming a link there, a worktree file behind ! → each refused"
    (let [base (layout!)
          c (ctx base (str base "/bin"))
          gh (str base "/opt/gh ")]
      (try
        (fs/create-dirs (fs/path base "outside"))
        (fs/create-sym-link (fs/path base "outside" "link") (fs/path base "repo-other"))
        (doseq [v ["bin/x" (str base "/repo/bin/x") (str base "/repo/d/../../opt/gh") (str base "/opt/tools/../gh")
                   (str gh base "/outside/link/../repo/scripts/missing")
                   (str gh base "/repo/bin/x") (str gh base "/repo/d/../../opt/gh")
                   (str gh base "/repo/missing") (str gh base "/gitdir/missing") (str gh "scripts/missing")
                   (str gh "~/repo/missing") (str gh "--file=" base "/repo/missing")
                   (str gh "d") (str gh "--x=!x.js") (str gh "alias.x=!./scripts/x")]]
          (is (sut/refused? c "filter.x.clean" v) v))
        (testing "given an interpreter's script reached through a link in the worktree → refused"
          (let [ws ["sh" (str base "/repo/bin/x")]]
            (is (sut/interpreter-refused? c ws (map #(helper-paths/program-path c false %) ws)))))
        (testing "given a PATH entry or an exec path in the worktree that does not exist yet → a bare name is refused"
          (is (sut/refused? (ctx base (str base "/repo/missing-bin:" base "/bin"))
                            "filter.lfs.process" "git-lfs filter-process"))
          (is (sut/refused? (sut/context (str base "/repo") [] {"HOME" base "PATH" (str base "/bin")}
                                         (str base "/repo/missing-exec"))
                            "filter.lfs.process" "git-lfs filter-process")))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-programs-outside-the-checkout-are-accepted
  (testing "given a bare name on PATH or, for a credential helper, git-credential-<name> on the exec path; an absolute program; arguments outside, also joined to an option; git with no config option, also in a quoting alias; ssh with options other than -F and settings on the list in either form, also in a cluster, a path one naming a file outside; a send-email server that is a host name, also one written as a relative path; an alias quoting an argument that holds -c; git booleans; keys that run nothing → each accepted"
    (let [base (layout!)
          c (ctx base (str base "/bin"))]
      (try
        (doseq [[k v] [["filter.lfs.process" "git-lfs filter-process"]
                       ["filter.lfs.clean" "git-lfs clean -- %f"]
                       ["credential.helper" "osxkeychain"]
                       ["credential.https://github.com.helper" (str "!" base "/opt/gh auth git-credential")]
                       ["credential.https://github.com.helper" ""]
                       ["core.sshcommand" "ssh -i ~/.ssh/id_ed25519"]
                       ["filter.x.clean" (str "sh " base "/repo-other/x")]
                       ["core.fsmonitor" "true"]
                       ["pager.log" "off"]
                       ["filter.lfs.required" "true"]
                       ["remote.origin.url" "https://example.invalid/repo.git"]
                       ["filter.x.clean" (str base "/bin/python3 " base "/opt/tools/helper.py")]
                       ["alias.co" "checkout"]
                       ["alias.x" (str "!" base "/opt/gh pr status")]
                       ["filter.x.clean" (str base "/bin/stdbuf -o0 " base "/bin/python3 " base "/opt/tools/helper.py")]
                       ["alias.l" "!git log --oneline"]
                       ["core.sshcommand" "ssh -oIdentityFile=~/.ssh/id_ed25519"]
                       ["core.sshcommand" (str "ssh -i" base "/.ssh/id_ed25519")]
                       ["core.sshcommand" "ssh -v -p 22 -i/opt/keys/id_ed25519"]
                       ["core.sshcommand" "ssh -o IdentitiesOnly=yes -i ~/.ssh/key"]
                       ["core.sshcommand" "ssh -o IdentitiesOnly yes -o StrictHostKeyChecking=accept-new"]
                       ["core.sshcommand" "ssh -voPort=22 -o UserKnownHostsFile=/dev/null"]
                       ["core.sshcommand" (str "ssh -o identityfile " base "/.ssh/key")]
                       ["alias.lg" "log --pretty='%h %s' --graph"]
                       ["sendemail.smtpserver" "smtp.example.invalid"]
                       ["sendemail.work.smtpserver" "scripts/x"]
                       ["alias.s" "log --format='x -c y'"]
                       ["alias.s" "log --format=\"x -c y\""]]]
          (is (not (sut/refused? c k v)) (pr-str [k v])))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-an-unsafe-path-refuses-bare-names
  (testing "given an empty or relative PATH entry, or one in the worktree → a bare name is refused, and an absolute program, which does not search PATH, is not"
    (let [base (layout!)]
      (try
        (doseq [path [(str base "/bin:") (str "bin:" base "/bin") (str base "/repo/scripts:" base "/bin")]]
          (is (sut/refused? (ctx base path) "filter.lfs.process" "git-lfs filter-process") path))
        (is (not (sut/refused? (ctx base (str base "/bin:")) "filter.x.clean" (str base "/opt/gh"))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-a-file-the-path-lookup-skips-hides-nothing
  (testing "given a file without execute permission, which the shell and git skip, ahead of a link into the worktree or a program → it hides neither; given lookups by the shell and git that pick different files → the name resolves to none"
    (let [base (layout!)
          dir #(str base "/" %)
          on #(ctx base (str/join ":" (map dir %)))]
      (try
        (run! #(fs/create-dirs (dir %)) ["skipped" "linked" "first"])
        (run! #(spit (dir %) "") ["skipped/helper" "skipped/git-lfs"])
        (fs/create-sym-link (fs/path base "linked" "helper") (fs/path base "repo" "scripts" "x"))
        (is (sut/refused? (on ["skipped" "linked"]) "filter.x.clean" "helper"))
        (fs/create-dirs (dir "dirs/helper"))
        (is (sut/refused? (on ["dirs" "linked"]) "filter.x.clean" "helper") "a directory on PATH hides nothing")
        (is (nil? (helper-paths/program-path (on ["skipped"]) false "helper")))
        (is (= (helper-paths/real-path (dir "bin/git-lfs")) (helper-paths/program-path (on ["skipped" "bin"]) false "git-lfs")))
        (spit (dir "first/git-lfs") "")
        (.setExecutable (io/file (dir "first/git-lfs")) true)
        (is (= (helper-paths/real-path (dir "first/git-lfs")) (helper-paths/program-path (on ["first" "bin"]) false "git-lfs")))
        (with-redefs [helper-paths/owner-executable? #(not (str/starts-with? (str %) (dir "first")))]
          (is (nil? (helper-paths/program-path (on ["first" "bin"]) false "git-lfs"))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-git-reads-the-owner-execute-bit
  (testing "given a file without, then with, its owner execute bit, and a missing file → owner-executable only with the bit"
    (let [base (layout!)
          f (io/file base "plain")]
      (try
        (spit f "")
        (is (not (helper-paths/owner-executable? f)))
        (.setExecutable f true)
        (is (helper-paths/owner-executable? f))
        (is (not (helper-paths/owner-executable? (io/file base "missing"))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-a-link-chain-is-followed-hop-by-hop
  (testing "given a link outside whose chain passes through the worktree, as a program, an argument or a bare name on PATH, also by a relative target; a link that loops; a link to no file → each refused; given a two-hop chain that stays outside → accepted"
    (let [base (layout!)
          c (ctx base (str base "/bin"))
          gh (str base "/opt/gh ")
          link! (fn [from to] (fs/create-dirs (fs/parent (fs/path base from)))
                  (fs/create-sym-link (fs/path base from) (fs/path base to)))]
      (try
        (link! "repo/shim" "opt/gh")
        (link! "chain/helper" "repo/shim")
        (link! "hop1" "hop2")
        (link! "hop2" "opt/gh")
        (link! "loop" "loop")
        (link! "dangling" "nowhere/x")
        (fs/create-sym-link (fs/path base "rel") (fs/path "repo" "shim"))
        (doseq [v [(str base "/chain/helper") (str gh base "/chain/helper") (str gh base "/loop")
                   (str gh base "/dangling") (str gh base "/rel")]]
          (is (sut/refused? c "filter.x.clean" v) v))
        (is (sut/refused? (ctx base (str base "/chain:" base "/bin")) "filter.x.clean" "helper"))
        (is (not (sut/refused? c "filter.x.clean" (str base "/hop1 " base "/hop1"))))
        (finally (fs/delete-tree base))))))

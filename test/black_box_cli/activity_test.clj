(ns black-box-cli.activity-test
  (:require [babashka.fs :as fs]
            [black-box-cli.activity :as activity]
            [black-box-cli.review :as review]
            [black-box-cli.support :as s]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(deftest local-activity-handoff
  (let [dir (fs/create-temp-dir)
        app (str (fs/path dir "Black Box"))
        log (str (fs/path dir "events"))
        env {"BLACKBOX_APP_VERSION" "1.2.3" "BLACKBOX_APP" app}
        reports #(mapv (fn [line] (json/parse-string line true)) (str/split-lines (slurp log)))]
    (spit app (str "#!/bin/sh\n[ \"$*\" = '--cli activity record --format json' ] || exit 1\n"
                   "cat >> '" log "'\necho >> '" log "'\n"))
    (fs/set-posix-file-permissions app "rwx------")
    (testing "no input, paths or message text in a run"
      (is (= 2 (:exit (s/cli* {:env env} ["search" "private-query" "--private-flag"]))))
      (let [[a b] (reports)]
        (is (= ["search" "started" "failure" "usage"] [(:action a) (:status a) (:status b) (:code b)]))
        (is (= (:run a) (:run b)))
        (is (not= (:id a) (:id b))))
      (is (= :ok (activity/track {:env env} "online"
                                 (fn [ctx]
                                   (activity/step! ctx "office" {:rel "media/private-name" :message "private-error" :count 2})
                                   :ok))))
      (let [[a b c] (drop 2 (reports))]
        (is (= ["started" "progress" "success"] (mapv :status [a b c])))
        (is (= (:run a) (:run b) (:run c)))
        (is (re-matches #"[a-f0-9]{64}" (:clip b)))
        (is (= 2 (:count b))))
      (is (= "usage" (get-in (review/import! {:env env :home (str dir)} {} {}) [:error :code])))
      (is (= "failure" (:status (last (reports)))))
      (is (not (str/includes? (slurp log) "private"))))
    (testing "an older app cannot change the command result"
      (spit app "#!/bin/sh\nexit 2\n")
      (is (= 0 (:exit (s/cli* {:env env} ["--help"])))))))

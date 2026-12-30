(ns black-box-cli.backfill-test
  "A local app stand-in and invented proxy filenames only. No server, credentials or real media."
  (:require
   [babashka.fs :as fs]
   [black-box-cli.app :as app]
   [black-box-cli.archive :as archive]
   [black-box-cli.backfill :as backfill]
   [black-box-cli.meta :as meta]
   [black-box-cli.proxies :as proxies]
   [black-box-cli.support :as s]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

(defn- runner [response]
  (let [dir (fs/create-temp-dir {:prefix "bbcli-editor-"})
        app (str (fs/path dir "BlackBox"))
        path (fn [file] (str (fs/path dir file)))]
    (spit app (str "#!/bin/sh\nd=$(dirname \"$0\")\necho \"$*\" >> \"$d/calls\"\n"
                   "cat > \"$d/body\"\ncat \"$d/reply\"\n"))
    (fs/set-posix-file-permissions app "rwxr-xr-x")
    (spit (path "reply") (json/generate-string response))
    {:run (fn [& args]
            (let [r (s/cli* {:env {"BLACKBOX_APP" app} :home (str dir)} (concat ["--format" "json" "backfill"] args))]
              (assoc (json/parse-string (:out r) true) :exit (:exit r))))
     :body #(json/parse-string (slurp (path "body")) true)
     :calls #(when (fs/exists? (path "calls")) (str/split-lines (slurp (path "calls"))))}))

(def ^:private digest (apply str (repeat 64 "a")))

(deftest scoped-retry-review-and-receipt
  (let [scope ["--month" "2024-06" "--reason" "deepgram-payment"]
        query {:selection [{:month "2024-06"}] :reason "deepgram-payment"}
        review {:month "2024-06" :reason "deepgram-payment" :files 1 :attempts 2 :steps {:transcript 1}
                :speech {:provider "deepgram" :recordings 1 :known_seconds 30 :unknown_length 0 :estimated_usd 0.0056}
                :sample ["0123456789abcdef"] :notice "Existing charges may resume."}
        {:keys [run body calls]} (runner (assoc review :state "review" :confirm digest))]
    (doseq [args [["retries"] ["retries" "--month" "2024-06"] ["retries" "--month" "2024-13" "--reason" "storage-full"]
                  ["retries" "--month" "2024-06" "--reason" "all"]
                  (concat ["retries"] scope ["--confirm" digest])
                  (concat ["retries"] scope ["--month" "2024-05"])
                  (concat ["reset-retries"] scope)
                  (concat ["reset-retries"] scope ["--confirm" "bad"])
                  (concat ["reset-retries"] scope ["--confirm" digest "--path" "other"])]]
      (is (= 2 (:exit (apply run args))) args))
    (is (empty? (calls)))
    (let [reply (apply run "retries" scope)]
      (is (= [0 1 2 digest] ((juxt :exit :files :attempts :confirm) reply)))
      (is (= (:speech review) (:speech reply)))
      (is (= (assoc query :action "retries") (body)))
      (is (= ["--cli backfill request --format json"] (calls))))
    (doseq [state ["reset" "already_reset"]]
      (let [{:keys [run body]} (runner (assoc review :state state :receipt digest :wake false))
            reply (apply run "reset-retries" (concat scope ["--confirm" digest]))]
        (is (= [0 state digest] ((juxt :exit :state :receipt) reply)))
        (is (some #(str/includes? % "normal schedule") (:help reply)))
        (is (= (assoc query :action "reset_retries" :confirm digest) (body)))))
    (let [{:keys [run]} (runner (assoc (dissoc review :speech) :state "empty" :files 0 :attempts 0 :steps {} :sample []))]
      (is (= "empty" (:state (apply run "retries" scope)))))
    (doseq [bad [{:receipt "wrong"} {:month "2024-07"} {:reason "storage-full"} {:sample []}
                 {:state "planned"} {:attempts 0} {:steps {}} {:confirm digest} {:speech nil}
                 {:speech (assoc (:speech review) :unknown_length 1)}]]
      (let [{:keys [run]} (runner (merge review {:state "reset" :receipt digest} bad))]
        (is (= "bad-reply" (get-in (apply run "reset-retries" (concat scope ["--confirm" digest])) [:error :code])))))))

(deftest calendar-scopes
  (let [scope #(backfill/selection {:opts %} true)]
    (is (= [{:month "2025-12" :days ["29" "30" "31"]} {:month "2026-01" :days ["01" "02" "03" "04"]}]
           (scope {:week "2026-01-01"})))
    (is (= [{:month "2024-02" :days ["28" "29"]} {:month "2024-03" :days ["01"]}]
           (scope {:from "2024-02-28" :to "2024-03-01"})))
    (is (= [{:month "2026-09" :days ["16" "18"]}] (scope {:day ["2026-09-18,2026-09-16" "2026-09-16"]})))
    (is (= [{:month "2026-09"} {:month "2026-10"}] (scope {:month ["2026-10" "2026-09"]})))))

(deftest server-requests-are-narrow-and-reviewed
  (let [plan {:state "planned" :work 1 :affected 1 :files 2 :confirm digest
              :steps [{:id "proxy" :todo 1 :eligible 2 :done 1 :queued 0 :paid false :usd 0 :requested true :seconds 12}]}
        {:keys [run body calls]} (runner plan)]
    (with-redefs [meta/locate (fn [_] (throw (ex-info "no local archive discovery" {})))]
      (let [result (run "plan" "--day" "2026-09-16" "--steps" "proxy" "--kinds" "audio" "--fields" "id,todo")]
        (is (= [0 digest [{:id "proxy" :todo 1}]] ((juxt :exit :confirm :steps) result)))
        (is (= ["--cli backfill request --format json"] (calls)))
        (is (= {:action "plan" :cached true :selection [{:month "2026-09" :days ["16"]}] :steps ["proxy"] :kinds ["audio"]} (body)))))
    (let [{:keys [run body]} (runner (assoc (dissoc plan :confirm) :state "queued" :ticket digest))]
      (is (= "queued" (:state (run "queue" "--month" "2026-09" "--steps" "proxy" "--confirm" digest))))
      (is (= {:action "queue" :selection [{:month "2026-09"}] :steps ["proxy"]
              :kinds ["video" "audio" "photo"] :confirm digest} (body))))))

(deftest split-proxies-and-file-previews
  (let [{:keys [run body calls]} (runner {:offset 40 :job_count 41 :affected 40 :overlap 2 :snapshot digest
                                          :jobs [{:name "Field.wav" :day "22" :kind "audio" :steps ["audio_copy"]
                                                  :held [] :covered [] :verify false}]})]
    (let [result (run "files" "--month" "2026-09" "--steps" "audio_copy,video_proxy"
                      "--offset" "40" "--fields" "name,steps")]
      (is (= [0 41 1 digest] ((juxt :exit :total :shown :snapshot) result)))
      (is (= [{:name "Field.wav" :steps ["audio_copy"]}] (:jobs result)))
      (is (= {:action "files" :cached true :split true :selection [{:month "2026-09"}] :kinds ["video" "audio" "photo"]
              :steps ["video_proxy" "audio_copy"] :offset 40} (body))))
    (doseq [args [["files" "--month" "2026-09" "--steps" "audio_copy" "--offset" "-1"]
                  ["files" "--steps" "video_proxy"]
                  ["plan" "--month" "2026-09" "--steps" "proxy,video_proxy"]
                  ["files" "--month" "2026-09" "--steps" "audio_copy" "--confirm" digest]]]
      (is (= 2 (:exit (apply run args)))))
    (is (= 1 (count (calls)))))
  (let [{:keys [run calls]} (runner {:jobs [] :job_count 0 :offset 0})]
    (is (= "unknown-field" (get-in (run "files" "--month" "2026-09" "--steps" "audio_copy" "--fields" "path")
                                   [:error :code])))
    (is (nil? (calls)))
    (is (= [0 0 []] ((juxt :total :shown :jobs) (run "files" "--month" "2026-09" "--steps" "audio_copy")))))
  (let [{:keys [run body]} (runner {:state "planned" :confirm digest :steps []})]
    (is (= 0 (:exit (run "plan" "--week" "2026-01-03" "--steps" "transcript"))))
    (is (= [true ["transcript"]] ((juxt :split :steps) (body))))
    (is (= 0 (:exit (run "queue" "--month" "2026-05" "--steps" "video_proxy" "--confirm" digest))))
    (is (= ["queue" true ["video_proxy"] digest] ((juxt :action :split :steps :confirm) (body))))))

(deftest server-queue-activity
  (let [{:keys [run body]} (runner {:queue [{:month "2026-09" :card "first" :steps ["audio_copy"] :progress {:left 2}}
                                            {:month "2026-10" :card "first" :steps ["audio_copy"]}
                                            {:month "2026-10" :steps ["photo_proxy"]}]
                                    :fileflows {:state "online" :running 3} :recent [{:outcome "done"}]})
        result (run "status")]
    (is (= {:action "activity"} (body)))
    (is (= [2 3] ((juxt :cards :total) result)))
    (is (= 2 (get-in result [:queue 0 :progress :left])))
    (is (= 3 (get-in result [:fileflows :running])))
    (is (= "done" (get-in result [:recent 0 :outcome])))))

(deftest refuses-before-contacting-the-app
  (let [{:keys [run calls]} (runner {})]
    (doseq [args [["plan" "--steps" "proxy"] ["plan" "--day" "2026-09-01"]
                  ["plan" "--month" "2026-09" "--steps" "unknown"]
                  ["plan" "--month" "2026-09" "--steps" "proxy,"]
                  ["plan" "--month" "2026-09" "--steps" "proxy" "--steps" "voices"]
                  ["scan" "--month" "2026-08" "--month" "2026-09"]
                  ["calendar" "--week" "2026-09-11" "--week" "2026-09-30"]
                  ["queue" "--month" "2026-09" "--steps" "proxy"]
                  ["queue" "--week" "2026-09-01" "--steps" "voices" "--confirm" "old"]
                  ["queue" "--month" "2026-09" "--steps" "proxy" "--confirm" digest "--kinds" "photo,other"]
                  ["calendar" "--day" "2025-02-29"] ["calendar" "--month" "2025-13"]
                  ["calendar" "--week" "2025-08-01" "--month" "2025-08"]
                  ["calendar" "--from" "2026-09-22"] ["calendar" "--from" "2026-09-22" "--to" "2026-09-01"]
                  ["calendar" "--only" "../../"] ["scan"] ["status" "--month" "2026-01"]]]
      (is (= 2 (:exit (apply run args))) args))
    (is (= 1 (:exit (run "queue" "--month" "2026-09" "--steps" "proxy" "--confirm" digest "--fields" "oops"))))
    (is (nil? (calls)))))

(deftest daily-proxy-diagnostics
  (let [{:keys [run body]} (runner {:months [{:month "2026-09" :scanned true
                                              :days [{:day "16" :proxies {:video {:done 4 :changed 1 :path_only 1 :away 1 :checked 5 :visible 5}
                                                                          :audio {:done 0 :unchecked 2}}}
                                                     {:day "17" :proxies {:video {:done 1 :unindexed 2}}}]}
                                             {:month "2026-10" :scanned false}]})
        all (run "calendar")]
    (is (= ["2026-10"] (:unscanned all)))
    (is (= {:action "days" :cached true :split true} (body)))
    (is (= [{:date "2026-09" :kind "video" :ready 5 :total 8 :visible 5 :checked 5 :missing 0 :verify 3 :away 1}
            {:date "2026-09" :kind "audio" :ready 0 :total 2 :visible nil :checked 0 :missing 0 :verify 2 :away 0}] (:coverage all)))
    (let [days (run "calendar" "--month" "2026-09" "--kinds" "video" "--fields" "date,changed,path_only")]
      (is (= [{:date "2026-09-16" :changed 1 :path_only 1} {:date "2026-09-17" :changed 0 :path_only 0}] (:coverage days)))
      (is (= {:action "days" :cached true :split true :selection [{:month "2026-09"}]} (body)))))
  (let [{:keys [run body]} (runner {:month "2026-09" :files 2})]
    (is (= 2 (:files (run "scan" "--month" "2026-09"))))
    (is (= {:action "scan" :selection [{:month "2026-09"}]} (body))))
  (let [{:keys [run]} (runner {:queue [] :installed true})]
    (is (= [0 []] ((juxt :total :queue) (run "status")))))
  (with-redefs [app/ask (fn [& _] [nil {:code "server_unreachable" :message "offline"}])]
    (is (= "server_unreachable" (-> (s/cli "backfill" "calendar" "--format" "json") :out (json/parse-string true) :error :code)))))

(deftest comparing-uses-the-same-dates-without-sending-local-inventory
  (let [{:keys [run body]} (runner {:months [{:month "2026-09" :scanned true
                                              :days [{:day "16" :proxies {:audio {:done 1 :checked 1 :visible 1}
                                                                          :video {:done 2 :checked 2 :visible 1}}}]}]})
        counts (fn [k day n] {:month "2026-09" :day day :kind k :available n :online_only 1 :empty 0})]
    (with-redefs [proxies/inventory (fn [_] {:days [(counts "video" "16" 2) (counts "photo" "16" 1) (counts "video" "17" 9)]})]
      (let [answer (run "calendar" "--compare" "--day" "2026-09-16")
            totals (run "calendar" "--compare" "--kinds" "video")]
        (is (= [2 0] (mapv :available (:coverage answer))))
        (is (= [1 0] (mapv :online_only (:coverage answer))))
        (is (= ["photo"] (mapv :kind (:local_only answer))))
        (is (= [11] (mapv :available (:coverage totals))))
        (is (= {:action "days" :cached true :split true} (body)))))
    (with-redefs [proxies/inventory (constantly nil)]
      (let [answer (run "calendar" "--compare")]
        (is (= "unavailable" (:local_folder answer)))
        (is (nil? (get-in answer [:coverage 0 :available])))
        (is (= 2 (get-in answer [:coverage 0 :ready])))))))

(deftest local-inventory-counts-metadata-only
  (let [dir (fs/create-temp-dir {:prefix "bbcli-proxies-"})
        root (fs/path dir "media_meta")
        proxy (fs/path root "proxies")
        add (fn [rel content]
              (let [p (fs/path proxy rel)]
                (fs/create-dirs (fs/parent p))
                (spit (str p) content)))
        run (fn [& args]
              (-> (s/cli* {} (concat ["--meta" (str root) "--format" "json" "backfill" "inventory"] args))
                  :out (json/parse-string true)))]
    (is (= "unavailable" (:folder (run))))
    (add "media/2026/09/16/camera/shot.MOV.proxy.mp4" "x")
    (add "media/2026/09/16/camera/a.proxy.mp4" "")
    (add "media/2026/09/16/sound/A.WAV" "x")
    (add "media/2026/09/16/images/camera/A.ARW.proxy.jpg" "x")
    (add "media/2017/9-2017/9-02-2017/file.flac" "x")
    (add "media/2026/09/16/unrelated.jpg" "x")
    (add "media/2026/09/16/._B.WAV" "x")
    (fs/create-sym-link (fs/path proxy "loop") proxy)
    (is (= {:video 2 :audio 2 :photo 1 :available 4 :online_only 0 :empty 1} (:totals (run))))
    (is (= 1 (get-in (run "--day" "2017-09-02") [:totals :audio])))
    (is (= 1 (:total (run "--week" "2026-09-17" "--kinds" "video"))))
    (is (= 0 (:total (run "--month" "2019-11"))))
    (testing "a folder outside the month's calendar is grouped with loose files"
      (add "media/2025/02/29/take.WAV" "x")
      (add "media/2024/02/29/take.WAV" "x")
      (is (= "other" (get-in (run "--month" "2025-02") [:days 0 :day])))
      (is (= "29" (get-in (run "--month" "2024-02") [:days 0 :day]))))
    (let [rel "media/2026/09/16/camera/other.MOV"]
      (add (str rel ".proxy.mov") "x")
      (is (= 3 (get-in (run) [:totals :video])))
      (is (= (str (fs/path proxy (str rel ".proxy.mov"))) (archive/proxy-of root rel))))
    (testing "an online-only entry is counted once, even if its reported size is zero"
      (with-redefs [proxies/listing (fn [_ tests] (if (= tests ["-size" "0c"]) []
                                                      [(str proxy "/media/2026/09/16/sound/A.WAV")]))]
        (when (= "Mac OS X" (System/getProperty "os.name"))
          (is (= [0 1 0] ((juxt :available :online_only :empty) (:totals (run))))))))))

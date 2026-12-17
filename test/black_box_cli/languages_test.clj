(ns black-box-cli.languages-test
  "Companion transcripts (Armenian and any other language Deepgram `multi` can't hold), language flagging, script
  mismatch detection, and the review page's font/direction/script handling. Uses invented clips and lines only."
  (:require
   [babashka.fs :as fs]
   [black-box-cli.heard :as heard]
   [black-box-cli.resolve :as resolve]
   [black-box-cli.review :as review]
   [black-box-cli.scripts :as scripts]
   [black-box-cli.support :as s]
   [black-box-cli.translations :as translations]
   [cheshire.core :as json]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.security MessageDigest)))

(def ^:private cam-rel "media/2026/09/16/src/fx3/C5274.MP4")
(def ^:private rec-rel "media/2026/09/16/audio/DJI_01.WAV")

;; Invented lines (no client data):
;; - garbled Persian/Arabic script that `multi` produces when hearing Armenian
;; - real Armenian script from a `deepgram/nova-3-hy` companion
;; - real Georgian script from a `deepgram/nova-3-ka` companion (proving generality across languages)
(def ^:private garbled-arabic "این متن اشتباه است")
(def ^:private armenian-text "Մենք սա օգտագործում ենք քանդակի համար։")
(def ^:private georgian-text "ჩვენ ამას ქანდაკებისთვის ვიყენებთ.")

(defn- sha256 [path]
  (apply str (map #(format "%02x" (bit-and % 0xff))
                  (.digest (MessageDigest/getInstance "SHA-256") (fs/read-all-bytes path)))))

(defn- main-transcript-path [meta rel]
  (fs/path meta "transcripts" "deepgram-nova-3-multi" (str rel ".json")))

(defn- companion-path [meta provider setup rel]
  (fs/path meta "transcripts" provider setup (str rel ".json")))

(defn- words-for [text start end]
  (let [ws (str/split text #"\s+")
        step (/ (- end start) (max 1 (count ws)))]
    (vec (map-indexed (fn [i w] {:w w :start (+ start (* i step)) :end (+ start (* (inc i) step))}) ws))))

(defn- write-translation!
  [meta rel sha v version cues]
  (let [root (fs/path meta "translations")
        f (fs/path root "test-model" v (str rel "." (subs sha 0 12) ".en.json"))]
    (fs/create-dirs (fs/parent f))
    (spit (str (fs/path root translations/marker)) "")
    (spit (str f)
          (json/generate-string
           {:schema "media-mgmt.translation/1" :to "en"
            :source {:rel rel :sha256 (apply str (repeat 64 "a"))}
            :transcript {:version version :sha256 sha :cues (count cues)}
            :producer {:tool "media-mgmt" :model "test-model" :made_at "2026-12-12T17:00:00Z"}
            :cues cues}))))

(defn- write-companion!
  [meta provider setup rel main-sha lang covers cues]
  (let [f (companion-path meta provider setup rel)]
    (fs/create-dirs (fs/parent f))
    (spit (str f)
          (json/generate-string
           {:schema "media-mgmt.transcript/1"
            :source {:rel rel :name (str (fs/file-name rel)) :sha256 (apply str (repeat 64 "a")) :duration 32.5}
            :producer {:tool "media-mgmt" :engine "deepgram/1" :label (str provider "/" setup)}
            :language lang
            :part_of {:version "deepgram-nova-3-multi" :sha256 main-sha}
            :covers covers
            :cues cues}))
    (sha256 f)))

(defn- garbled-meta
  "Copy of the fixture where C5274's third cue (22.2..24.55) has `multi`'s wrong Persian/Arabic text and `fa` tag,
  with sync removed unless `:keep-sync` is true."
  [& {:keys [keep-sync cue-lang] :or {keep-sync false cue-lang "fa"}}]
  (let [meta (str (fs/create-temp-dir {:prefix "bbcli-lang-meta-"}))]
    (fs/copy-tree s/fixture-meta meta)
    (let [p (main-transcript-path meta cam-rel)
          doc (json/parse-string (slurp (str p)) true)
          cue (get-in doc [:cues 2])]
      (spit (str p)
            (json/generate-string
             (update-in doc [:cues 2]
                        assoc :text garbled-arabic :language cue-lang
                        :words (words-for garbled-arabic (:start cue) (:end cue))))))
    (when-not keep-sync
      (fs/delete-tree (fs/path meta "sync")))
    meta))

(defn- runner [meta]
  (let [local (str (fs/create-temp-dir {:prefix "bbcli-lang-local-"}))
        home (str (fs/create-temp-dir {:prefix "bbcli-lang-home-"}))
        run (fn [stdin & args]
              (let [res (s/cli* {:home home :stdin stdin :env {"PATH" ""}}
                                (concat ["--meta" meta "--local" local "--format" "edn"] args))]
                (assoc (edn/read-string (:out res)) :exit (:exit res))))]
    {:run run :local local :home home}))

(defn- review-lines [local id]
  (-> (json/parse-string (slurp (str (fs/path local "reviews" id "review.json"))) true)
      :files vals first :lines))

(deftest script-mismatch-catches-wrong-scripts-for-every-language
  (testing "catches cross-script hallucinations (e.g. Arabic/Persian marked Armenian, Hebrew marked Armenian, Arabic marked English)"
    (is (true? (scripts/mismatch? "hy" garbled-arabic)))
    (is (true? (scripts/mismatch? "hy-AM" garbled-arabic)))
    (is (true? (scripts/mismatch? "hy" "שלום עולם")))
    (is (true? (scripts/mismatch? "ka" garbled-arabic)))
    (is (true? (scripts/mismatch? "el" garbled-arabic)))
    (is (true? (scripts/mismatch? "ru" garbled-arabic)))
    (is (true? (scripts/mismatch? "ar" armenian-text)))
    (is (true? (scripts/mismatch? "fa" armenian-text)))
    (is (true? (scripts/mismatch? "he" armenian-text)))
    (is (true? (scripts/mismatch? "hi" garbled-arabic)))
    (is (true? (scripts/mismatch? "th" garbled-arabic)))
    (is (true? (scripts/mismatch? "ja" garbled-arabic)))
    (is (true? (scripts/mismatch? "ko" garbled-arabic)))
    (is (true? (scripts/mismatch? "zh" garbled-arabic)))
    (is (true? (scripts/mismatch? "en" garbled-arabic)))
    (is (true? (scripts/mismatch? "it" garbled-arabic))))
  (testing "accepts matching scripts, mixed loanwords, punctuation and unknown languages"
    (is (false? (scripts/mismatch? "hy" armenian-text)))
    (is (false? (scripts/mismatch? "hy" (str armenian-text " studio"))))
    (is (false? (scripts/mismatch? "ka" georgian-text)))
    (is (false? (scripts/mismatch? "ar" garbled-arabic)))
    (is (false? (scripts/mismatch? "fa" garbled-arabic)))
    (is (false? (scripts/mismatch? "en" "We use this for a sculpture.")))
    (is (false? (scripts/mismatch? "it" "Usiamo questo per una scultura.")))
    (is (false? (scripts/mismatch? "hy" "123 ...")))
    (is (false? (scripts/mismatch? "hy" "Okay")))
    (is (false? (scripts/mismatch? "xx" garbled-arabic)))
    (is (false? (scripts/mismatch? nil garbled-arabic))))
  (testing "normalization and writing direction"
    (is (= "hy" (scripts/normalize-lang "HY-am")))
    (is (nil? (scripts/normalize-lang "?")))
    (is (nil? (scripts/normalize-lang "")))
    (is (false? (scripts/rtl? "hy")))
    (is (true? (scripts/rtl? "ar")))
    (is (true? (scripts/rtl? "fa")))
    (is (true? (scripts/rtl? "he")))))

(deftest armenian-companion-replaces-garbled-arabic-everywhere
  (let [meta (garbled-meta)
        main-sha (sha256 (main-transcript-path meta cam-rel))
        comp-sha (write-companion!
                  meta "deepgram" "nova-3-hy" cam-rel main-sha "hy"
                  [[22.0 24.8]]
                  [{:start 22.2 :end 24.55 :text armenian-text :speaker "S0" :language "hy"
                    :words (words-for armenian-text 22.2 24.55)}])
        ;; Both the companion's own v1 translation and a v2 combined translation on the main transcript exist
        _ (write-translation! meta cam-rel comp-sha "v1" "deepgram/nova-3-hy"
                              [{:i 0 :start 22.2 :end 24.55 :lang "hy" :text "We use this for a sculpture."}])
        _ (write-translation! meta cam-rel main-sha "v2" "deepgram-nova-3-multi"
                              [{:i 2 :start 22.2 :end 24.55 :lang "hy" :text "We use this for a sculpture."}])
        {:keys [run local]} (runner meta)]
    (is (= 0 (:exit (run nil "index"))))
    (testing "review gets real Armenian text, words, hy language and English translation — zero Arabic"
      (let [out (run "title: Armenian selects\nC5274.MP4 0:20-0:25\n" "review" "new" "-")
            lines (review-lines local (:id out))
            hy-line (nth lines 2)
            html (slurp (str (fs/path local "reviews" (:id out) "review.html")))]
        (is (= 0 (:exit out)))
        (is (= "hy" (:lang hy-line)))
        (is (= armenian-text (:text hy-line)))
        (is (= "We use this for a sculpture." (:en hy-line)))
        (is (nil? (:script_mismatch hy-line)))
        (is (not (str/includes? html garbled-arabic)) "no garbled Arabic anywhere in review.html")
        (is (str/includes? html armenian-text))
        (is (str/includes? html "Noto Sans Armenian"))))
    (testing "blackbox transcript shows the Armenian companion line in place of the garbled one"
      (let [out (run nil "transcript" "C5274.MP4" "--full")]
        (is (= 0 (:exit out)))
        (is (some #(= armenian-text (:text %)) (:lines out)))
        (is (not-any? #(= garbled-arabic (:text %)) (:lines out)))))
    (testing "Resolve spoken subtitles get Armenian, never Arabic, and English subtitles get English"
      (let [idx (str (fs/path local "search" "transcripts.sqlite"))
            seg {:rel cam-rel :start 20.0 :end 25.0}
            said (fn [target] (str/join " " (map first (#'resolve/words-in idx "deepgram-nova-3-multi" seg target))))]
        (is (str/includes? (said "en") "We use this for a sculpture."))
        (is (str/includes? (said "spoken") "քանդակի"))
        (is (not (str/includes? (said "spoken") "اشتباه")))))
    (testing "a stale companion whose part_of.sha256 doesn't match a changed main transcript is never applied"
      (spit (str (main-transcript-path meta cam-rel))
            (str/replace (slurp (str (main-transcript-path meta cam-rel))) "hammer drill" "rotary drill"))
      (run nil "index")
      (let [out (run "title: Changed\nC5274.MP4 0:20-0:25\n" "review" "new" "-")
            lines (review-lines local (:id out))]
        (is (not-any? #(= armenian-text (:text %)) lines))))))

(deftest any-other-language-companion-works-the-same-way
  (let [meta (garbled-meta)
        main-sha (sha256 (main-transcript-path meta cam-rel))
        comp-sha (write-companion!
                  meta "deepgram" "nova-3-ka" cam-rel main-sha "ka"
                  [[22.0 24.8]]
                  [{:start 22.2 :end 24.55 :text georgian-text :speaker "S0" :language "ka"
                    :words (words-for georgian-text 22.2 24.55)}])
        _ (write-translation! meta cam-rel comp-sha "v1" "deepgram/nova-3-ka"
                              [{:i 0 :start 22.2 :end 24.55 :lang "ka" :text "We use this for a sculpture."}])
        {:keys [run local]} (runner meta)]
    (run nil "index")
    (let [out (run "title: Georgian selects\nC5274.MP4 0:20-0:25\n" "review" "new" "-")
          line (nth (review-lines local (:id out)) 2)]
      (is (= "ka" (:lang line)))
      (is (= georgian-text (:text line)))
      (is (= "We use this for a sculpture." (:en line)))
      (is (nil? (:script_mismatch line))))))

(deftest without-companion-translation-lang-wins-and-script-mismatch-is-flagged
  ;; Even when a companion file isn't present yet (e.g. online-only in Dropbox) and only v2 exists:
  ;; 1. translation's `:lang` ("hy") beats Deepgram multi's cue `:language` ("fa")
  ;; 2. `:script_mismatch true` is set because the raw text is still Arabic/Persian
  ;; 3. Resolve spoken subtitles omit the wrong-script garble instead of burning Arabic into an Armenian subtitle
  (let [meta (garbled-meta :cue-lang "fa")
        main-sha (sha256 (main-transcript-path meta cam-rel))
        _ (write-translation! meta cam-rel main-sha "v2" "deepgram-nova-3-multi"
                              [{:i 2 :start 22.2 :end 24.55 :lang "hy" :text "We use this for a sculpture."}])
        {:keys [run local]} (runner meta)]
    (run nil "index")
    (let [out (run "title: Fallback check\nC5274.MP4 0:20-0:25\n" "review" "new" "-")
          line (nth (review-lines local (:id out)) 2)
          idx (str (fs/path local "search" "transcripts.sqlite"))
          seg {:rel cam-rel :start 20.0 :end 25.0}
          said (fn [target] (str/join " " (map first (#'resolve/words-in idx "deepgram-nova-3-multi" seg target))))]
      (is (= "hy" (:lang line)) "v2 translation's hy beats multi's fa")
      (is (true? (:script_mismatch line)) "Arabic text tagged hy is flagged as a script mismatch")
      (is (= "We use this for a sculpture." (:en line)))
      (is (str/includes? (said "en") "We use this for a sculpture."))
      (is (not (str/includes? (said "spoken") "اشتباه")) "garbled Arabic is not emitted on spoken subtitles"))))

(deftest synced-camera-and-recorder-companions-suppress-multi-garble
  (testing "recorder has Armenian companion, camera only has multi Arabic: recorder's Armenian wins, camera's Arabic dropped"
    (let [cam [{:start 22.2 :end 24.55 :text garbled-arabic :lang "fa" :words [[garbled-arabic 22.2 24.55]]}]
          rec [{:start 22.2 :end 24.55 :text armenian-text :lang "hy" :en "We use this for a sculpture."
                :from "DJI_01.WAV" :companion true :words [[armenian-text 22.2 24.55]]}]
          got (heard/fill cam (heard/from-recorders rec))]
      (is (= 1 (count got)))
      (is (= armenian-text (:text (first got))))
      (is (= "hy" (:lang (first got))))))
  (testing "camera has Armenian companion, recorder only has multi Arabic: camera's Armenian wins over recorder's Arabic"
    (let [cam [{:start 22.2 :end 24.55 :text armenian-text :lang "hy" :en "We use this for a sculpture."
                :companion true :words [[armenian-text 22.2 24.55]]}]
          rec [{:start 22.2 :end 24.55 :text garbled-arabic :lang "fa" :from "DJI_01.WAV"
                :words [[garbled-arabic 22.2 24.55]]}]
          got (heard/fill cam (heard/from-recorders rec))]
      (is (= 1 (count got)))
      (is (= armenian-text (:text (first got))))
      (is (= "hy" (:lang (first got))))))
  (testing "two recorders at the same moment, one with companion and one with multi Arabic: companion wins"
    (let [rec-a [{:start 22.2 :end 24.55 :text garbled-arabic :lang "fa" :from "A.WAV"
                  :words [[garbled-arabic 22.2 24.55]]}]
          rec-b [{:start 22.2 :end 24.55 :text armenian-text :lang "hy" :from "B.WAV" :companion true
                  :words [[armenian-text 22.2 24.55]]}]
          got (heard/from-recorders (concat rec-a rec-b))]
      (is (= 1 (count got)))
      (is (= armenian-text (:text (first got))))))
  (testing "a genuine English conversation on the camera overlapping an Armenian lav is still kept as :also"
    (let [cam [{:start 22.2 :end 24.55 :text "Bring the ladder over tomorrow please." :lang "en"
                :words [["Bring" 22.2 22.6] ["the" 22.6 22.9] ["ladder" 22.9 23.3] ["over" 23.3 23.7] ["tomorrow" 23.7 24.1] ["please." 24.1 24.55]]}]
          rec [{:start 22.2 :end 24.55 :text armenian-text :lang "hy" :from "DJI_01.WAV" :companion true
                :words [[armenian-text 22.2 24.55]]}]
          got (heard/fill cam (heard/from-recorders rec))]
      (is (= 2 (count got)))
      (is (some #(and (= "en" (:lang %)) (:also %)) got)))))

(deftest synced-recorder-companion-replaces-cameras-garbled-arabic-end-to-end
  ;; End-to-end through index + review new with sync map intact: the recorder has an Armenian companion while the
  ;; camera still has multi's garbled Arabic at the same moment. The review must show Armenian, never Arabic.
  (let [meta (garbled-meta :keep-sync true)
        rec-main-path (main-transcript-path meta rec-rel)
        rec-doc (json/parse-string (slurp (str rec-main-path)) true)
        ;; Sync map has offset_s = -13.2 (recorder_time = camera_time - 13.2): camera 22.2..24.55 = recorder 9.0..11.35
        rec-cue {:start 9.0 :end 11.35 :text garbled-arabic :speaker "S0" :language "fa"
                 :words (words-for garbled-arabic 9.0 11.35)}
        _ (spit (str rec-main-path) (json/generate-string (assoc rec-doc :cues [rec-cue])))
        rec-sha (sha256 rec-main-path)
        comp-sha (write-companion!
                  meta "deepgram" "nova-3-hy" rec-rel rec-sha "hy"
                  [[8.8 11.6]]
                  [{:start 9.0 :end 11.35 :text armenian-text :speaker "S0" :language "hy"
                    :words (words-for armenian-text 9.0 11.35)}])
        _ (write-translation! meta rec-rel comp-sha "v1" "deepgram/nova-3-hy"
                              [{:i 0 :start 9.0 :end 11.35 :lang "hy" :text "We use this for a sculpture."}])
        {:keys [run local]} (runner meta)]
    (run nil "index")
    (let [out (run "title: Synced Armenian\nC5274.MP4 0:20-0:25\n" "review" "new" "-")
          lines (review-lines local (:id out))
          at-moment (filter #(and (> (:end %) 22.0) (< (:start %) 25.0)) lines)]
      (is (= 0 (:exit out)))
      (is (some #(and (= "hy" (:lang %)) (= armenian-text (:text %)) (= "We use this for a sculpture." (:en %))) at-moment))
      (is (not-any? #(= garbled-arabic (:text %)) lines) "camera's garbled Arabic must not leak beside recorder's Armenian"))))

(deftest review-page-carries-armenian-and-multi-language-font-rules
  (let [html (review/page {:title "Languages" :read_in "en" :subtitles_in "en" :made_at "2026-12-17T00:00:00Z"
                           :groups [] :warnings [] :media [] :clips [] :files {}})]
    (is (str/includes? html "Noto Sans Armenian"))
    (is (str/includes? html "Mshtakan"))
    (is (str/includes? html ":lang(hy)"))
    (is (str/includes? html ":lang(ar), :lang(fa)"))
    (is (str/includes? html ":lang(ka)"))
    (is (str/includes? html "function scriptMismatch"))
    (is (str/includes? html "bb-cli-version"))
    (is (str/includes? html "reload skills"))))

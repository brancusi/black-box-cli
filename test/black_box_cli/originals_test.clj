(ns black-box-cli.originals-test
  (:require
   [babashka.fs :as fs]
   [black-box-cli.ids :as ids]
   [black-box-cli.support :as s]
   [black-box-cli.tools :as tools]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

(def ^:private rel "media/2026/09/16/src/fx3/C5274.MP4")

(defn- runner
  "A fixture media_meta and an invented originals root holding C5274.MP4 with an .xmp, in temporary folders."
  []
  (let [local (str (fs/create-temp-dir {:prefix "bbcli-local-"}))
        home (str (fs/create-temp-dir {:prefix "bbcli-home-"}))
        nas (str (fs/create-temp-dir {:prefix "bbcli-nas-"}))
        tmp (str (fs/create-temp-dir {:prefix "bbcli-tmp-"}))
        src (fs/path nas rel)]
    (fs/create-dirs (fs/parent src))
    (spit (str src) "invented original")
    (spit (str (fs/path (fs/parent src) "C5274.xmp")) "<xmp/>")
    (spit (str (fs/path (fs/parent src) "C5275.xmp")) "not its")
    (let [run (fn [& args]
                (let [res (s/cli* {:home home :env {"BLACKBOX_ORIGINALS" nas "TMPDIR" tmp "PATH" ""}}
                                  (concat ["--meta" s/fixture-meta "--local" local "--format" "edn"] args))]
                  (assoc (read-string (:out res)) :exit (:exit res))))]
      (run "index")
      {:nas nas :src (str src) :tmp tmp :home home :run run})))

(defn- tree [dir] (sort (map #(str (fs/relativize dir %)) (filter fs/regular-file? (file-seq (fs/file dir))))))

(deftest a-copy-with-its-sidecar
  (let [{:keys [nas tmp src run]} (runner)
        before (tree nas)
        spawned (atom [])
        out (with-redefs [tools/spawn! #(swap! spawned conj (vec %))]
              (run "original" "C5274.MP4" "--open" "--app" "Adobe Lightroom"))
        [o] (:originals out)]
    (is (= 0 (:exit out)))
    (is (= ["C5274.MP4" "C5274.xmp"] [(:file o) (:sidecars o)]) "its own .xmp, not a neighbour's")
    (is (= src (:original o)))
    (testing "the copies are in a new folder in the temporary folder; the original is only read"
      (is (str/starts-with? (:copy o) (str tmp "/black-box-originals/")))
      (is (= "invented original" (slurp (:copy o))))
      (is (fs/exists? (fs/path (fs/parent (:copy o)) "C5274.xmp")))
      (is (= before (tree nas))))
    (is (= [["/usr/bin/open" "-a" "Adobe Lightroom" (:copy o)]] @spawned))
    (testing "again: a new folder, nothing overwritten"
      (let [o2 (first (:originals (run "original" (str (ids/clip rel) ".1") "--to" tmp)))]
        (is (not= (:copy o) (:copy o2)))
        (is (= "no (add --open)" (:opened (run "original" "C5274.MP4"))))))))

(deftest what-is-refused
  (let [{:keys [nas run]} (runner)]
    (testing "a file that isn't on the NAS is named, and nothing is copied"
      (fs/delete (fs/path nas rel))
      (let [out (run "original" "C5274.MP4")]
        (is (= "invalid-originals" (-> out :error :code)))
        (is (str/includes? (first (-> out :error :problems)) "isn't at"))))
    (testing "--to on the NAS"
      (is (= "usage" (-> (run "original" "C5274.MP4" "--to" "/Volumes/x") :error :code))))))

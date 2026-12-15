;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at http://mozilla.org/MPL/2.0/.
;;
;; Copyright (c) KALEIDOS SUBSIDIARY SL

(ns frontend-tests.ui.dashboard-files-test
  (:require
   ["react-dom/server" :as rds]
   [app.main.ui.dashboard.files :as files]
   [cljs.test :as t :include-macros true]
   [cuerdas.core :as str]
   [rumext.v2 :as mf]))

(def ^:private test-routes
  #{:dashboard-recent})

(defn- render-title
  [project team-id]
  (rds/renderToStaticMarkup
   (mf/element files/project-title*
               #js {:project project
                    :teamId team-id
                    :router test-routes
                    :canEdit true
                    :editing false
                    :onProjectsClick (fn [_])
                    :onEdit (fn [])
                    :onFinish (fn [_])})))

(t/deftest project-title-renders-a-team-scoped-project-breadcrumb
  (let [team-id "team-alpha"
        markup (render-title {:id "project-1" :name "Brand system"} team-id)]
    (t/is (str/includes? markup "labels.projects"))
    (t/is (str/includes? markup "Brand system"))
    (t/is (str/includes? markup "?screen=dashboard-recent&amp;team-id=team-alpha"))))

(t/deftest project-title-renders-the-current-project-name
  (let [markup (render-title {:id "project-1" :name "Renamed project"} "team-alpha")]
    (t/is (str/includes? markup "Renamed project"))
    (t/is (not (str/includes? markup "Original project")))))

(t/deftest drafts-title-keeps-its-protected-title-without-project-navigation
  (let [markup (render-title {:id "drafts" :name "Drafts" :is-default true} "team-alpha")]
    (t/is (str/includes? markup "labels.drafts"))
    (t/is (not (str/includes? markup "projects-breadcrumb-link")))
    (t/is (not (str/includes? markup "<a ")))))

(t/deftest project-breadcrumb-is-a-keyboard-accessible-link
  (let [markup (render-title {:id "project-1" :name "Keyboard project"} "team-alpha")]
    (t/is (re-find #"<a[^>]*href=\"[^\"]+\"" markup))
    (t/is (not (str/includes? markup "tabindex=\"-1\"")))))

(t/deftest project-breadcrumb-keeps-long-project-names-in-the-document
  (let [long-name (apply str (repeat 300 "Long project name "))
        markup (render-title {:id "project-1" :name long-name} "team-alpha")]
    (t/is (str/includes? markup long-name))))

(t/deftest project-breadcrumb-destination-updates-when-the-team-changes
  (let [project {:id "project-1" :name "Brand system"}
        first-markup (render-title project "team-alpha")
        second-markup (render-title project "team-beta")]
    (t/is (str/includes? first-markup "team-alpha"))
    (t/is (not (str/includes? first-markup "team-beta")))
    (t/is (str/includes? second-markup "team-beta"))
    (t/is (not (str/includes? second-markup "team-alpha")))))

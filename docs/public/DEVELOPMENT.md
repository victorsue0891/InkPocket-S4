# 開發與測試

[專案首頁](../../README.md) · [S4 操作指南](GUIDE.md)

## 從哪裡開始改

| 想改的功能 | 入口 |
| --- | --- |
| 首頁與分頁 | [MainActivity](../../app/src/main/java/tw/inkpocket/s4/MainActivity.kt) 管理畫面與生命週期，[LauncherViews](../../app/src/main/java/tw/inkpocket/s4/LauncherViews.kt) 負責分頁視圖。 |
| 電子紙樣式 | [CircuitInk](../../app/src/main/java/tw/inkpocket/s4/CircuitInk.kt) 繪製黑白裝飾，[ReadingPower](../../app/src/main/java/tw/inkpocket/s4/ReadingPower.kt) 處理視窗亮度與黑白重繪。 |
| 書架、作者與注音 | [Books](../../app/src/main/java/tw/inkpocket/s4/Books.kt) 讀取授權檔案，[Authors](../../app/src/main/java/tw/inkpocket/s4/Authors.kt) 處理檔名和作者，[search](../../search/) 提供共用注音鍵盤。 |
| EPUB 字型 | [EpubStyles](../../app/src/main/java/tw/inkpocket/s4/EpubStyles.kt) 處理樣式，[EpubCache](../../app/src/main/java/tw/inkpocket/s4/EpubCache.kt) 管理大小、清除和淘汰。 |
| 天氣、新聞與背景播放 | [Sync](../../app/src/main/java/tw/inkpocket/s4/Sync.kt)、[News](../../app/src/main/java/tw/inkpocket/s4/News.kt)、[PlayerService](../../app/src/main/java/tw/inkpocket/s4/PlayerService.kt) |
| 文字瀏覽器 | [WebArticle](../../app/src/main/java/tw/inkpocket/s4/WebArticle.kt) 讀取網頁並擷取正文，[TextBrowser](../../app/src/main/java/tw/inkpocket/s4/TextBrowser.kt) 管理連結、取消載入、重試與頁碼。 |
| 設定與資料庫 | [Store](../../app/src/main/java/tw/inkpocket/s4/Store.kt) 與 [Room 歷次 schema](../../app/schemas/) |
| 文件選取 | [picker](../../picker/) 為選用的獨立 APK，提供唯讀 DocumentsProvider。 |

主程式 1.19（`tw.inkpocket.s4`，target 34）及選擇器 1.1（`tw.inkpocket.s4.picker`，target 29）都使用 Kotlin 和原生 Android Views。最低 API 26。選擇器保留 Android 11 的舊版儲存空間相容模式，供缺少系統文件選擇器的 S4 側載。其他機型和韌體請另行確認。

## 建置與本機測試

使用 JDK 17、Android SDK Platform 35、Build Tools 35.0.0 和專案附帶的 Gradle Wrapper 8.11.1。首次建置需要下載依賴。Android Studio 可自動設定 SDK 路徑，命令列可使用 `ANDROID_HOME`。Windows PowerShell 請使用 `.\gradlew.bat`。

```bash
./gradlew :app:testDebugUnitTest :picker:testDebugUnitTest
./gradlew :app:lintDebug :picker:lintDebug
./gradlew :app:assembleDebug :picker:assembleDebug :app:assembleDebugAndroidTest
python -B -m unittest discover -s scripts
```

測試報告位於各模組的 `build/reports/`。Python 工具測試使用模擬裝置輸出，不需要連接 S4。1.15 通過主程式 47 項、選擇器 2 項 JVM 測試與 11 項 Python 測試。Lint 無錯誤，主程式仍有 36 項警告、選擇器 3 項。

## 在 S4 驗證

1.19 移除 S4 專用的按鍵反轉。`newsKeyDirection` 只在 `NEWS`、`STORY` 和 `ORIGINAL` 將音量＋映射到上一頁、音量－映射到下一頁。`NewsTest` 直接驗證方向及生效範圍。`TextBrowserTest` 涵蓋長按、首尾頁、空清單、載入中、專注模式和切換分頁後放開按鍵。驗收時在新聞第二頁親按實體側鍵，對照畫面上的上一頁和下一頁。ADB 注入事件的方向可能與實體鍵不同。

1.17 的 `WebArticleTest` 用合成 HTML 檢查正文、編碼、簡轉繁、巢狀署名、連結與錯誤處理。`TextBrowserTest` 驗證專注、返回頁碼、改讀 RSS、重試和取消。加上 `-e web true` 才會從已同步的已知媒體各取一個網址連線測試。若網站拒絕存取，測試報告會列出結果，請逐站檢查。

「原文」採 HTTPS，最多重新導向四次，單次網路請求上限 25 秒、解壓後 2 MiB、正文 60,000 個 UTF-16 單位。文中最多列出 20 個連結，保留最近五層網頁與頁碼供返回。網頁不寫入資料庫，新聞同步不會預先下載這些網頁。

1.16 的 `AuthorShelfTest.searchAlwaysUsesWholeShelf` 會從「作者」、「釘選」和「最近」各送出一次搜尋，確認查詢範圍都回到全書架第一頁。主程式通過 47 項 JVM 測試，Lint 0 錯誤、36 項警告。S4 上的書架、注音與版面測試共 9 項通過。

先備份個人檔案，確認只連接目標 S4，暫停個人播放與下載。依[快速安裝](../../README.md#快速安裝)安裝同一份建置的主程式。若簽章不同，請先取得相符簽章，避免為覆蓋安裝清除應用程式資料。

```bash
python -B scripts/s4.py
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class tw.inkpocket.s4.EpubFontDeviceTest tw.inkpocket.s4.test/androidx.test.runner.AndroidJUnitRunner
```

[實機測試](../../app/src/androidTest/java/tw/inkpocket/s4/)還包含播放、網路、續讀和版面案例。部分案例需要網路、特定資料或額外參數。若只想驗證 EPUB，使用上方單項命令即可。測試書、RSS 和音訊樣本放在 [testFixturesData](../../app/src/testFixturesData/)。

`scripts/s4.py` 不帶參數時只讀取診斷資訊。`s4_health.py` 的 `--apply` 和 `--restore` 會變更特定韌體的系統設定，一般安裝和測試不需要這些選項。診斷輸出和備份請存放在本機，回報問題時移除序號、私人路徑及書目。

### 新聞清單回歸測試

1.14 在 S4 上通過以下 3 項實機測試。新聞案例使用四則合成文章，驗證第一頁三則、第二頁一則，以及收藏、未讀標記和內文來源日期。版面測試另涵蓋預設與 130% 字級。

```bash
adb shell am instrument -w -e class tw.inkpocket.s4.LauncherTest#newsReuseAndInvalidation,tw.inkpocket.s4.LayoutTest tw.inkpocket.s4.test/androidx.test.runner.AndroidJUnitRunner
```

### 新聞簡轉繁

[NewsChinese](../../app/src/main/java/tw/inkpocket/s4/NewsChinese.kt) 在同步工作中使用 OpenCC 的 S2TW 設定。先從字典建立簡體字索引，偵測到簡體字時才載入完整轉換引擎。轉換完成後沿用原有的文章識別碼寫入 Room，清單、晨報與搜尋共用同一份文字。

第一個測試用合成資料驗證離線篩選與收藏。第二個測試需要網路，會從[美國之音中文網](https://www.voachinese.com/rssfeeds)讀取新聞，使用記憶體資料庫測試轉換、篩選及畫面，不加入正式訂閱。實際篇數與標題會隨時間更動。

```bash
adb shell am instrument -w -e class tw.inkpocket.s4.NewsDeviceTest#offlineTraditionalNews tw.inkpocket.s4.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e voa true -e class tw.inkpocket.s4.NewsDeviceTest#liveVoa tw.inkpocket.s4.test/androidx.test.runner.AndroidJUnitRunner
```

## 閱讀器實測

在一台 S4（Android 11、480 × 800）上直接開啟同一份 12 章、40,875 字元的合成繁中 EPUB。兩套都用 S4 TC Bold，原廠字級 41、KOReader 字級 52。以下列出中位數。

| 項目 | 原廠 1.0.42 | KOReader v2025.04-143 |
| --- | ---: | ---: |
| 冷啟動至畫面穩定，估計值 | 2.95 秒 | 3.32 秒 |
| 翻頁至首幀 | 122 ms | 68 ms |
| 開書後主程序記憶體 PSS | 65.6 MiB | 54.0 MiB |
| 重開後回到相同正文 | 4/4 | 4/4 |

每套各冷啟動 4 次，保留書籍快取。從 Android 啟動紀錄算到閱讀圖層在觀測期間的最後一幀，啟動指令返回後再觀測 5 秒。狀態列重繪可能影響結果。

翻頁共兩輪，第二輪對調閱讀器順序。每輪用 ADB 送出 5 次 `PAGE_DOWN` 和 5 次 `PAGE_UP`，從系統記錄的使用者活動時間算到 SurfaceFlinger 閱讀圖層的下一幀。兩套各 20 次翻頁都成功，回到相同頁面時正文區像素一致。這次測量只涵蓋軟體更新，未測實體按鍵、電子紙刷新、殘影或耗電。

## 資料來源與授權

- [OpenccJava 1.6.1](https://github.com/laisuk/OpenccJava/tree/v1.6.1) 使用 MIT 授權，[授權聲明](../../app/src/main/assets/OpenccJava-LICENSE.txt)隨主程式提供。[OpenCC](https://github.com/BYVoid/OpenCC) 字典由 OpenCC contributors 提供，Apache 2.0 授權收在 APK 的 `dicts/LICENSE`。

- 離線注音字表衍生自 [OpenVanilla 小麥注音](https://github.com/openvanilla/McBopomofo/tree/93b0bf56e54ef1c4f8e134e22278dd35865ddc1c/Source/Data)。[原始授權與版權聲明](../../search/assets/McBopomofo-LICENSE.txt)隨兩個 APK 附上。重建時請把指定版本的 `BPMFBase.txt`、`phrase.occ` 和 `LICENSE.txt` 放入同一個資料夾，執行 `python scripts/build_zhuyin.py <資料夾路徑>`，腳本會核對 SHA-256。
- 天氣來自 [Open-Meteo](https://open-meteo.com/)，部署前請查閱[服務條款](https://open-meteo.com/en/terms)。
- 新聞、節目和電台由各來源提供，專案包含來源設定，沒有打包個人藏書、節目音檔或第三方中文字型。各依賴與第三方資料沿用各自的授權條款。

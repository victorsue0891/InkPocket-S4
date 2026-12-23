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
| 設定與資料庫 | [Store](../../app/src/main/java/tw/inkpocket/s4/Store.kt) 與 [Room 歷次 schema](../../app/schemas/) |
| 文件選取 | [picker](../../picker/) 為選用的獨立 APK，提供唯讀 DocumentsProvider。 |

主程式 1.13（`tw.inkpocket.s4`，target 34）及選擇器 1.1（`tw.inkpocket.s4.picker`，target 29）都使用 Kotlin 和原生 Android Views。最低 API 26。選擇器保留 Android 11 的舊版儲存空間相容模式，供缺少系統文件選擇器的 S4 側載。其他機型和韌體請另行確認。

## 建置與本機測試

使用 JDK 17、Android SDK Platform 35、Build Tools 35.0.0 和專案附帶的 Gradle Wrapper 8.11.1。首次建置需要下載依賴。Android Studio 可自動設定 SDK 路徑，命令列可使用 `ANDROID_HOME`。Windows PowerShell 請使用 `.\gradlew.bat`。

```bash
./gradlew :app:testDebugUnitTest :picker:testDebugUnitTest
./gradlew :app:lintDebug :picker:lintDebug
./gradlew :app:assembleDebug :picker:assembleDebug :app:assembleDebugAndroidTest
python -B -m unittest discover -s scripts
```

測試報告位於各模組的 `build/reports/`。Python 工具測試使用模擬裝置輸出，不需要連接 S4。首次公開的版本在乾淨工作目錄通過主程式 44 項、選擇器 2 項 JVM 測試與 11 項 Python 測試。Lint 仍有警告，主程式 39 項、選擇器 3 項。

## 在 S4 驗證

先備份個人檔案，確認只連接目標 S4，暫停個人播放與下載。依[快速安裝](../../README.md#快速安裝)安裝同一份建置的主程式。若簽章不同，請先取得相符簽章，避免為覆蓋安裝清除應用程式資料。

```bash
python -B scripts/s4.py
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class tw.inkpocket.s4.EpubFontDeviceTest tw.inkpocket.s4.test/androidx.test.runner.AndroidJUnitRunner
```

[實機測試](../../app/src/androidTest/java/tw/inkpocket/s4/)還包含播放、網路、續讀和版面案例。部分案例需要網路、特定資料或額外參數。若只想驗證 EPUB，使用上方單項命令即可。測試書、RSS 和音訊樣本放在 [testFixturesData](../../app/src/testFixturesData/)。

`scripts/s4.py` 不帶參數時只讀取診斷資訊。`s4_health.py` 的 `--apply` 和 `--restore` 會變更特定韌體的系統設定，一般安裝和測試不需要這些選項。診斷輸出和備份請存放在本機，回報問題時移除序號、私人路徑及書目。

## 資料來源與授權

- 離線注音字表衍生自 [OpenVanilla 小麥注音](https://github.com/openvanilla/McBopomofo/tree/93b0bf56e54ef1c4f8e134e22278dd35865ddc1c/Source/Data)。[原始授權與版權聲明](../../search/assets/McBopomofo-LICENSE.txt)隨兩個 APK 附上。重建時請把指定版本的 `BPMFBase.txt`、`phrase.occ` 和 `LICENSE.txt` 放入同一個資料夾，執行 `python scripts/build_zhuyin.py <資料夾路徑>`，腳本會核對 SHA-256。
- 天氣來自 [Open-Meteo](https://open-meteo.com/)，部署前請查閱[服務條款](https://open-meteo.com/en/terms)。
- 新聞、節目和電台由各來源提供，專案包含來源設定，沒有打包個人藏書、節目音檔或第三方中文字型。各依賴與第三方資料沿用各自的授權條款。

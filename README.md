# 墨間 InkPocket S4

**一台口袋裡的電子紙，裝得下萬本小說，也聽得到九〇年代的歌。**

你有沒有遇過這種事？想重讀一本小說，書名忘得一乾二淨，只記得作者的名字怎麼念。

在墨間，點開「找作者」，打出 **ㄋㄧˊ**，選個「倪」再按「搜尋」。點一下作者，整排作品就出來了。找到那一本，點封面開讀。下次搭車打開墨間，首頁的「繼續閱讀」還在等你。📖

墨間是為 **XTEINK S4** 做的繁體中文 Android 桌面。這塊 480 × 800 的黑白螢幕上，我們把空間留給大字、好按的翻頁鍵，還有一點點賽博龐克的切角和電路紋。

[快速安裝](#快速安裝) · [圖文使用說明書](docs/public/manual-1.19/InkPocket-S4.md) · [操作指南](docs/public/GUIDE.md) · [開發與測試](docs/public/DEVELOPMENT.md) · [回報問題](https://github.com/victorsue0891/InkPocket-S4/issues)

| ㄅㄆㄇ 找作者 | 今天想聽哪一集？ | 讀久一點，少亮一點 |
| :---: | :---: | :---: |
| <img src="docs/public/images/zhuyin.png" width="224" alt="墨間的繁體注音鍵盤與候選字"> | <img src="docs/public/images/podcasts.png" width="224" alt="收聽頁的 Podcast 清單與網路電台分頁"> | <img src="docs/public/images/reading.png" width="224" alt="閱讀與省電頁面，顯示 EPUB 字型與 90 秒降光"> |

*三張都是 S4 實機畫面，分別來自 1.9、1.12 與 1.13。*

## 跟著 44 張實機畫面玩轉墨間

剛放進去的新書要去哪裡找？下載的 Podcast 聽到一半就睡著，音檔還在嗎？[墨間 1.19 圖文使用說明書](docs/public/manual-1.19/InkPocket-S4.md)把常用操作拆成九章，從目錄就能跳到想看的步驟。截圖以已裝好 KOReader 並授權書夾的 S4 為例，第一次使用請先看[快速安裝](#快速安裝)。

想帶著走？下載 [HTML 離線版](docs/public/manual-1.19/InkPocket-S4-1.19-Manual.html?raw=true)，用瀏覽器開啟就能點圖放大。偏好 Markdown 的讀者可以下載 [ZIP 圖文包](docs/public/manual-1.19/InkPocket-S4-1.19-Manual.zip?raw=true)，解壓後保留旁邊的 `images` 資料夾。

## 讓 S4 陪你過一天

- **早上，給自己十則新聞的時間。** 首頁看天氣，晨間精選輪流從不同來源挑出最多十則未讀新聞。先同步好，沒網路也能讀來源提供的文字。
- **通勤，把整座書架帶出門。** EPUB 和 TXT 按作者歸類，支援注音搜尋、釘選和最近閱讀。實機用超過一萬本書測過，開書架直接查索引。放了新書，再按一次「掃描」就好。
- **走路，換耳朵接手。** 從《曼報》到《硅谷101》，想聽就串流。想離線再下載，播完自動刪音檔。想換點音樂？從中廣、ICRT 一路切到西洋 90s 和 2000s！🎧
- **睡前，把首頁切到純閱讀。** 暫停自動同步，留下正在看的書。停在墨間支援的頁面，預設 90 秒降光、150 秒顯示待機圖。放著電台時，待機畫面還會告訴你正在聽哪一台。

## 1.19 修正新聞側鍵翻頁方向

在新聞清單、晨報、摘要和文字原文裡，按 **音量＋** 往前翻，按 **音量－** 往後翻。切回首頁、書架或收聽，側鍵就能照常調整音量。

## 1.17 摘要讀不過癮？點「原文」接著讀

打開一則新聞，按 **原文**，墨間就會連線取回網頁上的文字。按「專注」把畫面留給文章，遇到想追下去的「文中連結」也能點開，讀完按「返回」就回到剛才那一頁。S4 不必另外裝瀏覽器。

## 1.16 記得幾個字，就能找遍書架

在「最近」想起一本還沒讀過的書？按 **搜尋**，輸入部分書名或作者名，就能找遍整個書架。從「釘選」進去也一樣。

## 1.15 早安，今天從哪裡看世界？

「推薦來源」加入紐約時報中文網，和 BBC 中文一起列入新安裝的預設訂閱。已經在用墨間？到 **新聞 → 訂閱 → 推薦** 勾選就好。遇到簡體新聞，墨間會在同步時用 OpenCC 在本機轉成繁體，搭車離線讀、用繁中關鍵字找文章都可以。

## 1.14 每翻一頁，多看一則新聞！

S4 的字一樣大，「今日選讀」現在一頁能看 **三則標題**。● 是還沒讀的，★ 是想留下來的。想知道哪家媒體、什麼時候發的？點進文章就能看到。篩選結果和收藏也一起換上了這個版面。

想試試 KOReader？我們用同一本繁中 EPUB 在 S4 上來回翻了 40 次，也整理了[切換閱讀器與字級設定](docs/public/GUIDE.md#切換到-koreader)和[實機比較](docs/public/DEVELOPMENT.md#閱讀器實測)。

## 1.13 終於讓繁中粗體真的變粗了！

選了粗體，翻開 EPUB，中文字怎麼還是細細的？原來有些書把字型寫進了自己的 CSS。

現在到 **更多 → 閱讀與省電 → EPUB 字型 → 使用閱讀器字型**，再從墨間開書。墨間會在需要時建立排版快取，保留原始書檔，讓你在閱讀器選的字型派上用場。快取最多 64 MiB，也可以手動清除。

> 原廠閱讀器可能把兩種排版的進度分開記錄。第一次切換，先記下章節和段落。想恢復時選「保留原書字型」即可。

## 快速安裝

目前提供 **1.19 原始碼**，主程式與檔案選擇器可分開建置。實測環境為 S4、Android 11。免 root，可先當一般 App 試用，原廠閱讀器或 KOReader 繼續負責翻頁與續讀。

準備 JDK 17、Android SDK 35、Build Tools 35.0.0 和 platform-tools。用 Android Studio 開啟專案，或設定好 `ANDROID_HOME` 後在終端機執行以下命令。

```bash
git clone https://github.com/victorsue0891/InkPocket-S4.git
cd InkPocket-S4
./gradlew :app:assembleDebug :picker:assembleDebug
```

Windows PowerShell 請把 `./gradlew` 換成 `.\gradlew.bat`。開啟 S4 的 USB 偵錯，確認 `adb devices` 只列出你要安裝的那台已授權裝置，再安裝主程式。

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n tw.inkpocket.s4/.MainActivity
```

如果韌體缺少系統文件選擇器，可另裝 [墨間檔案選擇器](picker/)。它需要共享儲存空間的讀取權限，範圍大於單一書夾，僅向接收端提供唯讀存取。

```bash
adb install -r picker/build/outputs/apk/debug/picker-debug.apk
```

1. 把幾本書放進 S4 內部共享儲存空間的 `Books/book`。也可以先用[合成測試書](app/src/testFixturesData/books/)試讀。
2. 到「書架 → 匯入 → 選擇資料夾」，選取 `Books/book` 並授權。點小封面就能開書。
3. 想讓 Home 鍵回到墨間？先確認系統裡能選回原廠桌面，再到「更多 → 桌面復原 → 加入桌面候選」。[切換與復原步驟](docs/public/GUIDE.md#切換與復原桌面)

## 一起把這台小機器玩得更好

翻頁時哪個按鈕最順手？哪個繁體字總是選不到？歡迎[開一個 Issue](https://github.com/victorsue0891/InkPocket-S4/issues/new)，附上韌體版本和重現步驟。貼圖前記得遮住私人書名、裝置序號與帳號。

想動手改程式，可以從 [桌面與書架](app/src/main/java/tw/inkpocket/s4/)、[離線注音](search/) 或 [測試說明](docs/public/DEVELOPMENT.md) 開始。喜歡這個計畫，也歡迎留一顆 ⭐，讓更多 S4 讀者找到墨間！

---

感謝 [小麥注音 McBopomofo](https://github.com/openvanilla/McBopomofo) 的注音資料與 [Open-Meteo](https://open-meteo.com/) 的天氣服務。字表來源、授權與第三方內容說明收在[開發文件](docs/public/DEVELOPMENT.md#資料來源與授權)。

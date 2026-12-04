# GuidePulse 智慧導盲杖 — 原生 Android App（Kotlin）建置指南

本專案已預先帶入您目前設定的 ESP32 藍牙參數（裝置前綴 `SmartCane`、Service UUID `4fafc201-1fb5-459e-8fcc-c5c9c331914b`）與緊急聯絡人清單（0 位）。

## 功能特色（螢幕關閉也能接收 SOS 與自動傳簡訊＋寄信）
- **鎖屏也能運作**：透過 Android `ForegroundService`（`connectedDevice | location`）與 `connectGatt(..., autoConnect = true)`，手機螢幕關閉後仍維持與 ESP32 的 BLE 連線。
- **收到 SOS 自動傳簡訊（免 Google 設定即可用）**：收到 ESP32 的 `"SOS:BUTTON"` 訊號後，背景取得手機 GPS 座標並直接透過門號發出含 Google 地圖連結的緊急簡訊。
- **同時支援自動寄出 Gmail（選配）**：若另外完成 Google Cloud Android OAuth 設定並登入一次，也會同步自動寄出 Gmail。

## 方法 A：免安裝電腦軟體 — 上傳 GitHub 雲端免費編譯 APK

1. 下載並**解壓縮** `GuidePulse-Android-Project.zip`，確認裡面有 `.github/workflows/build-apk.yml` 檔案。
2. 登入 [GitHub](https://github.com/) → 點右上角 **+** → **New repository**，輸入名稱（例如 `guidepulse-android`）後點 **Create repository**。
3. 在新倉庫頁面點 **uploading an existing file**（或 **Add file → Upload files**）：
   - 建議使用電腦瀏覽器開啟解壓縮後的資料夾，開啟「顯示隱藏檔案」確認 `.github` 資料夾有被選到，將所有檔案與資料夾拖入上傳區 → 點 **Commit changes**。
   - 若僅使用手機瀏覽器，可在 GitHub 倉庫網址列把 `github.com` 改成 `github.dev` 開啟網頁編輯器，再匯入解壓縮後的檔案。
4. 上傳完成後點上方 **Actions** 分頁，等待約 2–3 分鐘變成綠色勾勾。
5. 點進該次執行結果，捲到最下方 **Artifacts** 下載 **`GuidePulse-SmartCane-APK`**，解壓取得 `app-debug.apk` 傳到三星手機點擊即可安裝！

## 方法 B：使用電腦版 Android Studio 建置 APK

1. 解壓縮後用 **Android Studio** 開啟資料夾，等待 Gradle 同步完成。
2. 若僅使用「背景自動傳簡訊」，可直接點 **Build → Build APK(s)** 產出 `.apk` 傳到手機安裝。
3. 若還要啟用背景寄 **Gmail**，請執行 `signingReport` 取得 `SHA1:`，到 [Google Cloud Console](https://console.cloud.google.com/) 建立套件名稱為 `com.guidepulse.smartcane` 的 Android OAuth 憑證。

## 手機端首次設定
- 開啟 App → 允許 **藍牙、定位、傳送簡訊、通知** 權限，並點 **「授權一律允許背景定位與忽略電池最佳化」**。
- 在第 3 區塊確認聯絡人已填入 **手機號碼**。
- 點 **「掃描綁定 ESP32」** 選擇 `SmartCane` → 點 **「啟動背景守護」**，之後關掉螢幕也能自動收訊並發簡訊！

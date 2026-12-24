# Frontera Boost

Ứng dụng Android tối ưu hiệu năng chơi game chạy qua quyền `shell` của **Shizuku / Shizuku-Next** (không cần Root, có Safety Whitelist bảo vệ hệ thống/ngân hàng/nhắn tin và Snapshot Rollback).

## Tổng quan kỹ thuật
- **Phiên bản:** `v1.0.0` (`versionCode = 2`)
- **Ngôn ngữ & UI:** Kotlin 2.1.20 + Jetpack Compose (Material 3, Dark Theme, Edge-to-Edge)
- **Android SDK:** `minSdk = 30`, `targetSdk = 36`, `compileSdk = 36` (JDK 17, AGP 8.13.2, Gradle 8.13)
- **Đặc quyền:** `dev.rikka.shizuku:api` & `dev.rikka.shizuku:provider` (`13.1.5`)
- **Lưu trữ & trạng thái:** Jetpack DataStore Preferences (`1.1.7`, tương thích **16 KB page size**) + Kotlinx Serialization

---

## Tính năng chính
1. **Gaming Profile & Tự mở game:**
   - Kích hoạt tối ưu và tự động mở game đang chọn.
   - **Giảm độ phân giải render theo từng game (Per-game Downscale):** Chọn `0.5`, `0.6`, `0.7`, `0.75`, `0.8`, `0.85` hoặc `Gốc` (`cmd game downscale` trên Android 12 / `game_overlay` trên Android 13+), xác nhận trạng thái qua `dumpsys game` / `dumpsys platform_compat` và tự bỏ qua nếu game đang chạy hoặc đã ở đúng tỉ lệ.
   - **Preset riêng cho từng game (`GameProfilePreset`):**
     - **Chặn quét Wi-Fi / BLE nền:** Tạm tắt `wifi_scan_always_enabled` và `ble_scan_always_enabled` để giảm spike ping.
     - **Xả RAM nền có chọn lọc:** Đóng hẳn (`am force-stop`) hoặc xả RAM nhẹ (`am kill` + `am send-trim-memory COMPLETE`) cho các app nền do người dùng chọn.
     - **Game Mode hiệu năng (Android 12+):** `cmd game mode performance <pkg>` và trả về `standard` khi thoát.
     - **DND + Chặn thông báo nổi:** Bật `cmd notification set_dnd priority` (`zen_mode=1` — thường giữ nguyên âm thanh media/game trên Android/MIUI, không tự đọc/ép `NotificationManager.Policy`) và tắt `heads_up_notifications_enabled`.
     - **Khóa tần số quét màn hình:** Chọn `Mặc định` / `60Hz` / `90Hz` / `120Hz` / `144Hz` / `Tùy chỉnh` (tự nhận diện `Display.supportedModes` + `user_refresh_rate` trên MIUI/HyperOS, bỏ qua trên màn 60Hz).
     - **Trần FPS (Android 13+):** Đặt giới hạn FPS hệ thống qua `game_overlay` (`30 / 45 / 60 / 90 / 120 FPS`).
2. **Tự nhận diện & Tự tắt sau 60 giây (`GameMonitorService`):**
   - Dùng `ForegroundService` + `UsageStatsManager.queryEvents()` (poll mỗi 4 giây).
   - Tự khôi phục DND, pop-up, quét Wi-Fi/BLE, tần số quét và app nền sau 60 giây rời game, tắt màn hình hoặc không vào game — vẫn giữ downscale cố định cho lần chơi sau.
3. **Snapshot & Khôi phục nguyên bản (1-Tap Rollback):**
   - Lưu nguyên trạng `appops`, `standby-bucket`, `zen_mode`, `heads_up_notifications_enabled`, `wifi_scan_always_enabled`, `ble_scan_always_enabled`, `min_refresh_rate` / `peak_refresh_rate` vào DataStore **trước** khi thay đổi.
4. **Biên dịch an toàn & Chẩn đoán MIUI:**
   - Biên dịch `cmd package compile -m speed-profile -f <pkg>` (chỉ chạy khi pin > 50% và nhiệt độ < 37°C).
   - Đọc chẩn đoán `MIUIOP(10021)`, `MIUIOP(10008)`, `zen_mode`, `ACCESS_NOTIFICATION_POLICY`.
5. **Telemetry thời gian thực:**
   - Hiển thị RAM khả dụng, pin, nhiệt độ (°C) và % khung hình khựng (`dumpsys gfxinfo`).

---

## Ma trận tương thích Android 11 → Android 17

| Tính năng | Android 11 (API 30) | Android 12–12L (API 31–32) | Android 13 (API 33) | Android 14–17 (API 34–37) |
| :--- | :---: | :---: | :---: | :---: |
| Siết nền, xả RAM sâu, DND + chặn pop-up, Auto-Sync | ✅ | ✅ | ✅ | ✅ |
| Tắt mờ & hiệu ứng UI / Khóa Hz (nếu ROM hỗ trợ) | ✅ | ✅ | ✅ | ✅ |
| `Game Mode` hiệu năng (`cmd game mode`) | ❌ (ẩn/tắt) | ✅ | ✅ | ✅ |
| Downscale độ phân giải | ❌ (ẩn/tắt) | ✅ (`cmd game downscale`) | ✅ (`game_overlay`) | ✅ (`cmd game set` / fallback `game_overlay`) |
| Trần FPS hệ thống | ❌ (ẩn/tắt) | ❌ | ✅ (`game_overlay`) | ✅ (`cmd game set` / fallback `game_overlay`) |
| `POST_NOTIFICATIONS` runtime | Không cần | Không cần | ✅ | ✅ |
| Edge-to-Edge, Predictive Back, FGS `onTimeout` | ✅ | ✅ | ✅ | ✅ |
| Native lib **16 KB page size** | ✅ | ✅ | ✅ | ✅ |
| OEM Performance Adapter | Xiaomi/HyperOS (`POWER_*` / `speed_mode`) · Generic Android (chỉ dùng `cmd game mode` chuẩn) | | | |

---

## Safety Whitelist
App chặn tuyệt đối mọi thao tác siết/xả RAM/downscale lên:
- **Hệ thống & MIUI cốt lõi:** `android`, `com.android.systemui`, `com.android.settings`, `com.miui.home`, `com.miui.securitycenter`, `com.miui.powerkeeper`, `com.xiaomi.xmsf`, `com.xiaomi.joyose`, v.v.
- **Google cốt lõi:** `com.google.android.gms`, `com.google.android.gsf`, `com.android.vending`.
- **Liên lạc & Tài chính:** Zalo (`com.zing.zalo`), Messenger (`com.facebook.orca`), app ngân hàng, ví điện tử, VNeID.
- **Danh sách game đang theo dõi:** Không cho phép đưa game vào danh sách siết chạy nền.

---

## Hướng dẫn Build từ mã nguồn

### Yêu cầu môi trường
- **JDK 17**
- **Android SDK Platform 36** + Build-Tools `36.0.0` (hoặc tương thích)
- **Android Studio** (Meerkat/Narwhal trở lên) hoặc Gradle CLI qua wrapper có sẵn

### Các bước build (Windows PowerShell / CMD)
```powershell
git clone https://github.com/ThanhVu-67KTPM2/Frontera-Boost.git
cd Frontera-Boost

# Chạy unit test JVM
.\gradlew.bat testDebugUnitTest

# Build file APK debug
.\gradlew.bat assembleDebug

# Hoặc cài trực tiếp lên điện thoại đang cắm ADB
.\gradlew.bat installDebug
```

*(Trên Linux/macOS thay `.\gradlew.bat` bằng `./gradlew`.)*

### Yêu cầu khi chạy trên điện thoại
- Cài đặt và khởi động **Shizuku** (hoặc Shizuku-Next), sau đó cấp quyền Shizuku cho **Frontera Boost**.
- Cấp quyền **Usage Access (Truy cập dữ liệu sử dụng)** để bật tự nhận diện game và tự tắt boost sau 60 giây thoát game.

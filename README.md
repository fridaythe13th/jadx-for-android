# JADX Droid

Giao diện Android (không chính thức) cho [jadx](https://github.com/skylot/jadx), dùng thẳng `jadx-core` 1.5.6. Cần Android 8 trở lên.

## Build

```powershell
.\gradlew.bat :app:assembleDebug
```

APK nằm ở `app/build/outputs/apk/debug/app-debug.apk`.

## Cấu trúc

| Chỗ | Việc |
| --- | --- |
| `buildSrc/.../JadxAndroidPatch.java` | Lúc build, đổi các lời gọi JDK mà Android không có (java.awt, `readAllBytes`, `Path.of`...) sang `Compat` |
| `Compat.java`, `AndroidSecurity.java` | Bản thay thế cho Android |
| `Session.kt` | Mở file, đổi tên, export |
| `DiskCodeCache.kt` | Giữ code đã dịch trên đĩa để đỡ tốn RAM |
| `CodeView.kt`, `Highlighter.kt` | Trình xem code và tô màu |
| `Search.kt`, `Snippets.kt` | Tìm kiếm, usages, snippet Frida/Xposed |
| `MainActivity.kt`, `Tree.kt` | Giao diện; từ 600dp thì cây nằm cố định bên trái |

Khi nâng phiên bản jadx, kiểm tra lại xem jadx có gọi thêm hàm JDK mới nào không.

jadx theo giấy phép Apache 2.0, xem `LICENSE` và `NOTICE`.

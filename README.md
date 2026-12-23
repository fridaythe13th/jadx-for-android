# JADX Droid

## Tản mạn về một công cụ sinh ra từ sự lười

Trước đây, muốn decompile hay reverse một app Android thì phải tải về đủ thể loại công cụ: nào là adb, dex2jar, jadx, apktool... vân vân và mây mây.

Xong rồi còn phải trải qua 7 7 49 bước nữa mới bung được nó ra mà đọc. Rồi lại dò tìm những thứ mà chính mình cũng không biết nó là gì và nằm ở đâu, cũng không biết nó trông như thế nào.

Thử tưởng tượng bạn đang dùng một app nào đó trên chợ, của một anh bạn đồng nghiệp, hay của một tổ chức quen thuộc. Bạn thấy có gì đó bất thường, hay đơn giản chỉ là nổi hứng muốn biết bên trong nó có gì.

Thế là bạn phải export apk, chép vào máy tính, rồi lôi đống công cụ với 7 7 49 bước ở trên ra.

Mà tôi thì lười. Lười nhưng lại tò mò, và muốn biết ngay lập tức. Nên tôi đẻ ra cái này.

Mở jadx-for-android lên, chọn luôn cái app mình đang dùng, trên chính cái điện thoại của mình, không phải chạy ngay về nhà mở máy tính hay đợi đến dịp ngồi vào bàn làm việc mới làm được. Và... mọi thứ gần như được phơi bày trước mắt, chỉ bằng vài cú chạm.

App này sinh ra để hỗ trợ dò quét, HỖ TRỢ, nhớ là chỉ HỖ TRỢ thôi nhé, giúp bạn bảo vệ chính ứng dụng của mình. Nó không nhằm tiếp tay cho tội phạm, vì chỉ bấy nhiêu đây thôi chưa đủ để trở thành tội phạm công nghệ :))))

Đây đều là những kỹ thuật hết sức cơ bản mà ai có chút chuyên môn cũng học và làm được. Không có chuyên môn thì làm theo vài cái tuts trên mạng cũng xong.

Vậy nên, nếu ứng dụng của bạn không che giấu nổi những thứ quan trọng trước công cụ của một thằng lười, tức là nó không hề an toàn.

App chạy trên lõi của [jadx](https://github.com/skylot/jadx), cảm ơn tác giả skylot và những người đóng góp. Và tất nhiên là không thể thiếu được sự trợ giúp của thằng cộng sự Cờ Lau.

Tải về và xem mã nguồn: https://github.com/fridaythe13th/jadx-for-android

---

An unofficial Android app for [jadx](https://github.com/skylot/jadx): open an APK on your phone or tablet, read its decompiled code, search it and scan it for weak spots. It runs `jadx-core` 1.5.6 on the device and needs no root, computer or internet connection.

[English](#user-guide) · [Tiếng Việt](#tiếng-việt)

## Install

1. Download the APK from [Releases](https://github.com/fridaythe13th/jadx-for-android/releases).
2. Open it on your device and allow installing from this source when Android asks.

Requires Android 8.0 or later. Tablets get a layout with the file tree always on the left.

## User guide

The menus are in English. The opening log and the scan explanations are in Vietnamese, and so is the guide inside the app (menu ⋮ → **Hướng dẫn sử dụng**).

### Open an app

- **Choose file** opens an APK, DEX, JAR, AAR, CLASS, APKS or XAPK file.
- **Choose installed app** opens an app that is already on the device. Tick **Show system apps** to list those too.
- To open another one later, use menu ⋮ → **Open file…** or **Open installed app…**
- While the file loads, the **Log mở app** tab shows each step.

### Browse the tree

- **☰** shows or hides the tree. **Source code** holds the code, **Resources** holds the manifest, layouts and images.
- Long-press a class, method or package for commands such as **Usages** and **Rename**.
- On a tablet, drag the vertical bar to resize the tree.
- Menu ⋮ → **Show in tree** finds the open class in the tree.

### Read code

| Gesture | What it does |
| --- | --- |
| Tap a name | Shows the command bar for it |
| Double-tap a name | Jumps to its declaration |
| Long-press and drag | Selects text; drag the two handles to adjust |
| Pinch | Changes the font size |
| Drag the bar on the right edge | Scrolls fast |

- The **←** and **→** buttons go back and forward through the places you visited.
- The round **float menu** button holds quick actions, such as wrapping long lines. Drag it anywhere on the screen.

The command bar offers:

- **Go to**: jump to the declaration.
- **Usages**: list every place that uses it.
- **Rename**: give it a new name, which is remembered the next time you open the file. Leave it empty to restore the original.
- **Frida**, **Xposed**: generate a hook snippet to copy.
- **Copy name**: copy the full name.

The tabs below the code switch the view: **Code** is decompiled Java, **Smali** is the DEX bytecode in readable form, and **Simple** and **Fallback** are rougher output to try when **Code** fails on a method.

### Search

1. Tap the magnifier and type what to look for.
2. Tick where to look: **Class**, **Method**, **Field**, **Code**, **Resources**. **Limit to package** makes it much faster.
3. Tap a result to preview the file: on the right in landscape, below the result in portrait. Tap **Open** to open it in a tab.

To search only the open file, use menu ⋮ → **Find in current file**.

### Scan for problems

Menu ⋮ → **Scan for problems…**, tick what to check, then tap **Scan**.

| Check | Looks for |
| --- | --- |
| **Manifest** | Exported components, debuggable, backup, plain HTTP, deep links |
| **Secrets** | Keys, tokens, passwords and server addresses written into the code or resources |
| **Dangerous code** | WebView, TLS, weak crypto, SQL, system commands, dynamic code loading, PendingIntent |
| **Protections** | Root, debugger, Frida and emulator checks, SSL pinning, packers |

- **Skip libraries** leaves out common libraries, which is faster and less noisy.
- Results are marked **H** (high), **M** (medium), **L** (low) or **i** (information only). Tap one to see the code and a short explanation.
- **L** and **i** show at most 1000 results per check. When a check is cut, the app shows the real total.
- When one class takes longer than 20 seconds, the app asks whether to wait or skip it. The scan goes on until you choose.
- When memory runs low, the scan pauses and asks what to continue with. Results found so far are kept.

A result is a place worth reading, not proof of a vulnerability. The scan can also miss things, especially in obfuscated apps and native `.so` libraries.

### Export

- **Export sources (zip)…** saves all code and resources.
- **Export as Gradle project (zip)…** saves a project you can open in Android Studio.

### Troubleshooting

- **Not enough memory**: open **Settings**, lower **Threads** and reopen the file. Very large apps may not open at all, because Android limits how much memory one app can use.
- **A method is missing or broken**: read it in **Smali**, or turn on **Show inconsistent code** in **Settings**.
- **Names are all a, b, c**: turn on **Deobfuscation** in menu ⋮ to get names that are easier to tell apart.
- **Error details** are in menu ⋮ → **Log**.

Only analyze apps you own or have permission to test.

## Build from source

You need JDK 17 or later and the Android SDK with platform 36.

```powershell
.\gradlew.bat :app:assembleDebug
```

On Linux or macOS, run `./gradlew :app:assembleDebug`. The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

| Path | Purpose |
| --- | --- |
| `buildSrc/.../JadxAndroidPatch.java` | At build time, redirects JDK calls that Android lacks (java.awt, `readAllBytes`, `Path.of`...) to `Compat` |
| `Compat.java`, `AndroidSecurity.java` | Android replacements for those calls |
| `Session.kt` | Opening files, renaming, export |
| `DiskCodeCache.kt` | Keeps decompiled code on disk to save memory |
| `CodeView.kt`, `Highlighter.kt` | Code viewer and syntax colors |
| `Search.kt`, `Scan.kt` | Search, usages and the problem scan |
| `Skip.kt` | Lets a scan give up on a class that takes too long |
| `Snippets.kt` | Frida and Xposed snippets |
| `MainActivity.kt`, `Tree.kt` | User interface |

When upgrading jadx, check whether it calls any new JDK methods that Android lacks.

---

# Tiếng Việt

App Android (không chính thức) cho [jadx](https://github.com/skylot/jadx): mở APK ngay trên điện thoại hoặc máy tính bảng, đọc code đã dịch ngược, tìm kiếm và quét chỗ đáng nghi. App chạy `jadx-core` 1.5.6 ngay trên máy, không cần root, máy tính hay mạng.

## Cài đặt

1. Tải APK ở mục [Releases](https://github.com/fridaythe13th/jadx-for-android/releases).
2. Mở file trên máy và cho phép cài từ nguồn này khi Android hỏi.

Cần Android 8.0 trở lên. Trên máy tính bảng, cây file nằm cố định bên trái.

## Hướng dẫn sử dụng

Hướng dẫn này cũng có sẵn trong app: menu ⋮ → **Hướng dẫn sử dụng**.

### Mở app cần xem

- **Choose file**: mở file APK, DEX, JAR, AAR, CLASS, APKS hoặc XAPK.
- **Choose installed app**: mở một app đã cài trên máy. Tích **Show system apps** để hiện cả app hệ thống.
- Muốn mở file khác: menu ⋮ → **Open file…** hoặc **Open installed app…**
- Trong lúc mở, tab **Log mở app** hiện từng bước đang chạy.

### Xem cây file

- Nút **☰** ẩn hoặc hiện cây. **Source code** chứa code, **Resources** chứa manifest, layout, ảnh.
- Nhấn giữ một class, method hoặc package để hiện các lệnh như **Usages**, **Rename**.
- Trên máy tính bảng, kéo vạch dọc để đổi độ rộng của cây.
- Menu ⋮ → **Show in tree**: tìm class đang mở trong cây.

### Đọc code

| Thao tác | Tác dụng |
| --- | --- |
| Chạm vào một tên | Hiện thanh lệnh cho tên đó |
| Chạm hai lần vào một tên | Nhảy tới nơi khai báo |
| Nhấn giữ rồi kéo | Bôi đen; kéo hai tay nắm để chỉnh lại |
| Chụm hoặc mở hai ngón | Đổi cỡ chữ |
| Kéo thanh ở mép phải | Cuộn nhanh |

- Nút **←** và **→**: quay lại hoặc đi tới chỗ vừa xem.
- **Float menu** (nút tròn nổi) chứa các thao tác nhanh, như bật/tắt xuống dòng. Kéo để đổi chỗ.

Thanh lệnh gồm:

- **Go to**: tới nơi khai báo.
- **Usages**: tìm mọi chỗ dùng nó.
- **Rename**: đổi tên, lần sau mở lại file vẫn nhớ. Để trống để lấy lại tên gốc.
- **Frida**, **Xposed**: tạo sẵn đoạn code hook để copy.
- **Copy name**: copy tên đầy đủ.

Các tab dưới code dùng để đổi kiểu xem: **Code** là Java đã dịch ngược, **Smali** là mã trong DEX ở dạng đọc được, còn **Simple** và **Fallback** là bản dịch thô hơn, thử khi **Code** lỗi ở một method.

### Tìm kiếm

1. Bấm kính lúp rồi gõ nội dung cần tìm.
2. Tích chỗ cần tìm: **Class**, **Method**, **Field**, **Code**, **Resources**. Điền **Limit to package** thì nhanh hơn nhiều.
3. Chạm một kết quả để xem trước file: màn hình ngang hiện bên phải, màn hình dọc bung ra ngay dưới. Bấm **Open** để mở hẳn thành tab.

Muốn tìm trong file đang mở: menu ⋮ → **Find in current file**.

### Quét chỗ đáng nghi

Menu ⋮ → **Scan for problems…**, tích loại cần quét rồi bấm **Scan**.

| Loại | Tìm gì |
| --- | --- |
| **Manifest** | Component mở cho app khác, debuggable, backup, HTTP, deep link |
| **Secrets** | Khóa, token, mật khẩu, địa chỉ server viết sẵn trong code hoặc resource |
| **Dangerous code** | WebView, TLS, mã hóa yếu, SQL, chạy lệnh hệ thống, nạp code động, PendingIntent |
| **Protections** | Chống root, debug, Frida, máy ảo, SSL pinning, packer |

- **Skip libraries**: bỏ qua thư viện phổ biến, nhanh hơn và đỡ nhiễu.
- Kết quả có ký hiệu **H** (nặng), **M** (vừa), **L** (nhẹ), **i** (chỉ để biết). Chạm vào để xem code và lời giải thích ngắn.
- Mức **L** và **i** hiện tối đa 1000 kết quả mỗi luật. Nếu bị cắt, app ghi rõ tổng thật.
- Class nào dịch quá 20 giây thì app hỏi đợi tiếp hay bỏ qua. Trong lúc chưa chọn, app vẫn quét tiếp.
- Sắp hết RAM thì app tạm dừng và hỏi muốn quét tiếp loại nào. Kết quả đã thấy vẫn được giữ.

Kết quả là chỗ đáng xem, chưa chắc là lỗ hổng. App cũng có thể bỏ sót, nhất là với app bị làm rối hoặc giấu code trong thư viện `.so`.

### Xuất code

- **Export sources (zip)…**: lưu toàn bộ code và resource.
- **Export as Gradle project (zip)…**: lưu dạng project để mở bằng Android Studio.

### Khi gặp lỗi

- **Báo thiếu bộ nhớ**: vào **Settings**, giảm **Threads** rồi mở lại file. App quá lớn có thể không mở được, vì Android giới hạn RAM cho mỗi app.
- **Method bị thiếu hoặc lỗi**: xem bản **Smali**, hoặc bật **Show inconsistent code** trong **Settings**.
- **Tên toàn a, b, c**: bật **Deobfuscation** trong menu ⋮ để có tên dễ phân biệt hơn.
- **Chi tiết lỗi**: menu ⋮ → **Log**.

Chỉ phân tích app của mình hoặc app được phép kiểm tra.

## Tự build

Cần JDK 17 trở lên và Android SDK có platform 36.

```powershell
.\gradlew.bat :app:assembleDebug
```

Trên Linux hoặc macOS, chạy `./gradlew :app:assembleDebug`. APK nằm ở `app/build/outputs/apk/debug/app-debug.apk`. Bảng các file chính nằm ở phần [Build from source](#build-from-source).

---

## License / Giấy phép

jadx is licensed under Apache 2.0. See `LICENSE` and `NOTICE`.

jadx theo giấy phép Apache 2.0, xem `LICENSE` và `NOTICE`.

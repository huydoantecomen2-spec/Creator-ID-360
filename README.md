# Beauty HDR Android: bản 0.14 (trên máy + máy chủ tuỳ chọn)

## Mới trong 0.14.0 (2026-11-30)

- **Đen trắng, sepia, chỉnh tông chạy trên điện thoại** (Công cụ làm đẹp › "Đen trắng, sepia, chỉnh tông"): cổng từ tab Khôi phục ảnh cũ PC 0.35.0 (`core/OldTone.kt`), khớp bản PC chính xác trên ảnh thử.
- **Cắt ảnh thẻ + tờ in trên điện thoại** (Công cụ làm đẹp › "Cắt ảnh thẻ + tờ in"): 6 cỡ chuẩn (2×3, 3×4, 3,5×4,5, 4×6, 5×5, 3,3×4,8), xoay thẳng mắt, căn mặt, 300 dpi; tờ in 10×15, 13×18 hoặc A4 có vạch cắt. Cổng từ `idphoto.py` PC (`core/IdPhoto.kt`), khớp bản PC ở mức điểm ảnh. Chiều cao đầu chỉ ước từ khung mặt, chưa có kiểm tra đạt chuẩn như PC; tự đối chiếu quy định nơi nộp. Chọn tờ in thì thêm một bước tờ in, Hoàn tác để lấy ảnh cắt lẻ.
- **Hoàn tác nhiều bước**: giữ tối đa 10 bước (ảnh lớn thì ít hơn, tổng ~150 triệu điểm ảnh); menu hiện số bước.
- **Công cụ máy chủ hiểu tab mới của PC** (`nen` thay nền, `khoiphuc`, `accessory`): ô nhập màu (#RRGGBB) và chữ, nhãn giá trị. Cần PC có bản vá API tab mới (sau 0.35.0); chưa thử với máy chủ thật.
- Chưa thử trên máy thật. APK ký debug.

## Mới trong 0.13.0 (2026-11-30)

- **Tab Da chạy ngay trên điện thoại** (menu ⋮ › Công cụ làm đẹp › "Da (chạy trên điện thoại)"): 6 thanh mịn da, xoá mụn, giảm nám, giảm tàn nhang, mờ sẹo, giảm quầng thâm; mặc định 0 (không đổi ảnh). Cổng từ `skin.py` PC 0.30.0 (`core/Skin.kt`), khớp bản PC 64 dB trên ảnh thử. Mỗi lần Áp dụng là một bước, Hoàn tác trong menu. Không cần máy chủ. Mặt nạ da theo màu da + elip mặt (PC dùng ParseNet) nên viền có thể sót hoặc lấn nhẹ. Chưa thử trên máy thật.
- Hộp Công cụ mở được cả khi chưa ghép nối máy tính (chỉ có công cụ trên điện thoại).
- Kiểm kê chức năng so với PC 0.35.0: `KIEM_KE_CHUC_NANG.md` (thư mục phát hành).

## Sửa trong 0.12.1 (2026-11-30)

- **Khôi phục ảnh cũ không còn ép ảnh màu nhạt thành đen trắng.** Trước đây ảnh có độ lệch màu vùng giữa dưới 22 (chụp thiếu sáng, tường xám, da nhợt) bị coi là đen trắng và ép xám hoàn toàn khi Hồi màu phai = 100 (ảnh thật của huy: 21,26). Nay chỉ ảnh dưới 5 mới bỏ hết màu, 5–12 giữ một phần màu, từ 12 trở lên xử lý như ảnh màu (`Restore.monoWeight`). Test: ảnh màu nhạt giữ màu, ảnh đen trắng thật vẫn về xám. Bản PC 0.35 dùng ngưỡng 22 như cũ: đã báo thread PC.

## Mới trong 0.12.0 (2026-11-29)

- **Công cụ làm đẹp (máy chủ PC)** trong menu ⋮: chạy các tab làm tay của PC 0.30.0 trên ảnh đang xem: Da, Hình mặt, Mắt·răng·tóc, Dáng người, Chân dung LK, Trang điểm, Thay áo. Danh sách tab, thanh, lựa chọn do máy chủ báo (`info.tabs`), nên PC thêm thanh thì app tự có. Mỗi lần Áp dụng là một bước, Hoàn tác trong menu (giữ 3 bước). Cần máy tính chạy Beauty HDR PC 0.30 trở lên ở chế độ máy chủ và đã ghép nối. Hợp đồng API: `API_TAB.md` của bản PC 0.30.0. Phụ kiện chưa hỗ trợ qua API.
- **Lõi Da bằng Kotlin** (`core/Skin.kt`: mịn, mụn, nám, tàn nhang, sẹo, quầng thâm), cổng từ `skin.py` PC 0.30.0, kết quả khớp bản PC 64 dB trên ảnh thử. **Chưa nối vào giao diện** (sẽ có ở bản sau); mặt nạ da của điện thoại kém ParseNet bên PC. Xem `docs/NGHIEN_CUU_DA.md`.
- Chưa có: Trang điểm, Hình mặt, Thay áo, LK chạy ngay trên điện thoại (không cần máy chủ); tab 10 chỗ như PC; chọn vùng mặt thủ công.
- Chưa kiểm: chạy trên máy thật; hộp Công cụ với máy chủ PC thật (mới thử với máy chủ giả theo hợp đồng API). APK chỉ ký debug.



## Sửa lỗi 0.11.1: "ria" trên môi trên (2026-11-27)

Ảnh thẻ nữ (4981), Đơn giản, mức 4: kết quả có bóng đậm như ria trên môi trên, ảnh gốc không có. Dựng lại bằng model thật trên JVM: ảnh sau Real-ESRGAN còn sạch, "ria" hiện ra ở bước giữ môi gốc (`keepLipsAt`): vùng elip quanh môi quá cao (nửa cao 0,42 độ rộng miệng, phủ cả da giữa mũi và môi) và unsharp 1,8 làm bóng mờ, lông tơ nhạt ở đó thành vệt đậm. Sửa: nửa cao 0,26, nửa rộng 0,62, unsharp 1,5. Bản PC dùng mặt nạ phân vùng môi thật nên không có lỗi này (chỉ Android dùng elip xấp xỉ). Kiểm bằng ảnh trên máy chủ, chưa kiểm trên điện thoại.

## Mới trong 0.11: Nguồn xử lý, API ngoài, xử lý thư mục (theo bản PC 0.16.0, 2026-11-27)

- **Nguồn xử lý** (Đơn giản: bước 2; Chuyên sâu: nhóm "Nguồn xử lý"): *Trên máy* (như trước), *Máy chủ GPU* (= mức 6, máy tính hoặc GPU thuê), *API ngoài*.
- **API ngoài** như PC: người dùng tự nhập khoá fal.ai (Clarity), Stability AI (Conservative, Fast) hoặc Replicate (kèm model) ở "Khoá API ngoài…"; khoá chỉ lưu trong SharedPreferences riêng của app, gửi duy nhất cho dịch vụ đó. Ảnh gửi thẳng từ điện thoại: bỏ EXIF (nén lại từ điểm ảnh), thu nhỏ theo giới hạn từng dịch vụ (`ExternalApi.plan`, cùng bảng với providers.py). **Hộp đồng ý** hiện trước mỗi lần gửi (tên dịch vụ, giá, lưu ảnh, không áp dụng khử bóng/tông mẫu/đổi nền/khôi phục); tích "không hỏi lại" chỉ nhớ đến khi đóng app, không ghi xuống máy. API lỗi, hết credit, sai khoá, mất mạng → tự xử lý trên điện thoại và báo lý do. **Chưa có kiểm giữ khuôn mặt (ArcFace) trên điện thoại**: báo trong hộp đồng ý và ghi chú kết quả.
- **Xử lý cả thư mục qua máy chủ GPU**: menu ⋮ › "Xử lý cả thư mục (máy chủ GPU)…" › chọn thư mục (SAF, không cần quyền bộ nhớ) › hộp xác nhận › làm lần lượt từng ảnh mức 6 với thông số đang chọn, lưu `<tên>_net.jpg` vào thư mục con `BeautyHDR`. Làm lại thì bỏ qua ảnh đã có kết quả. Máy chủ mất kết nối / huỷ ghép nối / đầy hàng đợi: dừng và báo; ảnh nào lỗi riêng thì bỏ qua và liệt kê. Không tự xử lý trên điện thoại cả thư mục. Tông mẫu và Nâng màu cảnh không áp dụng ở chế độ thư mục.
- Lõi (test bằng `./gradlew -PcoreOnly :core:test`): `remote/ExternalApi.kt`, `remote/RemoteBatch.kt`, `RemoteClient` đọc `info.engines` và gửi `engine=`/`consent=1` (máy chủ GPU có API ngoài do máy chủ giữ khoá; giao diện 0.11 chưa dùng).
- Chưa kiểm: biên dịch và chạy trên máy thật, khoá API thật (bộ nối viết theo tài liệu công khai, test dùng dịch vụ giả như bản PC; fal.ai chưa rõ có nhận ảnh dạng data URI), máy chủ GPU thật, thư mục lớn, chạy nền khi tắt màn hình (chưa có dịch vụ nền: giữ app mở).

## Mới trong 0.10: đưa tính năng PC 0.13–0.14.1 sang điện thoại (2026-11-26)

| Tính năng | Ở đâu | Trên điện thoại | Khác bản PC |
| --- | --- | --- | --- |
| Khử bóng loáng da (`core/Deshine.kt`) | Đơn giản: Tuỳ chọn thêm; Chuyên sâu: Khuôn mặt (bật + mức, mặc định 60 %) | giống từng điểm ảnh bản PC khi cùng mặt nạ da; nút "Khử bóng" (matte) của preset đối tượng cộng thêm | mặt nạ da theo màu YCrCb trong elip mặt (PC: ParseNet) |
| Tông mẫu Trong sáng, Da đẹp ảnh thẻ (`core/Look.kt`), kèm sửa loang màu 0.14.1 | Đơn giản: Tuỳ chọn thêm → Tông màu; Chuyên sâu: Ánh sáng và tông → Tông mẫu + Độ mạnh | giống từng điểm ảnh bản PC khi cùng mặt nạ; ảnh lớn hơn 1600 px tính ở 1600 px rồi cộng phần thay đổi | mặt nạ da, môi, tóc dựng từ 5 điểm mốc + màu; khi gửi máy tính, tông mẫu áp trên điện thoại lên ảnh trả về |
| Nâng màu sặc sỡ cho cảnh ảnh cũ (`core/Scene.kt`) | Đơn giản: loại Ảnh cũ; Chuyên sâu: Khôi phục ảnh cũ | thay bước hồi màu phai khi bật; bỏ qua ảnh đen trắng, ảnh nền đồng màu; bước cuối sau làm nét | chỉ chạy trên điện thoại (máy chủ PC chưa nhận tuỳ chọn này) |
| File preset định dạng 3 | Bộ preset | đọc/ghi nút matte và tông mẫu "look" của bộ; có sẵn 3 bộ: Mặc định, Trong sáng (ảnh thẻ), Da đẹp ảnh thẻ | như PC 0.14 |

Ảnh mẫu test: `tools/make_fixtures_0_10.py <mã PC 0.14.1 + patch cảnh> <ảnh cảnh>`. 85 test lõi (82 qua, 3 bỏ qua như trước).

## Mới trong 0.9: giao diện hai chế độ (theo demo huy duyệt 2026-11-25)

- Ảnh ở trên, bảng điều khiển kéo lên từ dưới, 3 nấc (thu gọn, nửa, mở hết); chạm vạch xám để đổi nấc.
- **Đơn giản**: dòng phân tích ảnh + Dùng đề xuất; 1 Loại ảnh (Tự động, Chân dung, Ảnh cũ, Ảnh thẻ, Phong cảnh, Ảnh tối);
  2 Mức nét Tự động + 1–6 (mức 6 = gửi máy tính); nút Làm nét ở đáy. Ảnh thẻ hiện màu nền, Ảnh cũ hiện vá, hồi màu, xoay.
- **Chuyên sâu**: ô tìm thông số, 9 preset, 9 nhóm thu gọn (Mức nét và chế độ, Khuôn mặt, Ánh sáng và tông, Màu sắc,
  Độ nét và nhiễu, Khôi phục ảnh cũ, Đổi nền, Chất lượng cao nhất, Lưu ảnh); nhóm đã chỉnh có chấm vàng và Đặt lại.
- Hai chế độ dùng chung một bộ thông số và một thang mức (core `Levels`): đổi loại ảnh giữ mức; mức 6 ⇔ Chất lượng cao
  nhất, chưa ghép nối thì mở hộp ghép nối, đóng mà chưa ghép thì về mức cũ; preset bên Chuyên sâu đổi loại ảnh bên Đơn giản.
- Nút chính đổi theo trạng thái: Làm nét → tiến độ + Huỷ → Lưu vào Thư viện + Chia sẻ; nằm trên thanh điều hướng hệ thống.
- Màu xám trung tính, góc 2 dp, một màu nhấn xanh thép như bản PC 0.12 (`ui/Theme.kt`).

## Mới trong 0.8 (đưa từ bản PC 0.8.1–0.10 sang)

| Tính năng | Trên điện thoại | Khi bật Chất lượng cao nhất (máy tính PC 0.10.1+) |
| --- | --- | --- |
| Preset theo đối tượng (trẻ em, nam, nữ, người lớn tuổi, người lớn) | đoán tuổi, giới tính từng mặt (model Cydral, CC0, 11 MB trong APK), chỉnh mịn da, bóng da, sáng da, hồng hào; giữ nét thật, ngũ quan khi phóng AI. Chọn tay hoặc Tắt được | gửi kèm đối tượng và kiểu mặt của bộ đang dùng |
| Bộ preset, file chia sẻ `.netanh.json` | tạo bản sao, sửa, xoá, nạp file, xuất file; cùng định dạng với bản PC (đọc file PC, PC đọc file điện thoại) | như trên |
| Đổi màu nền đồng màu | giống hệt bản PC (ảnh thẻ, phông trơn), 5 màu sẵn hoặc mã #RRGGBB | máy tính đổi nền |
| Khôi phục ảnh cũ (preset mới) | xoay thẳng theo hướng mặt, vá đốm bụi, vết ố (OpenCV), phục hồi màu phai | xoay, vá cả vết xước, nếp gãy (U-Net + LaMa), màu phai |
| Sửa lỗi PC 0.8.1 | cân bằng trắng lấy da làm mốc (phông xanh, áo cam không làm da vàng nhợt), giữ da hồng hào (chỉ sửa da dưới 36°), rõ khối bằng lọc dẫn hướng (hết quầng sáng quanh tóc), giữ dáng, màu môi gốc ở Chân dung AI | — |

Test lõi: 73 test (`./gradlew -PcoreOnly :core:test`), ảnh mẫu do `tools/make_android_fixtures.py`, `make_wb_fixtures.py`,
`make_tone_fixtures.py` bản PC tạo: cân bằng trắng, tông, kiểu mặt, đổi nền khớp bản PC trên 100 dB (gần như từng điểm ảnh),
màu phai 63 dB, đốm bụi IoU 0,997, xác suất giới tính lệch dưới 0,001 so với OpenCV DNN của bản PC.


App chạy trên điện thoại như các bản trước. Thêm tuỳ chọn **Chất lượng cao nhất**: gửi ảnh tới máy tính của bạn đang
chạy Beauty HDR (chế độ máy chủ, GPU, model nặng nhất). Tắt tuỳ chọn đó thì ảnh không gửi đi đâu. Ảnh gốc không bao giờ bị ghi đè: mỗi lần lưu là một file mới trong `Pictures/NetAnh`.

## Có gì trong MVP

| Phần | Bản 0.6 |
| --- | --- |
| Nhập ảnh | Photo Picker (không cần quyền), nhận ảnh chia sẻ từ app khác; JPG, PNG, WebP, BMP, HEIC; xoay theo EXIF; báo lỗi khi file hỏng, sai định dạng hoặc quá 80 MB |
| Phân tích | độ mờ, mức nhiễu, sáng/tối, tương phản, độ bão hoà; gợi ý preset và chế độ (giống bản PC) |
| Chế độ | Cải thiện nhanh, Ảnh cũ (có AI làm sạch), Phóng to AI, Tự chỉnh. Chân dung AI hiện "sắp có" |
| Phóng to AI | Real-ESRGAN compact (4,9 MB) chạy bằng ONNX Runtime theo ô 192 px, hai mức khử nhiễu 50 % và 100 % đóng gói sẵn trong APK, không cần mạng |
| Sửa phơi sáng | tự sửa ảnh quá tối, quá sáng, ngược sáng (thanh Tự sửa sáng), giống hệt bản PC. Giữ màu, không làm cháy vùng sáng; quá sáng thì hạ sáng theo vùng; ngược sáng thì nâng sáng người, giữ trời. Không đụng ảnh vốn tối hoặc sáng như ảnh đêm, logo nền trắng |
| Tông tươi sáng | bước cuối (thanh Tươi sáng, mặc định 0,6), giống hệt bản PC: nâng tông giữa, làm trong vùng tối, tăng độ rực nhẹ, da trong vùng mặt sáng hồng hơn; màu rực sáng không cháy thêm; logo, ảnh đêm giữ gần như nguyên |
| Ảnh nhỏ | Phóng to "Tự động" (mặc định): cạnh dài dưới 1000 px phóng 4×, còn lại 2×; ảnh dưới 400 px có cảnh báo |
| Dò mặt | RetinaFace MobileNet-0.25 (1,7 MB, ONNX): khi phóng AI, vùng mặt giữ một phần ảnh gốc để giữ đúng người; ảnh mờ rất nặng có cảnh báo |
| Preset | Tự động, Tự nhiên, Rõ nét, Chân dung, Rõ nét tối đa (kiểu Remini), Ảnh cũ, Ảnh tối, Tuỳ chỉnh |
| Sửa màu theo hãng | đọc EXIF Make/Model để chọn bộ lọc: iPhone, Samsung, Xiaomi, Oppo/realme/OnePlus, Vivo, Huawei/Honor, Pixel, máy ảnh, Khác, hoặc Tắt; chọn tay được. Cân bằng trắng tự động gỡ ám vàng/đỏ/cam (vùng mặt không tính vào ước lượng vì da vốn ấm), sửa da đỏ/vàng trong vùng mặt, giảm bão hoà và độ nét cho máy vốn rực màu, nét mạnh. Ảnh qua Zalo/Facebook mất EXIF thì dùng bộ Khác |
| Tăng màu, độ bóng da | giãn mức sáng, rõ khối, độ rực (da tăng ít), da mịn nhưng giữ vân da, ánh bóng nhẹ |
| Điều chỉnh | Phóng to (Tự động, 1×, 2×, 4×), Độ nét, Khử nhiễu (tự động hoặc 0–10), Tương phản (CLAHE), Độ sáng, Tự sửa sáng, Tươi sáng, Retinex cho ảnh tối, Cường độ chung, Cân bằng trắng, Sửa màu da, Tăng màu, Độ bóng da, Đặt lại |
| Xem trước | thanh so sánh trước/sau, chụm để zoom tới 8×, kéo để di chuyển, chạm đúp để về vừa khung |
| Thao tác | Huỷ giữa chừng (nút Huỷ hoặc phím Back), Hoàn tác 3 bước, về Ảnh gốc |
| Xuất ảnh | JPG chất lượng 94 (mặc định), PNG, WebP; lưu qua MediaStore |
| Lịch sử | Room: thumbnail, ngày giờ, chế độ, preset, kích thước; mở ảnh, xoá bản ghi hoặc xoá cả file, xoá hết |
| Giới hạn máy | ảnh vào trên 4096 px được thu nhỏ; hệ số phóng tự giảm để ảnh ra không quá 4096 px |

## Thuật toán

Module `core` là thuật toán của bản PC viết lại bằng Kotlin trên OpenCV. Thứ tự các bước: sửa phơi sáng, cân bằng trắng và tông da, rồi NLM khử nhiễu theo mức nhiễu đo được, Retinex và độ sáng (nếu bật), phóng Lanczos hoặc AI, CLAHE khi cần, unsharp có ngưỡng, tăng màu, cuối cùng tông tươi sáng.

Module này không phụ thuộc Android nên test được trên máy tính. Có 52 test, trong đó nhiều test so trực tiếp với ảnh do bản PC (Python) tạo ra:

| So với bản PC | PSNR |
| --- | --- |
| Cải thiện nhanh mặc định | 54.8 dB |
| Tương phản + làm nét mạnh | 53.9 dB |
| Ảnh tối (Retinex) | 46.9 dB |
| Số đo phân tích (mờ, sáng, bão hoà, nhiễu) | trùng tới 0.1 |
| Cân bằng trắng + sửa da + bão hoà (bộ Oppo) | trùng từng điểm ảnh; ước lượng nguồn sáng lệch dưới 1e-7 |
| Tăng màu + độ bóng da | 97.2 dB |
| Sửa ảnh quá tối | 361 dB (trùng từng điểm ảnh) |
| Sửa ảnh quá sáng | 97 dB |
| Sửa ảnh ngược sáng | 67 dB |
| Tông tươi sáng | 361 dB (trùng từng điểm ảnh) |

Trên 40 dB thì mắt thường không phân biệt được. Vì vậy thông số đã đo và chỉnh trên PC dùng được nguyên cho Android.

```bash
./gradlew -PcoreOnly :core:test     # chỉ cần JDK 17+, không cần Android SDK
```

## Build APK

1. Cài Android Studio (bản Ladybug trở lên), mở thư mục này. Studio tự tải Android SDK 35 và Gradle.
2. Bấm Run để chạy trên máy thật hoặc máy ảo, cần Android 10 trở lên.
3. Hoặc build bằng dòng lệnh: `./gradlew :app:assembleDebug`. File ra là `app/build/outputs/apk/debug/app-debug.apk`.

Phiên bản thư viện nằm trong `gradle/libs.versions.toml`. Nếu Studio báo phiên bản nào không có, đổi ở đó.

## Cấu trúc

```
core/   Kotlin JVM + OpenCV: Settings, Preset, Classic (quick enhance), Analysis + router, Enhancer (giới hạn, huỷ, cường độ),
        Exposure (sửa phơi sáng), Wb (cân bằng trắng, tông da), Phone (bộ lọc theo hãng), Color (tăng màu, độ bóng),
        SuperRes, FaceDetector
app/    Android: Compose UI (EditorScreen, CompareView, HistoryScreen), EditorViewModel, ImageIo (EXIF, MediaStore), Room
```

## Thư viện và giấy phép

| Thư viện | Dùng cho | Giấy phép |
| --- | --- | --- |
| OpenCV 4.12 (Android) | toàn bộ xử lý ảnh | Apache-2.0 |
| ONNX Runtime 1.31 (Android) | chạy model AI | MIT |
| Real-ESRGAN compact (realesr-general-x4v3, wdn) | Phóng to AI, Ảnh cũ | BSD-3-Clause |
| RetinaFace MobileNet-0.25 (facexlib) | dò mặt | MIT |
| Cydral age/gender (dlib-models), bản ONNX của age-and-gender (mowshon) | đoán tuổi, giới tính cho preset đối tượng | CC0-1.0 / MIT |
| Jetpack Compose, Material 3, Activity, Lifecycle, Room, ExifInterface | giao diện, lưu lịch sử, đọc EXIF | Apache-2.0 |
| Kotlin, kotlinx.coroutines | ngôn ngữ, chạy nền | Apache-2.0 |
| openpnp OpenCV 4.9 (chỉ để test core trên máy tính) | test | BSD-3 / Apache-2.0 |

Hai file `app/src/main/assets/models/realesr_compact_*.onnx` xuất từ bản PC bằng `tools/export_onnx.py`; ONNX Runtime trên máy tính ra giống PyTorch tới 95 dB. File `retinaface_mnet025.onnx` xuất bằng `tools/export_face_onnx.py`. GFPGAN (Chân dung AI) sẽ được chuyển sang ONNX ở bước sau. CodeFormer không dùng, vì giấy phép của nó không cho phép dùng thương mại.

## Thay đổi ở 0.7: Chất lượng cao nhất qua máy chủ

- Thẻ **Chất lượng cao nhất** trên màn hình chỉnh: bật thì ảnh gửi tới máy chủ Beauty HDR trên PC (bản PC: `NetAnh.exe
  --may-chu`), chọn mức Cao nhất (6: RestoreFormer++ cho mặt, DAT-2 cho cả ảnh), Tối đa (5) hoặc Tự động.
- **Cài đặt máy chủ**: tìm máy tính trong wifi (UDP broadcast cổng 8766) hoặc nhập địa chỉ (IP wifi, Tailscale
  100.x.x.x, hoặc `https://…` của Cloudflare Tunnel / GPU thuê), nhập mã 6 số hiện trên máy tính để ghép nối một lần.
- Gửi nguyên file gốc (giữ EXIF, không nén lại) nếu là JPG/PNG/WebP dưới 30 MB, còn lại (HEIC) nén JPEG 95. Máy chủ
  trả ảnh cạnh dài tối đa 4096 px. Hiện tiến độ của máy chủ (chờ, nạp model, làm nét mặt 2/5…), Huỷ được.
- Máy chủ tắt, mất wifi, lỗi, hết thời gian: **tự xử lý trên điện thoại** với thông số đang chọn và báo lý do. Máy tính
  huỷ ghép nối thì app xoá token và nhắc nhập mã mới. Mất mạng ngắn khi đang chờ được thử lại 30 giây.
- Máy khách ở `core/…/remote/RemoteClient.kt` (chỉ dùng java.net, test được trên JVM): `RemoteTest` đã chạy với máy
  chủ PC thật (ghép nối, sai mã, token sai, mức 6 ra ảnh có 5 mặt làm bằng RestoreFormer++).
- Quyền mới: INTERNET, ACCESS_NETWORK_STATE; cho phép HTTP (máy chủ trong mạng nhà) trong `network_security_config.xml`.
- API và cách cài máy chủ: `docs/MAY_CHU.md` của bản PC.

## Thay đổi ở 0.6

- Tông tươi sáng, trong trẻo (`Tone.kt`, cổng của `net_anh/tone.py` bản PC 0.7), bật sẵn mức 0,6: ảnh sau sửa hết u ám. Đo bản PC trên 15 ảnh: mặt sáng hơn 6 điểm L, độ tươi màu +13 %, điểm cháy không tăng.
- Phóng to Tự động theo cỡ ảnh (mặc định): ảnh nhỏ dưới 1000 px phóng 4× thay vì 2×; xem cùng cỡ, ảnh 4× nét gấp khoảng 2,5 lần mà vẫn giống ảnh gốc như 2× (đo bản PC).
- Cảnh báo ảnh rất nhỏ (dưới 400 px). Nhận hình đồ hoạ chính xác hơn với ảnh chụp tối. Gồm cả bản sửa lỗi 0.5.1.

## Thay đổi ở 0.5.1 (audit, chỉ sửa lỗi)

- Thoát app khi đang xử lý (hoặc đang nạp model, đang mở ảnh) không còn đóng phiên ONNX và giải phóng ảnh trong lúc luồng xử lý vẫn dùng: trước đây có thể sập app do lỗi bộ nhớ native. Giờ đợi việc đang chạy dừng rồi mới giải phóng.

## Chưa làm / bước tiếp

- Chưa build và chưa chạy thử trên máy Android thật. Máy cloud dùng để viết mã không tải được Android SDK. Phần giao
  diện máy chủ (thẻ Chất lượng cao nhất, hộp Cài đặt máy chủ) vì vậy chưa biên dịch thử; phần máy khách trong `core` đã
  biên dịch và chạy test.
- Token máy chủ lưu trong SharedPreferences thường (chưa mã hoá bằng Keystore).
- Chân dung AI bằng GFPGAN ONNX (dò mặt đã có).
- Đo tốc độ thật trên điện thoại; trên CPU máy chủ, ảnh 240×240 phóng 2× mất 0,33 giây.

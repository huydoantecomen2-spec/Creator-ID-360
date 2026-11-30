# Nghiên cứu: cổng tab Da (skin.py PC 0.30.0) sang Kotlin

Nguồn: `net_anh/skin.py` bản PC 0.30.0 (NGHIEN_CUU PC: LoG đa thang của NessAiver 2013 để dò điểm nhỏ; tách tần số của nhiếp
ảnh: sửa ở tầng giữa và thấp, giữ vân da; ngưỡng thích nghi 3,5 × MAD để da nhiễu không báo nhầm).

So sánh các cách làm: (1) gọi máy chủ PC: chạy đúng mã gốc nhưng cần máy chủ; (2) cổng sang Kotlin + OpenCV Java: chạy offline,
thuật toán chỉ dùng OpenCV nên cổng sát từng dòng được. Chọn (2) cho Da vì không cần model.

Khác bản PC: điện thoại chưa có ParseNet nên mặt nạ da lấy từ `Deshine.skinMask512` (màu da YCrCb + elip mặt), mặt nạ mắt là
hai elip theo vị trí chuẩn FFHQ (`Skin.eyeMask512`). Mặt nạ kém chính xác hơn ParseNet: có thể sót hoặc lấn nhẹ vùng viền.

Kiểm: `SkinTest` chạy cùng ảnh, mặt nạ, mức mặc định với skin.py: PSNR 64 dB so với kết quả PC (ảnh a05, 625×650). Ảnh này
chỉ có tàn nhang và sẹo nhẹ; chưa có ca nám, mụn đỏ, quầng thâm nặng, chưa thử trên điện thoại.

## Ảnh thẻ trên điện thoại (0.14.0)
Nguồn: net_anh/idphoto.py bản PC 0.35.0 (cỡ chuẩn, tỉ lệ đầu và đường mắt từng cỡ, xoay thẳng mắt, xếp tờ in 300 dpi). So sánh: chỉ cổng phần cắt + xếp tờ in (đối chiếu số điểm ảnh với PC, PSNR rất cao, `IdPhotoTest`); chưa cổng phần kiểm tra đạt chuẩn, đo đỉnh tóc/vai bằng mặt nạ người (cần ParseNet/mặt nạ), nên chiều cao đầu chỉ ước từ khung mặt (khung × 1,38). Phần đó vẫn làm ở PC.

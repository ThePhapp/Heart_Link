# Bổ sung Phase 2 — Chi phí pair lock

Trạng thái cuối 14/12/2026: hoàn tất sửa pair lock, điều tra lỗi client, đo lại 3 cặp
keep-alive và đối soát raw. **Gate zero-error của lượt keep-alive đạt**.
Chat mixed vẫn có đánh đổi hiệu năng; xem kết quả cuối dưới đây trước khi nhận PR.

Nhánh `feat/supplement-swipe-performance`, baseline main `82177c4`.
Mục tiêu: giảm số lần trao đổi JDBC trong đường swipe, giữ nguyên transaction lock,
khóa cặp đối xứng, timeout 2 giây, HTTP 503 khi hết thời gian chờ và rollback nguyên tử.

## Thay đổi kỹ thuật

`PairLockRepository.acquire` trước đây chạy 4 statement: đọc timeout cũ,
đặt timeout 2s, lấy advisory transaction lock, khôi phục timeout cũ.
Bản mới dùng một statement với ba CTE `MATERIALIZED` có phụ thuộc dữ liệu:
`previous → configured → locked → restore`. PostgreSQL vẫn giữ advisory lock
đến commit/rollback; kết thúc statement không nhả khóa. Khi lock lỗi, transaction
bị abort và SQLSTATE `55P03` vẫn ánh xạ `SWIPE_LOCK_TIMEOUT`.

Không đổi cách hash cặp, schema, admission cap hoặc kiểm tra reciprocal like.
Truy vấn reverse like vẫn là statement sau khi acquire hoàn tất ở READ COMMITTED.

## Kiểm chứng tính đúng

`PairLockCollisionIT` bổ sung timeout của caller `713ms`, lấy lại khóa cùng cặp đảo chiều,
connection khác không lấy được khóa trước commit và lấy được sau commit.
Test collision hiện có vẫn kiểm timeout, rollback và retry không lẫn match.
Full verify local đạt 78 unit + 72 integration, không lỗi/skip.
[CI source](https://github.com/ThePhapp/Heart_Link/actions/runs/49135850772) đã xác nhận
78 unit + 72 integration đạt, không lỗi/skip; báo cáo benchmark không thay thế test concurrency.

[Staging/rollback #49137145348](https://github.com/ThePhapp/Heart_Link/actions/runs/49137145348)
đạt smoke, image rollback, restore DB và evidence gate trên candidate
`78a5ddf64548047867913135918881ce9521b330` (cùng source Java với bản cuối).
Image ID `sha256:530135f395ec6724368e0fae395ce9c526b829b017b5a0ada2109ca4b5d30819`.
Các commit sau candidate cập nhật validator/báo cáo/bằng chứng, không đổi source Java.
CI [#49137378521](https://github.com/ThePhapp/Heart_Link/actions/runs/49137378521)
đạt sau khi đóng gói số liệu. PR bàn giao: [#36](https://github.com/ThePhapp/Heart_Link/pull/36).
Smoke/recovery pass không thay thế yêu cầu zero transport error trong benchmark.

## Phạm vi phần bổ sung

Đóng phần giảm round trip pair lock và bằng chứng so sánh main/candidate.
Các bài đo bật rate limiter, nhiều SSE trong thời gian dài, REST fetch sau hint và capacity
production vẫn chưa thực hiện ở benchmark này. Đây là giới hạn của kết luận, không đánh dấu
chúng thành đã tối ưu. Thay đổi chỉ nên được nhận khi correctness và mixed chat vẫn đạt.

## Phương pháp đo

So sánh hai JAR baseline/candidate trên cùng PostgreSQL 16.16 Docker, Windows 11,
Java local, heap 128–512 MiB, pool 10, admission cap 8, limiter tắt, 200.000 user.
Mỗi cặp dùng JVM và database mới. Ba cặp chạy thứ tự main/candidate,
candidate/main, main/candidate. Mỗi case 5 giây warmup, 30 giây đo, 8 worker.
Uniform chọn 1.000 target, hot dùng 1 target; mixed có 4 reader và 4 swiper.
Mỗi phiên kiểm reciprocal/duplicate invariants trước đo.

Máy dùng chung với Docker và các ứng dụng khác nên có nhiễu. Client vòng kín,
CPU chỉ đo JVM app. Warmup mixed dùng route đọc chat; không coi đây là steady-state production.
Đợt `target/supplement-perf` cũ bị ngắt ở lượt 2 và không được dùng để kết luận.
Đợt `target/supplement-final` chưa đo được vì thiếu cấu hình xác thực psql cũng bị loại.
Chỉ nhận đợt đủ 3 cặp trong `target/supplement-final-complete`.

## Kết quả

Đủ ba cặp tại `supplement-final-complete`. Trung vị (main → candidate):

| Workload | Successful RPS | p95 ms | CPU ms / successful request |
|---|---:|---:|---:|
| Uniform swipe | 494,43 → 579,51 (+17,2%) | 28,12 → 24,41 (−13,2%) | 2,846 → 2,507 (−11,9%) |
| Hot swipe | 526,77 → 628,19 (+19,3%) | 27,77 → 22,35 (−19,5%) | 1,898 → 1,652 (−13,0%) |
| Mixed swipe | 234,95 → 294,21 (+25,2%) | 30,56 → 26,84 (−12,2%) | 2,099 → 1,757 (−16,3%, toàn mixed) |
| Mixed chat read | 458,26 → 457,66 (−0,13%) | 20,99 → 22,57 (+7,5%) | Cùng CPU mixed |

**Một lỗi transport `status=0` ở candidate/run3/mixed/chat_read**, trong 13.242 request
của nhóm (13.241 HTTP 200). p95 giữ mẫu lỗi, successful RPS loại lỗi.
Mọi nhóm correctness đều `2000|1000|2000|0`, gồm 2.000 HTTP 201 và 1.000 duplicate 409.
Gate mặc định yêu cầu không lỗi vẫn **FAIL**; không tuyên bố nghiệm thu zero-error.
`--allow-transport-errors` chỉ cho phép đối soát và trình bày dữ liệu lỗi; không biến nó thành pass.
Lượt xác nhận `supplement-confirmation` mất kết nối DB khi Docker engine ngừng hoạt động,
không dùng số liệu lượt dở đó. Chưa xác định nguyên nhân lỗi transport của lượt đầy đủ.

Gói [raw nén/manifest/summary/comparison](../benchmark/results/supplement-swipe/)
giữ dữ liệu ba cặp và `validation.json` với `unexpected_responses=1`.
Kết luận: có cải thiện swipe trong phép đo này, chat p95 tăng nhẹ và cần kiểm tra lại
transport/host trước khi khẳng định ổn định tải cao. Các thay đổi đã qua test chức năng.
Không so tuyệt đối RPS ở đây với T25 (PG17 native, thời điểm/môi trường khác).
T25 uniform −33,7% vẫn là kết quả lịch sử; phép đo main/candidate này không đủ
chứng minh đã phục hồi ngang Phase 1.

## Tái lập

### Kết quả cuối với keep-alive

Gói [supplement-keepalive](../benchmark/results/supplement-keepalive/) có đủ ba cặp,
30 nhóm summary, **0 lỗi HTTP/transport ngoài dự kiến**, sáu correctness invariants đạt.
Không retry request lỗi. Đây là thí nghiệm mới so sánh main/candidate cùng client keep-alive.

| Chỉ tiêu trung vị | Main | Candidate | Thay đổi |
|---|---:|---:|---:|
| Uniform swipe successful RPS | 545,89 | 768,11 | +40,7% |
| Uniform p95 ms | 18,81 | 13,12 | −30,3% |
| Uniform CPU ms/success | 3,766 | 2,591 | −31,2% |
| Hot swipe successful RPS | 608,22 | 739,72 | +21,6% |
| Hot p95 ms | 16,69 | 14,54 | −12,9% |
| Mixed swipe successful RPS | 289,72 | 332,42 | +14,7% |
| Mixed swipe p95 ms | 18,62 | 16,08 | −13,6% |
| Mixed chat read successful RPS | 695,30 | 642,50 | −7,6% |
| Mixed chat read p95 ms | 7,71 | 8,48 | +10,0% |

Kết luận: client keep-alive loại được lỗi socket trong lượt xác nhận này; không chứng minh
mọi lỗi transport tương lai được loại bỏ. Giảm round trip cải thiện swipe và CPU/request.
Chat p95 vẫn tăng khoảng 0,77 ms và RPS giảm 7,6%; giữ là **P2 cần theo dõi**, chưa sửa.
Không tuyên bố mọi endpoint đều nhanh hơn, không ghép các client cũ/mới thành một kết quả.
Muốn đặt gate chat không regression phải đo riêng tỷ trọng đọc/ghi và giới hạn nhận swipe,
đánh giá lại admission cap trước khi đổi cấu hình; không giảm cap chỉ để làm đẹp báo cáo này.
Trong phạm vi demo, bản này sẵn sàng review với đánh đổi công khai; production chưa được nghiệm thu.

Kiểm chứng strict:
`python -B benchmark/summarize_supplement.py benchmark/results/supplement-keepalive --check`.
Các gói cũ vẫn giữ nguyên manifest và lỗi, không thay thế hoặc xóa dữ liệu âm.

### Điều tra transport sau bàn giao đầu

Lượt `supplement-confirmation-v2` hoàn tất ba cặp, 352.638 request, có một lỗi
ở **main/run3/mixed/chat_read**: `WinError 10055`, thiếu buffer/tài nguyên socket phía Windows client.
Chi tiết exception nằm trong [gói xác nhận](../benchmark/results/supplement-confirmation/).
Điều này xác nhận giới hạn client của lượt này; lỗi của lượt trước chỉ ghi `URLError`
nên không thể khẳng định cùng nguyên nhân. Không có thay đổi server chat để chữa lỗi client.

Runner bổ sung chuyển sang HTTP/1.1 keep-alive cho **cả hai** phiên bản, dùng kết nối
riêng cho mỗi thread/port, đóng khi kết thúc app, đóng kết nối lỗi và không retry request lỗi.
T25 mặc định tiếp tục dùng cách tạo kết nối gốc; dữ liệu T25 không bị tính lại theo client mới.
Test `test_http_connection_reuse.py` dùng HTTP server thật để kiểm cùng socket cho hai request,
và ngắt kết nối được ghi lỗi đúng một lần, không retry. Bản đo keep-alive là thí nghiệm riêng;
không gộp các lượt raw khác giao thức client để tính một trung vị.

Từ `heartlink/`, chuẩn bị Java 21, Python 3.11+, `psutil`, psql và PostgreSQL test cô lập.
Build baseline từ checkout `82177c4`, candidate từ nhánh bổ sung; giữ hai JAR riêng.
Không chạy Maven test đồng thời với benchmark trên cùng host.

```powershell
docker compose -f docker-compose.test.yml up -d --wait
$env:PGPASSWORD='test'
python -B benchmark/supplement_swipe.py --baseline-jar target/supplement-main.jar --candidate-jar target/heartlink-0.0.1-SNAPSHOT.jar --output target/supplement-new --psql 'C:/Program Files/PostgreSQL/17/bin/psql.exe'
python -B benchmark/summarize_supplement.py target/supplement-new
python -B benchmark/package_supplement.py target/supplement-new target/supplement-package
python -B benchmark/summarize_supplement.py target/supplement-package --check
```

Đối soát gói đã lưu có lỗi transport công khai:
`python -B benchmark/summarize_supplement.py benchmark/results/supplement-swipe --check --allow-transport-errors`.
Lệnh không có cờ này phải từ chối gói; đây là hành vi có chủ đích.

Runner tạo/xóa DB UUID `heartlink_t25_*`, không reset DB ứng dụng.
Output phải là thư mục mới. Manifest, raw nén, summary, invariants và resource counters
được đóng gói; application logs và JAR không commit.
`PairLockCost.java` là microbenchmark JDBC phụ trợ (driver PostgreSQL trên classpath,
JDBC URL làm tham số đầu, source PairLockRepository làm tham số thứ hai),
chỉ dùng DB thử với user/password `postgres/test`; kết quả không đại diện HTTP endpoint.

# T24 — SSE slow-reader và lifecycle regression

## Thay đổi

- Thêm `NotificationStreamLifecycleIT` kiểm thử SSE qua HTTP thật: client ngừng đọc và queue đầy, ngắt kết nối giữa lúc dispatch, JWT hết hạn, gọi close lặp và nhiều thiết bị cùng user. Sau khi ngắt client chậm, client khỏe vẫn nhận event.
- Thêm `NotificationStreamRestartIT`: đóng ứng dụng khi SSE còn mở, xác nhận response kết thúc và connection/queue/worker gauges được dọn; khởi động context mới và xác nhận kết nối SSE mới hoạt động.
- Kiểm tra sau cleanup các gauge `heartlink.sse.connections`, `heartlink.sse.dispatch.active` và `heartlink.sse.dispatch.queued` đều về `0`.
- Thêm gauge `heartlink.sse.dispatch.threads` để kiểm chứng tổng worker thread của pool không vượt cấu hình.
- Sửa lifecycle trong `NotificationStream`: xóa connection ngay cả khi servlet timeout đã tự đóng response; xóa connection sau `complete` hoặc `completeWithError` để không phụ thuộc vào callback completion chạy sau đó.
- Kiểm tra REST notification history vẫn lấy được match đã bỏ lỡ khi SSE đã ngắt.

## Cấu hình kiểm tra tài nguyên

Integration test dùng giới hạn nhỏ để tái hiện tải dễ lặp:

| Giới hạn | Giá trị |
| --- | ---: |
| Tổng SSE connection | 2 |
| SSE connection mỗi user | 2 |
| Writer thread | 1 |
| Pending event mỗi connection | 1 |
| Hàng đợi executor | 2 (theo `maximum-connections`) |
| Worker thread tối đa sau cleanup | 1 (core thread có thể còn sống khi ứng dụng tiếp tục chạy) |

Ở tình huống slow-reader, publisher phải phát hiện queue overflow và hoàn thành lượt publish dưới 2 giây. Scenario có một subscriber; lần overflow đầu tiên đóng connection nên counter `SSE_QUEUE_OVERFLOW` tăng **1 incident** trước khi các lượt publish tiếp theo kết thúc. Đây là số incident overflow được metric đếm, không phải số frame pending bị xóa khỏi mailbox. Test đọc lại stream sau đó để xác nhận server hoàn tất việc đóng; các gauge connection, worker đang chạy và task đang chờ phải về `0`, tổng worker thread không vượt `1`.

Client đang idle có thể được phát hiện ngắt kết nối ở lần heartbeat kế tiếp (chu kỳ 15 giây). Test chờ tối đa 22 giây cho tình huống đó. Timeout JWT và shutdown được kiểm tra riêng.

## Kết quả đã chạy

- `mvn -B "-Dmaven.repo.local=target/.m2-cache" -DskipTests test-compile` — **BUILD SUCCESS**.
- `-Dit.test=NotificationStreamLifecycleIT` qua Failsafe — **5 test, 0 failure, 0 error, 0 skipped** (trước khi thêm kiểm thử ngắt giữa dispatch).
- `-Dit.test=NotificationStreamIT,NotificationStreamLifecycleIT,NotificationStreamRestartIT` qua Failsafe — **8 test, 0 failure, 0 error, 0 skipped**. Bao gồm quota/recipient T23, disconnect trong dispatch, và shutdown/restart.
- `mvn verify` — **71 unit test pass**; integration suite chạy 58 test nhưng có 17 error do một số integration test khác kết nối trực tiếp tới `127.0.0.1:55432`/`localhost:55432`, trong khi môi trường hiện tại chỉ có PostgreSQL test tại `127.0.0.1:55832`. T24 và T23 được chạy riêng với URL `55832` và đều pass. Toàn bộ integration suite chưa được xác nhận xanh trong môi trường này.
- CI run `#80` cho commit `6003b23` — các test T23/T24 đều pass; toàn suite có **60 test, 0 failure, 1 error** tại `DatabaseUpgradeAndDriftIT.verifyTestPostgresReachable` vì PostgreSQL báo `sorry, too many clients already`. Đã giới hạn Hikari pool của các application context tạm trong `NotificationStreamRestartIT` ở 2 connection; chạy lại riêng T23/T24 được **8 pass, 0 failure, 0 error, 0 skipped**. Cần chạy lại full CI để xác nhận lỗi cạn connection đã hết.
- Lần CI kế tiếp với pool CI bằng 2 đã hết lỗi cạn connection nhưng làm `SwipeIdempotencyIT.sameKeyWaitsForOwnerAndCanBeReservedAfterRollback` fail ở bước chờ PostgreSQL báo blocker; test cần đồng thời hai transaction và một connection để poll. Đã nâng pool CI lên 4, giữ context cache ở 8; local run với cấu hình này gồm `SwipeIdempotencyIT` và T23/T24 được **13 pass, 0 failure, 0 error, 0 skipped**. Full CI với cấu hình pool 4 chưa chạy lại.

Lệnh chạy integration T23/T24 trên PowerShell:

```powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://127.0.0.1:55832/heartlink_test'
mvn -B "-Dmaven.repo.local=target/.m2-cache" "-Dit.test=NotificationStreamIT,NotificationStreamLifecycleIT,NotificationStreamRestartIT" failsafe:integration-test failsafe:verify
```

## Giới hạn kiểm chứng

- Các gauge hiện có đo số SSE connection trong registry, worker đang chạy và task trong dispatcher queue; chúng không đo tổng số thread của JVM hay socket TCP ở hệ điều hành.
- Metric `SSE_QUEUE_OVERFLOW` đếm incident khi mailbox đã đầy; hiện không đếm riêng từng frame pending bị xóa khi connection đóng. Test bảo đảm counter tăng, còn số frame bị loại bỏ không được đo riêng.
- Không chạy full-message integration của T30 và không sửa chat service/API.
- Full integration suite cần PostgreSQL test lắng nghe ở cổng `55432` hoặc cần các test độc lập kia được cấu hình dùng URL test hiện tại.

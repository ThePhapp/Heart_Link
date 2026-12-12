# T28 — Bounded Batch Cleanup & Database Backup / Restore Recovery Runbook

- **Phụ trách:** Khang (**T28** — Batch cleanup và backup/restore rehearsal)
- **Phụ thuộc:** **T27** (`RetentionProperties`, `RetentionCleanupRepository`, `RetentionCleanupService`, `SchemaDriftValidator`)
- **Phạm vi bàn giao:**
  - Bounded cleanup job có giới hạn thời gian giao dịch/khóa & single-flight guard: [RetentionProperties.java](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/src/main/java/com/example/heartlink/common/retention/RetentionProperties.java), [RetentionCleanupRepository.java](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/src/main/java/com/example/heartlink/common/retention/RetentionCleanupRepository.java), [RetentionCleanupService.java](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/src/main/java/com/example/heartlink/common/retention/RetentionCleanupService.java)
  - Kiểm thử multi-batch, lock timeout & retry: [RetentionPropertiesAndCleanupTests.java](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/src/test/java/com/example/heartlink/common/retention/RetentionPropertiesAndCleanupTests.java), [BatchCleanupRetryAndLockBoundIT.java](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/src/test/java/com/example/heartlink/common/retention/BatchCleanupRetryAndLockBoundIT.java)
  - CLI backup / restore / diễn tập staging & unit tests: [db_backup_restore.py](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/scripts/db_backup_restore.py), [test_db_backup_restore.py](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/scripts/test_db_backup_restore.py)

---

## 1. Kiến Trúc Bounded Batch Cleanup (Không Giữ Transaction / Lock Vô Hạn)

1. **Giới hạn phạm vi bảng & cutoff nghiêm ngặt (`<`):**
   - Chỉ dọn `refresh_tokens` (`expires_at < now - 5m OR (revoked_at IS NOT NULL AND revoked_at < now - 24h)`) và `swipe_idempotency_keys` (`expires_at < now - 5m`).
   - **Không bao giờ chạm vào active/near-expiry/exact-cutoff token & key**, và **không bao giờ xóa `users`, `swipes`, `matches`, `messages`, `notifications`**.
2. **Bốn lớp bảo vệ chống giữ transaction hoặc lock vô hạn:**
   - **Giao dịch lô ngắn độc lập (`PROPAGATION_REQUIRES_NEW`):** Mỗi lô xóa tối đa `app.retention.batch-size=500` dòng rồi commit ngay; tối đa `app.retention.max-batches-per-run=10` lô mỗi chu kỳ mỗi bảng (`5.000` dòng/chu kỳ), dừng sớm ngay khi lô xóa `< batchSize`.
   - **`FOR UPDATE SKIP LOCKED`:** Bỏ qua ngay mọi dòng đang bị khóa bởi giao dịch xác thực hoặc `tryReserve` idempotency đang bay.
   - **Giới hạn thời gian cứng ở cả Spring & PostgreSQL (`app.retention.batch-transaction-timeout=PT5S`, hợp lệ `PT0.2S..PT60S`):** Mỗi giao dịch lô áp dụng `TransactionTemplate.setTimeout(...)` kèm `SET LOCAL lock_timeout = '<timeout/2>ms'` và `SET LOCAL statement_timeout = '<timeout>ms'` (tự reset khi kết thúc giao dịch lô). Ngay cả khi bảng bị khóa `ACCESS EXCLUSIVE`, lô dọn sẽ tự hủy nhanh thay vì treo kết nối HikariCP.
   - **Single-flight & Retry an toàn (`AtomicBoolean`):** Chặn hai chu kỳ chồng lấp nhau; nếu lô thứ `k` gặp lỗi tạm thời hoặc timeout, các lô `1..k-1` đã commit vẫn được giữ nguyên, cờ `running` được nhả trong `finally`, và lần retry tiếp theo tiếp tục dọn sạch phần còn lại.

---

## 2. Nguyên Tắc Cứng Về Backup / Restore & Rollback Schema

> **[QUY TẮC BẮT BUỘC 1 — KHÔNG DÙNG DB BENCHMARK]:** Tuyệt đối không dùng các database benchmark (`*bench*`, `heartlink_t18_*`, `heartlink_t19_*`, `heartlink_t20_*`, `heartlink_t25_*`) cho sao lưu, khôi phục hay diễn tập vận hành. `scripts/db_backup_restore.py` chặn cứng ở tầng CLI với `[T28-DB-GUARD]`.

> **[QUY TẮC BẮT BUỘC 2 — KHÔNG COI CHẠY IMAGE CŨ LÀ ROLLBACK SCHEMA]:**
> - Triển khai lại container/JAR phiên bản cũ trên một database đã chạy Flyway migration mới **KHÔNG PHẢI** là rollback schema.
> - Với `spring.jpa.hibernate.ddl-auto=validate`, `spring.flyway.validate-on-migrate=true` và `SchemaDriftValidator`, image cũ chạy trên schema đã thay đổi (hoặc có version Flyway mới / cột / constraint khác) sẽ thất bại lúc khởi động hoặc gây bất nhất dữ liệu ngầm.
> - **Khi cần rollback một thay đổi schema hoặc sự cố dữ liệu:** Bắt buộc khôi phục bản `pg_dump --format=custom` đã kiểm chứng từ **trước thời điểm nâng cấp** vào một **database đích mới/sạch**, kiểm tra đủ row count + 10 FK + sequence + `flyway_schema_history`, rồi mới trỏ đúng phiên bản image tương ứng với schema của bản backup đó vào database đã khôi phục.

---

## 3. Biên Bản Diễn Tập Thực Tế Backup / Restore & HTTP Smoke Trên Staging Riêng

- **Thời gian thực thi (UTC):** `2026-12-12T05:31:33.484422Z` $\rightarrow$ `2026-12-12T05:32:20.145083Z` (`46.66s`)
- **Môi trường cô lập:** Container PostgreSQL 16 riêng `heartlink-t28-staging-pg-73be8840` (`postgres:16-alpine`), profile ứng dụng `SPRING_PROFILES_ACTIVE=staging`, `benchmark_db_used = false`
- **Database nguồn:** `heartlink_staging_rehearsal_src`
- **File backup:** `heartlink_staging_rehearsal.dump` (`23.058` bytes, `57` mục TOC, SHA-256: `517cc36508002a34c54ab1233452b3f62317de80a5c419be3d5ed2d3c3a805de`)
- **Database khôi phục độc lập:** `heartlink_staging_rehearsal_restored`

### 3.1 Trích lục Log Lệnh Thực Tế & Timestamp (đã che bí mật `[REDACTED]`)

```text
[01] 2026-12-12T05:31:33.484501Z -> 2026-12-12T05:31:33.824773Z (340.29 ms) exit=0 | step=start_staging_postgres_container
     cmd : docker run -d --rm --name heartlink-t28-staging-pg-73be8840 -p 127.0.0.1:56637:5432 -e POSTGRES_DB=heartlink_staging_rehearsal_src -e POSTGRES_USER=heartlink_staging -e POSTGRES_PASSWORD=[REDACTED] postgres:16-alpine

[02] 2026-12-12T05:31:35.174647Z -> 2026-12-12T05:31:45.951461Z (10776.85 ms) exit=0 | step=boot_staging_app_on_source_db
     cmd : SPRING_PROFILES_ACTIVE=staging java -Xms128m -Xmx512m -jar heartlink-0.0.1-SNAPSHOT.jar --server.port=56640 (db=heartlink_staging_rehearsal_src)
     info: Readiness HTTP 200

[41] 2026-12-12T05:31:52.043097Z -> 2026-12-12T05:31:52.330902Z (287.77 ms) exit=0 | step=pg_dump:heartlink_staging_rehearsal_src
     cmd : docker exec -i -e PGPASSWORD=[REDACTED] heartlink-t28-staging-pg-73be8840 pg_dump --format=custom --no-owner --no-privileges --blobs -h 127.0.0.1 -p 5432 -U heartlink_staging -d heartlink_staging_rehearsal_src

[42] 2026-12-12T05:31:52.340115Z -> 2026-12-12T05:31:52.482159Z (142.0 ms) exit=0 | step=pg_restore_list:heartlink_staging_rehearsal.dump
     cmd : docker exec -i -e PGPASSWORD=[REDACTED] heartlink-t28-staging-pg-73be8840 pg_restore --list

[44] 2026-12-12T05:31:52.628423Z -> 2026-12-12T05:31:52.802120Z (173.68 ms) exit=0 | step=create_target_db:heartlink_staging_rehearsal_restored
     cmd : docker exec -i -e PGPASSWORD=[REDACTED] heartlink-t28-staging-pg-73be8840 psql -X -qAt -v ON_ERROR_STOP=1 -h 127.0.0.1 -p 5432 -U heartlink_staging -d postgres

[45] 2026-12-12T05:31:52.802344Z -> 2026-12-12T05:31:53.131004Z (328.63 ms) exit=0 | step=pg_restore:heartlink_staging_rehearsal_restored
     cmd : docker exec -i -e PGPASSWORD=[REDACTED] heartlink-t28-staging-pg-73be8840 pg_restore --no-owner --no-privileges --exit-on-error --single-transaction -h 127.0.0.1 -p 5432 -U heartlink_staging -d heartlink_staging_rehearsal_restored

[84] 2026-12-12T05:31:59.586362Z -> 2026-12-12T05:32:13.943430Z (14357.11 ms) exit=0 | step=boot_staging_app_on_restored_db
     cmd : SPRING_PROFILES_ACTIVE=staging java -Xms128m -Xmx512m -jar heartlink-0.0.1-SNAPSHOT.jar --server.port=56679 (db=heartlink_staging_rehearsal_restored)
     info: Readiness HTTP 200 + Hibernate validate + SchemaDriftValidator V1..V3 passed
```

### 3.2 Đối Chiếu Row Count, ID Bounds, SHA-256 Digest, Sequence & 10 FK Trước Backup vs. Sau Restore

| Bảng | Pre-Backup Rows (`min..max ID`) | Post-Restore Rows (`min..max ID`) | SHA-256 Row Content Digest (Trước == Sau) | Next Sequence ID | Post-Smoke Rows |
|---|---:|---:|---|---:|---:|
| `users` | `4` (`1..4`) | `4` (`1..4`) | `8fd73950bc6e80c8...` (**Khớp 100%**) | `5` (`healthy`) | `4` |
| `refresh_tokens` | `4` (`1..4`) | `4` (`1..4`) | `da45b0322387f25a...` (**Khớp 100%**) | `5` (`healthy`) | `6` *(+2 từ login & refresh smoke)* |
| `swipes` | `4` (`1..4`) | `4` (`1..4`) | `4c43317fc9dba694...` (**Khớp 100%**) | `5` (`healthy`) | `4` *(idempotent replay không tạo bản sao)* |
| `matches` | `2` (`1..2`) | `2` (`1..2`) | `9a0a773f435b6446...` (**Khớp 100%**) | `3` (`healthy`) | `2` |
| `messages` | `2` (`1..2`) | `2` (`1..2`) | `44c8ee11eb1c294e...` (**Khớp 100%**) | `3` (`healthy`) | `3` *(+1 tin nhắn gửi mới sau restore, `id=3`)* |
| `notifications` | `4` (`1..4`) | `4` (`1..4`) | `dc3f456499c499e4...` (**Khớp 100%**) | `5` (`healthy`) | `4` |
| `swipe_idempotency_keys` | `1` *(composite PK)* | `1` *(composite PK)* | `d0caaa3f15605b88...` (**Khớp 100%**) | — | `1` |

- **Kiểm tra `flyway_schema_history`:** `1:true,2:true,3:true` (khớp 100%).
- **Kiểm tra toàn vẹn 10 khóa ngoại (`foreign_key_constraint_count = 10`):** `0` dòng mồ côi trên cả 10 quan hệ FK ở cả 3 mốc (`pre_backup`, `post_restore`, `post_smoke`).

### 3.3 Kết Quả 5 Bài Smoke HTTP Trực Tiếp Trên Database Đã Restore

1. **`actuator_readiness` (`HTTP 200`):** Khởi động thành công dưới `SPRING_PROFILES_ACTIVE=staging`, vượt qua `Hibernate ddl-auto=validate` và `SchemaDriftValidator` (`V1..V3`).
2. **`auth_login_and_refresh_rotation_and_revoked_rejection` (`HTTP 200 / 200 / 401`):** Đăng nhập lại bằng mật khẩu BCrypt trước backup thành công; xoay vòng (rotate) active refresh token trước backup thành công (`200`); từ chối đúng refresh token đã bị thu hồi trước backup (`401 INVALID_REFRESH_TOKEN`).
3. **`recommendations_antijoin_and_idempotency_replay` (`HTTP 200 / 201`):** API gợi ý giữ nguyên anti-join (loại self & hồ sơ đã quẹt trước backup); gửi lại swipe kèm `Idempotency-Key` trước backup trả về đúng snapshot `201` mà không sinh dòng swipe/match trùng.
4. **`active_and_cancelled_match_integrity` (`HTTP 200`):** Cả hai thành viên của match `ACTIVE` thấy đúng `total = 1` và thông tin đối tác; match đã `CANCELLED` trước backup vẫn bị loại khỏi danh sách active.
5. **`chat_history_and_post_restore_send_and_delta` (`HTTP 200 / 201 / 200`):** Đọc đủ 2 tin nhắn trước backup theo thứ tự; gửi tin nhắn mới sau restore nhận `HTTP 201` với `id = 3` (chứng minh sequence không xung đột khóa chính); truy vấn delta `?after=2` trả đúng tin nhắn `id = 3`.

---

## 4. Quy Trình Vận Hành Khôi Phục Chuẩn (Recovery Runbook)

### Bước 1: Tạo bản sao lưu chuẩn trước mỗi đợt nâng cấp hoặc định kỳ
```bash
python scripts/db_backup_restore.py backup \
  --pg-host <STAGING_OR_PROD_DB_HOST> --pg-port 5432 \
  --pg-user <DB_USER> \
  --source-db heartlink_staging \
  --output-dump backups/heartlink_staging_$(date -u +%Y%m%dT%H%M%SZ).dump
```
- Lệnh tự động kiểm tra chặn tên DB benchmark, xuất file `.dump` (`pg_dump --format=custom --no-owner --no-privileges --blobs`), kiểm tra danh mục `pg_restore --list` và lưu file cạnh bên `.dump.metadata.json` chứa SHA-256, row counts, ID bounds, digests, sequence state và `flyway_schema_history`.

### Bước 2: Cô lập lưu lượng ghi & Khôi phục vào Database Đích Tách Biệt
1. Dừng hoặc chuyển ứng dụng sang chế độ ngừng nhận kết nối ghi để tránh split-brain.
2. **Không ghi đè trực tiếp lên DB đang lỗi** (giữ nguyên DB sự cố để điều tra pháp y cho tới khi nghiệm thu xong bản khôi phục). Khôi phục vào một database đích mới (ví dụ `heartlink_staging_recovery_<YYYYMMDD>`):
   ```bash
   python scripts/db_backup_restore.py restore \
     --pg-host <DB_HOST> --pg-port 5432 \
     --pg-user <DB_USER> \
     --input-dump backups/heartlink_staging_<TIMESTAMP>.dump \
     --source-db heartlink_staging \
     --target-db heartlink_staging_recovery_<YYYYMMDD>
   ```
   - Script tự động xác minh SHA-256 của file `.dump` khớp với `.metadata.json`, chạy `pg_restore --exit-on-error --single-transaction`, đối chiếu khớp 100% row count của cả 7 bảng, kiểm tra `0` dòng mồ côi trên cả 10 FK và kiểm tra toàn bộ sequence `next_allocated_id > max(id)`.

### Bước 3: Khởi động đúng phiên bản Image khớp với Schema của Bản Backup & Chạy Smoke
1. Tra trường `flyway_history` trong `.dump.metadata.json` và triển khai **đúng phiên bản image ứng dụng tương thích với phiên bản schema đó** (nhắc lại: **không dùng image cũ trỏ vào DB đã migrate lên version mới**).
2. Trỏ `DB_URL` sang database vừa khôi phục, xác nhận `/actuator/health/readiness` trả `HTTP 200`, và chạy kiểm tra nhanh đăng nhập + danh sách match + lịch sử chat trước khi mở lại traffic.

### Bước 4: Lệnh chạy lại toàn bộ buổi diễn tập tự động từ mã nguồn
```bash
cd heartlink
./mvnw -B package -DskipTests
python scripts/db_backup_restore.py rehearse \
  --jar target/heartlink-0.0.1-SNAPSHOT.jar \
  --output-dir target/t28-rehearsal
```


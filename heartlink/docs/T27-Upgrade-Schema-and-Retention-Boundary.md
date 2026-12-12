# T27 — Xác Nhận Upgrade / Schema Drift & Chính Sách Retention Boundary

- **Phụ trách:** Khang (**T27** — Xác nhận upgrade/schema và retention boundary)
- **Phụ thuộc:** **T04** (`SchemaDriftValidator`, `DatabaseMigrationAndSeedConfig`, `Database-Upgrade-Runbook.md`) và **T14** (`IdempotentSwipeService`, `SwipeIdempotencyRepository`, `V3__create_swipe_idempotency_keys.sql`)
- **Base commit:** `main` @ `629d8fe`

---

## 1. Xác Nhận Upgrade (`V1 -> V2 -> V3`) & Phát Hiện Schema Drift Toàn Diện

### 1.1 Luồng nâng cấp Snapshot cũ bảo toàn 100% dữ liệu nghiệp vụ
Trên snapshot PostgreSQL thử riêng ([UpgradeSchemaAndRetentionBoundaryIT.java](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/src/test/java/com/example/heartlink/common/retention/UpgradeSchemaAndRetentionBoundaryIT.java)):
1. **Trước nâng cấp (Pre-Flyway Phase 1 Snapshot):** 6 bảng gốc (`users`, `refresh_tokens`, `swipes`, `matches`, `messages`, `notifications`) chứa ID không liên tục, dữ liệu tiếng Việt Unicode, token active/revoked/expired, match `ACTIVE` và `CANCELLED`, lịch sử chat nhiều tin nhắn, thông báo `MATCH_CREATED` và tên FK dạng hash do Hibernate Phase 1 sinh ra.
2. **Nâng cấp có bảo vệ (`HEARTLINK_GUARDED_BASELINE=true` một lần duy nhất):**
   - `SchemaDriftValidator.verifyPhase1BaselineContract` kiểm toán metadata chỉ đọc trên 6 bảng gốc trước khi ghi `flyway_schema_history` ở `version = 1`.
   - Flyway chạy tuần tự `V2__audit_and_add_pair_self_checks.sql` (`chk_swipes_no_self`, `chk_matches_canonical_pair`) và `V3__create_swipe_idempotency_keys.sql` (tạo bảng thứ 7 `swipe_idempotency_keys`).
3. **Đối chiếu sau nâng cấp:**
   - **Row count, danh sách ID theo thứ tự, mã băm SHA-256 toàn bộ nội dung từng dòng (`row_to_json`), 9 FK gốc và 4 index phụ gốc trên 6 bảng nghiệp vụ giữ nguyên 100%.**

### 1.2 Mở rộng `SchemaDriftValidator` bao phủ toàn bộ Schema sau `V3`
[SchemaDriftValidator.java](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/src/main/java/com/example/heartlink/common/db/SchemaDriftValidator.java) tách rõ hai hợp đồng kiểm định:
- **Pre-baseline (`verifyPhase1BaselineContract`):** Chỉ yêu cầu 6 bảng Phase 1 (`V1`), cho phép snapshot cũ chưa có `swipe_idempotency_keys` nâng cấp an toàn.
- **Post-migration (`verifyPostMigrationContract` — chạy ở mọi lần khởi động):** Yêu cầu `flyway_schema_history` đạt **`version >= 3`** (`0` bản ghi lỗi) và kiểm tra đầy đủ **7 bảng** (`users`, `refresh_tokens`, `swipes`, `matches`, `messages`, `notifications`, `swipe_idempotency_keys`), gồm:
  - `40` cột (`33` cột `V1` + `7` cột `V3`), kiểu dữ liệu, độ dài `VARCHAR`, cờ `NOT NULL`;
  - `7` Primary Keys (bao gồm khóa chính tổ hợp `swipe_idempotency_keys(user_id, route, idempotency_key)`);
  - `5` Unique Constraints, `10` Foreign Keys (thêm `swipe_idempotency_keys(user_id) -> users(id)`);
  - `5` Named Check Constraints (`swipes.chk_swipes_no_self`, `matches.chk_matches_canonical_pair`, `swipe_idempotency_keys.chk_swipe_idempotency_key_format`, `chk_swipe_idempotency_fingerprint`, `chk_swipe_idempotency_response`);
  - `5` Secondary Indexes (thêm `swipe_idempotency_keys.idx_swipe_idempotency_keys_expires_at`) và phát hiện mọi index trùng định nghĩa trên cả 7 bảng.

---

## 2. Chốt TTL, Cutoff & Batch Cho `refresh_tokens` Và `swipe_idempotency_keys`

Cấu hình tập trung tại [RetentionProperties.java](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/src/main/java/com/example/heartlink/common/retention/RetentionProperties.java) (`app.retention.*` trong [application.properties](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/src/main/resources/application.properties)):

| Tham số cấu hình | Biến môi trường | Mặc định | Ràng buộc hợp lệ | Ý nghĩa vận hành |
|---|---|---|---|---|
| `app.jwt.refresh-expires-in` | *(JwtProperties)* | `604800s` (**7 ngày**) | `> 0` | TTL gán cho `refresh_tokens.expires_at` khi đăng nhập / xoay vòng token |
| `app.retention.idempotency-key-ttl` | `HEARTLINK_IDEMPOTENCY_TTL` | `PT24H` (**24 giờ**) | `>= PT1M` | TTL gán cho `swipe_idempotency_keys.expires_at` trong `IdempotentSwipeService` |
| `app.retention.cleanup-safety-grace` | `HEARTLINK_RETENTION_SAFETY_GRACE` | `PT5M` (**5 phút**) | `>= PT0S` | Biên an toàn chống lệch đồng hồ / giao dịch sát biên: `expiredCutoff = now - cleanupSafetyGrace` |
| `app.retention.revoked-refresh-token-retention` | `HEARTLINK_REVOKED_REFRESH_RETENTION` | `PT24H` (**24 giờ**) | `>= cleanupSafetyGrace` | Thời gian giữ lại token đã logout/rotate (`revoked_at IS NOT NULL`) để phục vụ tra cứu sự cố ngắn hạn: `revokedCutoff = now - PT24H` |
| `app.retention.batch-size` | `HEARTLINK_RETENTION_BATCH_SIZE` | `500` | `1 .. 10.000` | Số dòng tối đa xóa trong **một giao dịch ngắn** (`PROPAGATION_REQUIRES_NEW`) |
| `app.retention.max-batches-per-run` | `HEARTLINK_RETENTION_MAX_BATCHES` | `10` | `1 .. 100` | Số lô tối đa mỗi chu kỳ mỗi bảng (`500 x 10 = 5.000` dòng/chu kỳ/bảng), dừng sớm ngay khi lô xóa `< batchSize` |
| `app.retention.batch-transaction-timeout` | `HEARTLINK_RETENTION_BATCH_TX_TIMEOUT` | `PT5S` (**5 giây**) | `PT0.2S .. PT60S` | Giới hạn thời gian mỗi lô (`TransactionTemplate` + `SET LOCAL lock_timeout / statement_timeout`) để không bao giờ giữ lock/tx vô hạn |
| `app.retention.cleanup-enabled` | `HEARTLINK_RETENTION_CLEANUP_ENABLED` | `true` (`false` ở profile `test`) | `true / false` | Bật/tắt lịch dọn nền tự động |
| `app.retention.cleanup-interval` | `HEARTLINK_RETENTION_CLEANUP_INTERVAL` | `PT15M` (**15 phút**) | `> PT0S` | Khoảng nghỉ `fixedDelay` giữa hai chu kỳ dọn (`initialDelay = PT2M`) |

### Quy tắc Cutoff nghiêm ngặt (`<`, không dùng `<=`) & `FOR UPDATE SKIP LOCKED`
Tại thời điểm đánh giá `T0 = clock.instant()`, đặt `expiredCutoff = T0 - cleanupSafetyGrace` và `revokedCutoff = T0 - revokedRefreshTokenRetention`:

1. **Tập được phép xóa trên `refresh_tokens`:**
   ```sql
   expires_at < :expiredCutoff
   OR (revoked_at IS NOT NULL AND revoked_at < :revokedCutoff)
   ```
   - Mọi **active token** (`revoked_at IS NULL AND expires_at > T0`), **near-expiry token** (`expires_at = T0 + 1s`), **exact-now token** (`expires_at = T0`), **token vừa hết hạn trong vùng đệm 5 phút** (`expiredCutoff <= expires_at <= T0`), và **token vừa bị thu hồi dưới 24 giờ** (`revoked_at >= revokedCutoff`) **đều KHÔNG nằm trong tập xóa**.
2. **Tập được phép xóa trên `swipe_idempotency_keys`:**
   ```sql
   expires_at < :expiredCutoff
   ```
   - Mọi **active key đã hoàn tất** (`expires_at > T0`, `response_status = 201`), **active key đang thực thi in-flight** (`expires_at > T0`, `response_status IS NULL`), **near-expiry key** (`expires_at = T0 + 1s`), **exact-boundary key** (`expires_at = T0` hoặc `expires_at = expiredCutoff`), và **expired key đang bị giao dịch đồng thời khóa để tái cấp (`FOR UPDATE SKIP LOCKED`)** **đều được bảo vệ tuyệt đối**.

---

## 3. Phân Định Rõ Dữ Liệu Được Phép Cleanup vs. Dữ Liệu Cấm Xóa (Bước 4)

| Bảng dữ liệu | Phân loại | Được phép Retention Cleanup? | Điều kiện xóa duy nhất (khi được phép) |
|---|---|---|---|
| `refresh_tokens` | Trạng thái phiên xác thực tạm thời | **ĐƯỢC PHÉP** (lô giới hạn `batchSize`) | `expires_at < now - 5m` **HOẶC** `(revoked_at IS NOT NULL AND revoked_at < now - 24h)` với `FOR UPDATE SKIP LOCKED` |
| `swipe_idempotency_keys` | Khóa chống gửi trùng HTTP tạm thời | **ĐƯỢC PHÉP** (lô giới hạn `batchSize`) | `expires_at < now - 5m` (quét theo `idx_swipe_idempotency_keys_expires_at`) với `FOR UPDATE SKIP LOCKED` |
| `users` | Hồ sơ & tài khoản người dùng | **CẤM TUYỆT ĐỐI** | Không bao giờ xóa tự động |
| `swipes` | Lịch sử quẹt (`LIKE` / `PASS`) dùng cho anti-join gợi ý | **CẤM TUYỆT ĐỐI** | Không bao giờ xóa (xóa sẽ làm xuất hiện lại hồ sơ đã quẹt) |
| `matches` | Quan hệ ghép đôi (`ACTIVE` & `CANCELLED`) | **CẤM TUYỆT ĐỐI** | Không bao giờ xóa |
| `messages` | Lịch sử tin nhắn chat | **CẤM TUYỆT ĐỐI** | Không bao giờ xóa |
| `notifications` | Hộp thư thông báo ghép đôi (`MATCH_CREATED`) | **CẤM TUYỆT ĐỐI** | Không bao giờ xóa |


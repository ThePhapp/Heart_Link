# T32 — Nghiệm thu Phase 2, rollback và chỉ mục bằng chứng

Phụ trách T32: **Pháp**. Nhánh `feat/t32-release-readiness` được tạo từ
`main` tại `6ebabc37c52c97eb59826b1bda98b36a3514977a`.
Phạm vi nghiệm thu: backend/database, một instance, môi trường demo/staging cô lập.

## 1. Điều kiện nghiệm thu

- [x] T32-A: công cụ diễn tập đổi candidate → image trước đó trên schema V3 tương thích.
- [x] T32-A: dump trước thay đổi, kiểm hash, restore vào DB mới và so sánh dữ liệu/schema/sequence.
- [x] T32-A: đăng nhập, đọc match/tin cũ, ghi tin mới và đọc delta sau khôi phục.
- [x] T32-A: snapshot có dữ liệu cả 7 bảng, replay key trước backup, refresh bị revoke trả 401 và token active được rotate sau restore.
- [x] T32-B: CI kiểm tra cùng image ID/revision giữa T31 và T32, test XML không skip/lỗi.
- [x] T32-B: chỉ mục bằng chứng, release notes, trình tự demo và quyết định phạm vi release.
- [x] Kết quả chạy CI của candidate cuối: staging, rollback, restore và evidence gate đều đạt.

`done` trong danh mục dưới nghĩa là có triển khai và bằng chứng phù hợp phạm vi từng task.
Không có nghĩa mọi workload đều nhanh hơn, đã chạy production hoặc đã đo mọi mức tải.

## 2. Rà soát T01–T31

Các task đã hoàn thành được giữ nguyên; lần này bổ sung phần vận hành, CI và tài liệu còn thiếu.
Không suy ra tên người thực hiện từ Git author khi kế hoạch gốc không còn trong checkout.

| Task | Trạng thái | Kết quả / bằng chứng trong repository |
|---|---|---|
| T01 | [x] Done | Runner và quy trình baseline trong [benchmark README](../benchmark/README.md); merge `ed34f83` |
| T02 | [x] Done | Baseline evidence; merge `a653ba9`; provenance Phase 1 tại [T25](T25-Paired-Final-Benchmark.md) |
| T03 | [x] Done | Flyway V1, schema audit; `src/main/resources/db/migration/`; merge `37027f3` |
| T04 | [x] Done | Upgrade guard, V2, seed guard, drift; [runbook](Database-Upgrade-Runbook.md), commit `c8d0d77` |
| T05 | [x] Done | BCrypt UTF-8 boundary, error mapping; `AuthUnicodeAndIntegrityIT`; merge `016c340` |
| T06 | [x] Done | JWT cấu hình bắt buộc, OpenAPI; [report](T06-Secure-Config-OpenAPI-Report.md) |
| T07 | [x] Done | Test DB cô lập, integration test fail khi DB thiếu; [testing](testing.md), merge `692e38b` |
| T08 | [x] Done | CI, request ID, Actuator/metrics; `ObservabilityIT`, merge `ddfb571` |
| T09 | [x] Done | Pair advisory lock và timeout; [ADR](T09-Swipe-Pair-Lock-ADR.md) |
| T10 | [x] Done | Concurrent reciprocal swipe, rollback và invariant; [report](T10-Swipe-Concurrency-Test-Report.md) |
| T11 | [x] Done | Projection recommendation và plan; [contract](T11-Recommendation-Projection-and-Cursor-Contract.md) |
| T12 | [x] Done | Cursor resume, boundary và validation; `RecommendationCursorAndResumeIT` |
| T13 | [x] Done | V3 idempotency reservation; `SwipeIdempotencyIT`, merge `903904d` |
| T14 | [x] Done | Replay snapshot và conflict; `SwipeIdempotentReplayIT`, merge `97e0b37` |
| T15 | [x] Done | User/route rate limiting, proxy trust; [operations](T15-Rate-Limit-Operations.md) |
| T16 | [x] Done | Admission trước transaction, permit và timeout; [runbook](T16-Swipe-Admission-Runbook.md) |
| T17 | [x] Done | 3 lượt stress invariant, fault rollback/retry; mục T17 trong [T18](T18-Mixed-Chat-Capacity-Report.md) |
| T18 | [x] Done | Mixed chat/profile/swipe, cap 8/4; [report](T18-Mixed-Chat-Capacity-Report.md) |
| T19 | [x] Done | Recommendation dense/sparse plan matrix; [report](T19-Recommendation-Query-Plan-Matrix.md) |
| T20 | [x] Done | Match/read plan audit; [report](T20-Read-Query-Tuning-and-Match-Plan-Audit.md) |
| T21 | [x] Done | Chat delta cursor và contract; [chat](chat.md), merge `af00d45` |
| T22 | [x] Done | MessageCreated sau commit, REST recovery; `MessageCreatedStreamIT`, merge `72e0edd` |
| T23 | [x] Done | Bounded dispatcher, per-user cap và queue; [report](T23-Notification-Stream.md) |
| T24 | [x] Done | Slow reader, reconnect, heartbeat, lifecycle cleanup; [report](T24-SSE-Lifecycle-Report.md) |
| T25-A/B | [x] Done | 944.810 raw request, 54 nhóm, 65 hash, query-plan audit; [T25](T25-Paired-Final-Benchmark.md), [T25-B](T25B-Query-Plan-Audit-and-Evidence-Index.md) |
| T26 | [x] Done | Đối soát raw và diễn giải gate, ghi cả regression; [report](T26-Performance-Gates.md) |
| T27 | [x] Done | Upgrade V3 và retention boundary; [report](T27-Upgrade-Schema-and-Retention-Boundary.md) |
| T28 | [x] Done | Batch timeout/single flight/retry, backup/restore rehearsal; [runbook](T28-Batch-Cleanup-and-Backup-Restore-Runbook.md) |
| T29 | [x] Done | HTTP auth/profile, Unicode, register/refresh race; `AuthUnicodeAndIntegrityIT`, merge `b54b3ab` |
| T30-A/B | [x] Done | HTTP match/chat, outsider/unmatch, SSE recovery; `MatchChatHttpFlowIT`, `MessageCreatedStreamIT` |
| T31 | [x] Done | Non-root image, file secrets, readiness/drift smoke; [testing](testing.md); CI đầy đủ đạt tại mục 3 |

Đường dẫn các class kiểm thử đều dưới `src/test/java/com/example/heartlink/`.

## 3. Bằng chứng cuối và nguồn gốc

T32 dùng `scripts/release_rehearsal.py` và `scripts/release_evidence.py`.
Workflow [heartlink-staging.yml](../../.github/workflows/heartlink-staging.yml) chạy:

1. 11 Python tests vận hành, 5 Python tests kiểm toán benchmark, kiểm manifest T25 và summary T26.
2. Java unit + integration tests trên PostgreSQL 16; XML gate cấm skip/failure/error.
3. Build image rollback từ commit main đã ghim và candidate từ source revision của workflow.
4. T31 smoke: missing secret, HTTP nghiệp vụ, readiness DB outage/recovery, schema drift.
5. T32: seed bằng image cũ, quiesce writer, dump, candidate, image rollback, restore DB riêng, HTTP recovery.
6. Đối chiếu candidate image ID/revision T31/T32; tổng test tối thiểu 78 unit + 71 integration.
7. Lưu `heartlink-staging-<sha>`, `heartlink-release-<sha>`, `heartlink-test-reports`,
   `heartlink-image-<sha>` và archive SHA-256.

[CI cuối #49132491378](https://github.com/ThePhapp/Heart_Link/actions/runs/49132491378): **SUCCESS**.
Candidate `e64a4a599984eb761ba5edf521f22d9a67e141eb`, image ID
`sha256:76a254324828c6862b439bc915ba6d93400cd597cb1dc27d44cb09c6b99e5a9c`.
Rollback source `6ebabc37c52c97eb59826b1bda98b36a3514977a`.
78 Java unit + 71 integration; 11 Python operational + 5 benchmark-audit tests đạt,
không failure/error/skip. T31 readiness `200 → 503 → 200`, drift/missing-secret bị chặn.
T32 có dữ liệu cả 7 bảng, 10 FK không orphan và 7 nhóm parity khớp;
đăng nhập, chat cũ/ghi mới/delta, replay key cũ, revoked refresh 401 và active refresh 200 đạt.

Bản sao báo cáo gốc đã lưu trong repository:
[T31 smoke](evidence/t32/t31-staging/smoke.json),
[T32 recovery](evidence/t32/t32-release/release.json),
[evidence index và hash XML](evidence/t32/t32-release/evidence-index.json).
XML test reports, command journal, build log và image archive nằm trong artifacts của CI run trên.
Hash trong index được tính trên file gốc LF; JSON trong repo được ghim LF.
Các commit bổ sung hồ sơ sau candidate chỉ cập nhật tài liệu/bằng chứng;
image được nghiệm thu là image theo SHA ở trên, không tự đổi sang nhãn HEAD mới.
T32 không thay đổi source Java hay migration so với main ban đầu, nên hai image có thể dùng cùng binary nghiệp vụ;
diễn tập chứng minh chuyển image thực tế theo content ID và phục hồi DB, không phải nâng cấp schema mới.

T28 được chạy lại local với JAR từ `mvnw verify` ngày 13/12/2026:
`2026-12-13T16:10:02.368466Z` → `16:11:15.740903Z`, **PASSED**.
7 bảng có row count lần lượt `users=4`, `refresh_tokens=4`, `swipes=4`, `matches=2`,
`messages=2`, `notifications=4`, `swipe_idempotency_keys=1`; 10 FK không orphan,
digest/ID/Flyway V1–V3 khớp, sequence healthy và 5 nhóm HTTP smoke đạt.
Dump 23.072 bytes, 57 TOC entries, SHA-256
`660f6fd64db14baedab5b7cf932a551ceb9e833aaa4e9c0a664a3d6aab05011a`.
Report/log được giữ dưới `target/t32-t28-recheck/` ở máy thực hiện; CI T32 bên dưới là bằng chứng portable.
Các số T25 vẫn đo code `72e0edd`; không gán kết quả đó cho candidate T32.
Không commit dump chứa dữ liệu/token. CI chỉ upload báo cáo đã loại credentials và metadata;
dump rehearsal nằm trên runner tạm thời. DB/container/volume riêng được dọn cả khi thất bại.

## 4. Release notes và quyết định

**Quyết định: GO cho nghiệm thu/demo Phase 2; CI staging và recovery đã đạt.**
Không phát hành production trong task này. Chưa có phép đo capacity production hoặc vận hành nhiều instance.
Không có P0/P1 đang được xác nhận là chưa sửa trong các kiểm thử hiện có; đây không phải chứng minh hệ thống không thể có lỗi.

Cải tiến chính: giảm tranh chấp user khi swipe bằng pair lock; replay an toàn bằng idempotency;
giới hạn quota và admission; recommendation projection/cursor; chat hint sau commit và REST catch-up;
SSE có giới hạn bộ nhớ/kết nối; migration/drift/retention và đường khôi phục dữ liệu.

| Hạn chế được giữ công khai | Phân loại / quyết định |
|---|---|
| Swipe uniform RPS giảm 33,7%; p95 tăng 33,1% ở T25 | P2 về hiệu năng ở scope demo. Nguyên nhân chưa được cô lập; không tuyên bố đã sửa. Nếu sản phẩm yêu cầu uniform không regression thì HOLD release đó. |
| Pair lock có `SHOW`, set timeout, acquire, restore timeout | Có 4 JDBC round trip trong code, là ứng viên profiling; chưa chứng minh gây toàn bộ regression. Không gỡ lock/timeout để đổi lấy benchmark đẹp. |
| T25 limiter tắt, 20 SSE, chỉ khoảng 6 giây idle, local PG17 | Không suy ra quota/capacity production; dùng T15/T18/T24 cho bằng chứng chức năng tương ứng. |
| Rollback main→candidate cùng schema V3 | Chứng minh tương thích V3. Không chứng minh image Phase 1 chạy được trên V3. DB schema khác phải restore snapshot tương ứng image. |
| SSE trong bộ nhớ, một instance | Redis/multi-instance không thuộc phạm vi 4 tuần; REST cursor là đường phục hồi. |
| Snapshot trước triển khai | Mọi ghi sau snapshot có thể mất khi restore; rehearsal chứng minh quay về snapshot, không chứng minh RPO=0 hoặc PITR. |

T32 hoàn thành phần nghiệm thu/vận hành; các giới hạn đo lường ở trên là điều kiện sử dụng kết quả,
không được tick thành đã tối ưu. Nếu mở dự án tiếp: profile uniform trên máy rỗi, đo A/B xen kẽ,
đo SQL round trips/CPU/DB waits trước khi chọn thay đổi rồi chạy lại correctness/hot/mixed.

## 5. Tái lập và rollback

Chạy từ repo root, dùng GitHub CLI (workflow dùng runner và DB tạm, không tác động production):

```powershell
gh workflow run heartlink-staging.yml --repo ThePhapp/Heart_Link --ref feat/t32-release-readiness -f rollback_ref=6ebabc37c52c97eb59826b1bda98b36a3514977a
gh run list --repo ThePhapp/Heart_Link --workflow heartlink-staging.yml --limit 5
```

Để chạy local từ `heartlink/`, build candidate và image rollback từ **hai checkout đúng commit**.
Không gắn nhãn source cũ lên source mới. Thay `<candidate-sha>` và `<rollback-sha>` bằng full SHA:

```powershell
python -B scripts/staging_smoke.py --image heartlink:<candidate-sha> --output target/t31-staging
python -B scripts/release_rehearsal.py --candidate heartlink:<candidate-sha> --rollback heartlink:<rollback-sha> --output target/t32-release
python -B scripts/release_evidence.py --staging target/t31-staging/smoke.json --recovery target/t32-release/release.json --reports target --output target/t32-release/evidence-index.json
```

Vận hành thật: ngừng nhận ghi, giữ nguyên DB sự cố, xác minh archive/image ID và schema.
Nếu chỉ đổi image và schema còn tương thích, chạy image đã xác minh, chờ readiness rồi HTTP smoke.
Nếu cần quay lại dữ liệu/schema, theo [T28](T28-Batch-Cleanup-and-Backup-Restore-Runbook.md):
kiểm checksum, restore sang DB mới, xác minh FK/digest/sequence/Flyway, trỏ image tương thích vào DB khôi phục.
Chỉ mở traffic sau khi đăng nhập, đọc dữ liệu cũ, ghi mới và delta đều đạt.
Archive image export không thay thế backup DB; đổi image không hoàn tác migration.

Lấy image đã kiểm chứng từ đúng CI run (thay `<run-id>` bằng ID ở mục 3):

```powershell
gh run download <run-id> --repo ThePhapp/Heart_Link --pattern "heartlink-image-*" --dir target/downloaded-release
```

Trước khi load, dùng `Get-FileHash -Algorithm SHA256` đối chiếu archive với file `.sha256` đi kèm.
Giải nén `.tar.gz` bằng công cụ gzip/tar rồi `docker load --input heartlink-image.tar`.
Trên Linux có thể dùng `sha256sum -c heartlink-image.tar.gz.sha256` và
`gzip -dc heartlink-image.tar.gz | docker load` trong thư mục artifact.
Sau load, `docker image inspect heartlink:<candidate-sha>` phải có `Id` khớp `image_id`
và label `org.opencontainers.image.revision` khớp revision trong `smoke.json`.
Giữ image archive và backup DB trong kho nội bộ có chính sách lưu trữ phù hợp;
GitHub Actions artifact có thời hạn lưu và không phải kho backup lâu dài.

## 6. Kịch bản demo bàn giao

1. Mở CI và chỉ rõ revision/image ID; trình bày bảng T01–T32.
2. Register/login hai user; recommendations; reciprocal like tạo một match và hai thông báo.
3. Gửi lại cùng idempotency key, chứng minh replay không tạo bản ghi trùng.
4. Dùng client SSE để nhận sự kiện `message.created` sau khi gửi tin nhắn. Gọi REST với cursor `after` để lấy nội dung và các tin nhắn đã bỏ lỡ khi kết nối lại.
5. Unmatch, chứng minh chat bị chặn; outsider không đọc được nội dung.
6. Mở T26: hot ~3,31×, cold p95 giảm 21,2%, nêu uniform regression và giới hạn phép đo.
7. Mở `release.json`: image rollback, 7 bảng parity, 10 FK không orphan, sequence và HTTP recovery.
8. Bàn giao runbook, artifacts và image archive; production rollout là quyết định riêng của nhóm.

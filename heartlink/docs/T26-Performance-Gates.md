# T26 — Báo cáo hiệu năng và nghiệm thu Phase 2

Đối chiếu các ngưỡng tại mục 3.3 của kế hoạch Phase 2 với hai bản đo T25-A và kiểm toán T25-B. Trên tải local của T25, hot swipe, recommendation cold/resume, p95 đọc chat hỗn hợp và hai chỉ tiêu idle push đều đạt ngưỡng. Swipe uniform giảm 33,7% thông lượng thành công. Restore đã được thực hiện tại T28; staging, rollback và quyết định nghiệm thu cuối được cập nhật tại [T32](T32-Release-Readiness.md).

## Phép đo

T25 ghim Phase 1 tại `6703b4fe7c33d319a0eb9154033e9719d3e48974` và Phase 2 tại `72e0eddf2dff25fb04bb4fa8c469a5214f6a995e`. Mỗi phiên bản có 3 lượt trên cùng máy Windows 11 (16 CPU logic), Java 21.0.8, PostgreSQL 17.4, heap 128–512 MiB, Hikari 10, dataset 200.000 users và seed 20261210. Mỗi case tải có 5 giây warm-up và khoảng 30 giây đo. Limiter tắt cả hai phía, Phase 2 giữ admission cap 8. Các client phát request theo vòng kín, với cùng quy tắc chọn dữ liệu theo worker. Hai phiên bản chạy lần lượt. Phase 2 được chạy lại sau khi một cửa sổ đo bị gián đoạn. Chi tiết máy, hash JAR, provenance và các lượt bị loại nằm trong [T25-A](T25-Paired-Final-Benchmark.md) và [T25-B](T25B-Query-Plan-Audit-and-Evidence-Index.md).

Mỗi ô là trung vị 3 lượt. Khoảng `[min–max]` lấy giá trị thấp và cao nhất giữa 3 lượt. p50 và p95 tính trên latency của mọi phản hồi đã ghi trong mỗi lượt, kể cả lỗi. p95 dùng nearest-rank. RPS thành công chỉ đếm HTTP 2xx. CPU là CPU-seconds của JVM ứng dụng chia cho thời gian đo, tính theo số core trung bình trong cửa sổ. Hai dòng mixed dùng chung một số CPU cấp workload.

| Workload | RPS thành công Phase 1 → Phase 2 | p50 HTTP (ms) Phase 1 → Phase 2 | p95 HTTP (ms) Phase 1 → Phase 2 | CPU app (core) Phase 1 → Phase 2 |
|---|---:|---:|---:|---:|
| Recommendation cold H=20.000 | 308,74 [304,55–310,57] → 374,56 [276,63–410,10] | 8,27 → 7,53 | 30,97 [28,21–31,04] → 24,40 [24,19–28,44] | 0,22 → 0,53 |
| Recommendation resume H=20.000 | — → 793,94 [709,70–888,98] | — → 3,58 | — → 17,69 [13,11–17,88] | — → 0,84 |
| Swipe uniform | 1.630,34 [1.529,00–1.756,97] → 1.081,62 [1.067,47–1.213,60] | 4,22 → 6,97 | 7,88 [7,34–8,24] → 10,49 [10,08–13,12] | 2,02 → 2,21 |
| Swipe hot | 423,73 [344,87–472,20] → 1.404,43 [1.299,72–1.430,34] | 19,07 → 5,26 | 34,12 [33,32–36,53] → 8,25 [8,05–8,74] | 0,56 → 2,42 |
| Chat read-only | 632,63 [530,98–749,83] → 865,72 [842,12–886,76] | 2,93 → 3,00 | 23,08 [19,58–26,44] → 17,58 [16,66–17,75] | 0,66 → 0,91 |
| Mixed, chat read | 770,29 [668,35–817,93] → 937,17 [911,00–1.127,95] | 2,92 → 3,70 | 19,64 [18,79–21,04] → 6,82 [5,53–7,20] | 1,42 → 2,14 |
| Mixed, swipe | 449,96 [371,86–548,56] → 551,04 [539,45–638,83] | 5,61 → 6,77 | 26,79 [25,57–26,79] → 10,09 [8,91–10,86] | 1,42 → 2,14 |

[Summary JSON](../benchmark/results/t26/summary.json) chứa min/median/max cho p50, p95, CPU, offered RPS và successful RPS, cùng số lần xuất hiện của từng mã HTTP. Phase 1 chỉ hỗ trợ cold. T25 đo CPU trong các case tải có bộ đếm tài nguyên, nên CPU của correctness và idle chat để trống.

| Response class, tổng 3 lượt mỗi phiên bản | Phase 1 | Phase 2 |
|---|---:|---:|
| HTTP 200 | 153.115 | 270.832 |
| HTTP 201 | 231.924 | 282.938 |
| HTTP 409 duplicate | 3.000 | 3.000 |
| HTTP 429 quota | 0 | 0 |
| HTTP 503 unavailable | 0 | 0 |
| Lỗi transport (`status=0`) | 1 | 0 |
| Các mã khác | 0 | 0 |

Offered RPS của T25 là số lần client thử gửi trong cửa sổ chia cho thời gian của cửa sổ. Ở mixed, offered và successful RPS trùng nhau vì mọi chat read trả 200 và mọi swipe trả 201. Raw chỉ có phản hồi HTTP, nên admitted RPS để trống. T18 đo riêng tại cap 8 với tải phát theo lịch. Trong ba lượt, offered là 120 swipe/s, admitted và successful đều 64,80–65,61 swipe/s, 123–127 lượt bị từ chối có kiểm soát, Hikari pending cao nhất bằng 0. T18 chia admitted/successful cho thời gian đến phản hồi cuối, dùng PostgreSQL khác và thêm độ trễ ghi có chủ đích. [Dữ liệu T18](../benchmark/plans/t18_capacity_summary.json)

## Trạng thái theo ngưỡng

| Hạng mục | Trạng thái | Kết quả và bằng chứng |
|---|---|---|
| Correctness, swipe/match/notification | **Đạt** trong các lượt đã kiểm chứng | T25 mỗi lượt có 1.000 cặp like hai chiều và duplicate, 2.000 HTTP 201, 1.000 HTTP 409, 1.000 match, 2.000 notification và 0 match sai số notification. T17/T18 bổ sung ba lượt có cặp chung user, kiểm tra missing/duplicate/orphan đều bằng 0 và fault rollback/retry. [T25 invariants](../benchmark/results/t25-final/) · [T17/T18 stress](../benchmark/plans/t18_capacity_summary.json) |
| Correctness sau unmatch | **Đạt** theo HTTP acceptance | T30-A xác nhận ghi và đọc chat bị từ chối sau khi unmatch hoàn tất. [MatchChatHttpFlowIT](../src/test/java/com/example/heartlink/chat/MatchChatHttpFlowIT.java) |
| Recommendation, tính đúng và cold | **Đạt** | Runner kiểm tra self, hồ sơ đã swipe và thứ tự trang tiếp theo trên tập ổn định. Cold p95 giảm 21,2% (30,97 → 24,40 ms), qua ngưỡng cho phép tăng tối đa 10%. Cold vẫn duyệt 20.021 dòng ở nhánh `users_pkey`. Chênh lệch heap fetch chịu ảnh hưởng thời điểm autovacuum. [Runner](../benchmark/paired_final_benchmark.py) · [Query plans](../benchmark/results/t25-final/) |
| Recommendation, resume H=20.000 so với quét lại cũ | **Đạt** theo đối chứng trong plan | Phase 2 tiếp tục bằng cursor ở 17,69 ms p95, giảm 42,9% so với Phase 1 quét lại cold ở 30,97 ms, vượt ngưỡng 30%. Phase 1 chưa có endpoint resume tương đương. [HTTP raw](../benchmark/results/t25-final/raw_requests.json.gz) · [T25-B](T25B-Query-Plan-Audit-and-Evidence-Index.md) |
| Hot swipe, p95 và throughput | **Đạt** | p95 giảm 75,8% và RPS thành công tăng 231,4%, vượt cả hai ngưỡng (giảm ≥20% hoặc tăng ≥10%). Cùng dataset, trace theo worker, concurrency và pool. Kiểm tra invariant đến từ case reciprocal/duplicate riêng và T17/T18. T25 hot chỉ gửi like một chiều vào một target. [HTTP raw](../benchmark/results/t25-final/raw_requests.json.gz) · [T25 invariants](../benchmark/results/t25-final/) |
| Mixed load, tiến triển và p95 ≤2× read-only | **Đạt** tại tải thử | Phase 2 từng cặp p95 read-only → mixed là 16,66 → 5,53, 17,75 → 7,20 và 17,58 → 6,82 ms (0,332×–0,406×). T18 xác nhận reject có mã, Hikari pending 0, permit hồi phục và các lượt đọc đều hoàn tất. **Không đo được** admitted RPS trong T25 và hành vi quota trên cấu hình đã bật limiter. [HTTP raw](../benchmark/results/t25-final/raw_requests.json.gz) · [T18 capacity](../benchmark/plans/t18_capacity_summary.json) |
| Chat push, idle REST giảm ≥80% và p95 hint ≤1s | **Đạt** ở 20 kết nối local | Mỗi lượt từ 80 lượt polling REST xuống 0 (giảm 100%), có 20 SSE handshake. Cả 3 lượt nhận đủ 10/10 hint. p95 Phase 2 là 79,74 / 33,07 / 31,14 ms tính từ trước POST tới hint. Phase 1 quan sát nội dung qua poll ở 2.041,57 / 2.008,82 / 2.023,64 ms. [Chat raw](../benchmark/results/t25-final/) · [HTTP raw](../benchmark/results/t25-final/raw_requests.json.gz) |
| Chat push, commit/rollback, recipient, phục hồi và tài nguyên | **Đạt** cho các kịch bản chức năng. **Không đo được** CPU, queue/drop ở cửa sổ idle T25 | T22/T30-B kiểm thử rollback, recipient và REST reconnect/dedup. T24 kiểm chặn queue overflow và gauge về 0 ở fixture. Cửa sổ T25 kéo dài khoảng 6 giây và chỉ có một recipient nhận tin. [T24](T24-SSE-Lifecycle-Report.md) · [MessageCreatedStreamIT](../src/test/java/com/example/heartlink/chat/MessageCreatedStreamIT.java) |
| Release, migration và tests | **Đạt** ở phạm vi bằng chứng đã có | T25 Maven 73 unit + 61 integration pass, trên bản benchmark. T27 kiểm snapshot cũ nâng lên V3 và giữ dữ liệu. Fresh schema có trong các integration test và staging smoke T31. Log local T31 của image theo commit `dafa717` qua smoke với secret tạo riêng, gồm kiểm tra fail khi thiếu JWT secret. [Maven log T25](../benchmark/results/t25-final/verify.log.gz) · [T27](T27-Upgrade-Schema-and-Retention-Boundary.md) · [T31 workflow](../../.github/workflows/heartlink-staging.yml) |
| Release, khôi phục dữ liệu và quyết định cuối | Theo hồ sơ nghiệm thu T32 | T28 có rehearsal restore và HTTP smoke. T32 bổ sung đổi image, restore snapshot sang DB riêng, kiểm tra nội dung/sequence/FK và CI evidence index. [T28](T28-Batch-Cleanup-and-Backup-Restore-Runbook.md) · [T32](T32-Release-Readiness.md). Manifest T26 vẫn chỉ chứng minh phép đo T25, không chứng minh image release mới. |

## Kết quả âm và rủi ro còn lại

- Swipe uniform chậm hơn ở cả ba lượt theo dải p95 và RPS. Trung vị p95 tăng 33,1% và RPS thành công giảm 33,7%, trong khi CPU app tăng từ 2,02 lên 2,21 core. T25 chưa cô lập nguyên nhân hay xác định kết quả với tỷ trọng traffic uniform/hot thực tế.
- Mixed cải thiện p95 nhưng p50 tăng ở cả chat read (2,92 → 3,70 ms) lẫn swipe (5,61 → 6,77 ms). CPU app của mixed tăng từ 1,42 lên 2,14 core. Cold vẫn có một lượt Phase 2 ở 276,63 RPS, thấp hơn khoảng Phase 1.
- Phase 1 có một lỗi transport ở uniform. Limiter tắt, local loopback dùng chung host với DB/client, không có WAN và không tính chi phí đăng nhập. CPU chỉ đo JVM app. Các kết quả không xác lập capacity production hoặc so trực tiếp với baseline Kaggle.
- Idle chỉ đo polling và hint. REST fetch sau hint, reconnect ở tải cao, CPU DB/app và số lần queue/drop trong cửa sổ idle đều còn thiếu. T25-B ghi thêm khoảng trống về lịch sử recommendation thưa, HTTP match pagination và query plan chat. [T25-B](T25B-Query-Plan-Audit-and-Evidence-Index.md)

## Tái lập và đối soát từ raw

Chạy từ thư mục `heartlink/` với Python 3.10 trở lên. Hai lệnh đầu đọc gói đã commit và đối chiếu hash, query plan, số đếm, p95 và RPS. Muốn tạo lại summary, dùng `--output` cùng đường dẫn đầu ra. Cách dựng lại hai JAR, khởi tạo DB đo riêng và chạy benchmark gốc nằm trong [benchmark README](../benchmark/README.md).

```powershell
python -B benchmark/audit_t25b_query_plans_and_evidence.py
python -B benchmark/summarize_t26.py --check benchmark/results/t26/summary.json
python -B -m unittest discover -s benchmark -p "test_audit_t25b.py" -v
```

T26 tính lại 944.810 bản ghi và so khớp 54 nhóm `version/run/case/kind`. Ví dụ `phase1/1/uniform/swipe` có 45.877 request trong 30,003971 giây, gồm 45.876 HTTP 201 và một lỗi transport. Offered = 1.529,0309 RPS. Successful = 1.528,9976 RPS. p95 lấy mẫu thứ 43.584 sau khi sắp latency, bằng 7,8811 ms. [Summary và ví dụ raw](../benchmark/results/t26/summary.json)

Các file đầu vào và lệnh truy xuất cho từng gate nằm trong [manifest T26](../benchmark/results/t26/evidence_manifest.json). Các lệnh Maven tương ứng cần PostgreSQL test theo [testing.md](testing.md).

# T25-B — Kiểm Tra Query-Plan Artifact & Đóng Gói Benchmark Evidence Index

- **Phụ trách:** Khang (**T25-B** — Kiểm tra query-plan artifact và đóng gói benchmark evidence)
- **Phụ thuộc đầu vào:** **T25-A** (`benchmark/results/t25-final/`, merge tại `c65bd14` trên `main`)
- **Đầu ra cho T26:**
  - Trình kiểm toán độc lập không phụ thuộc thư viện ngoài: [audit_t25b_query_plans_and_evidence.py](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/audit_t25b_query_plans_and_evidence.py) & bộ test âm tính/dương tính [test_audit_t25b.py](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/test_audit_t25b.py)
  - Chỉ mục bằng chứng máy đọc được: [evidence_index.json](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/results/t25-final/evidence_index.json) (đã khóa SHA-256 LF trong [evidence_manifest.json](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/results/t25-final/evidence_manifest.json) mà giữ nguyên 100% mã băm của 65 file gốc T25-A)

---

## 1. Đối Chiếu Truy Ngược Manifest: Commit, Seed, Config & Dataset

Kiểm tra chéo giữa [env.json](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/results/t25-final/env.json), [baseline_provenance.json](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/results/t25-final/baseline_provenance.json), [verification.json](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/results/t25-final/verification.json) và lịch sử Git của repository:

| Thuộc tính truy vết | Giá trị ghi nhận trong Manifest | Kết quả xác minh thực tế |
|---|---|---|
| **Baseline Commit (`phase1`)** | `6703b4fe7c33d319a0eb9154033e9719d3e48974` | **Hợp lệ** (`git cat-file -t` = `commit`, 2026-10-30, JAR SHA-256 `a5867c62...` trùng khớp giữa `env.json` và `baseline_provenance.json`) |
| **Phase 2 Commit (`phase2`)** | `72e0eddf2dff25fb04bb4fa8c469a5214f6a995e` | **Hợp lệ** (`git cat-file -t` = `commit`, 2026-12-10, Merge PR #26 T22; chứa đầy đủ tổ tiên T03, T04, T09, T11, T12, T13, T14, T16, T18, T19, **T20 `39dbfcd`**, T21, T22, T23, T24; JAR SHA-256 `d324a731...`) |
| **Runner SHA-256 (`paired_final_benchmark.py`)** | `env.json`: `3a92fa6d...`<br>`baseline_provenance.json`: `5f63b4a2...` | **Truy vết khớp 100% tới Git blob LF:** `5f63b4a2...` = commit `8030ac2e` (chạy `phase1`), `3a92fa6d...` = commit `182d78bd` (thêm chốt chặn từ chối cửa sổ bị pause + `--reuse-phase1` để chạy lại `phase2`) |
| **Seed & Dataset** | `seed = 20261210`, `dataset_users = 200,000`, `correctness_pairs_per_run = 1,000` | **Đồng nhất 100%** giữa `phase1` và `phase2`; mỗi phiên bản khởi tạo DB riêng `heartlink_t25_<hex>` và `DROP` khi kết thúc |
| **Runtime & Ablation Config** | Java `21.0.8` (`-Xms128m -Xmx512m`), Hikari `10`, PG `17.4` (`shared_buffers=128MB`, `max_connections=300`, `synchronous_commit=on`), `repeats=3`, `warmup=5s`, `duration=30s`, `rate_limit=disabled`, `swipe-admission=8` | **Đồng nhất 100%** giữa `env.json` và `baseline_provenance.json`; gắn đúng nhãn `evidence_level = "paired_local"` |
| **Cổng kiểm thử trước khi đo** | `mvn -B verify`: `73` unit + `61` ITs, `0` lỗi | **Khớp 100%** với `verify.log.gz` (`BUILD SUCCESS`, tách riêng trước khi chạy benchmark) |
| **Kiểm tra kỷ luật Index** | Chỉ gồm `V1`, `V2`, `V3` trong `src/main/resources/db/migration/` | **ĐẠT GATE:** **Không có bất kỳ index mới chưa chứng minh nào** được thêm lên `users`, `swipes`, `matches`, `messages`, hay `notifications` |

---

## 2. Kiểm Tra Độ Đầy Đủ Của Raw Artifact & Các Lượt Chạy (Bước 1)

- **Toàn vẹn SHA-256:** `65/65` file gốc của T25-A trong `benchmark/results/t25-final/` khớp 100% mã băm SHA-256 LF trong `evidence_manifest.json` (`0` file thiếu, `0` file lệch hash).
- **Đối soát Raw $\leftrightarrow$ Summary:** Giải nén [raw_requests.json.gz](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/results/t25-final/raw_requests.json.gz) thu được **`944.810` bản ghi HTTP raw**, đối soát khớp tuyệt đối với **`54/54` dòng tổng hợp** trong `summary.json`, `summary.csv`, `status_counts.csv` và `comparison.json` (số lượng request, phân phối mã trạng thái, `successful_rps`, và phân vị `p95_ms = latency[ceil(0.95*N)-1]`, trung vị 3 lượt không gộp chung).
- **Độ phủ Case × Lượt chạy (`3` runs × `2` versions):**
  - `phase1` (Runs `1, 2, 3`): đủ `7/7` kịch bản mỗi lượt (`correctness`, `recommendation_cold_h20000`, `uniform`, `hot`, `read_only`, `mixed`, `idle_chat`) $\rightarrow$ `9` dòng `(case, kind)`/lượt × `3` = `27` dòng summary.
  - `phase2` (Runs `1, 2, 3`): đủ `8/8` kịch bản mỗi lượt (thêm `recommendation_resume_h20000`; ở `idle_chat` dùng `20` luồng SSE nên phát sinh `0` request `poll` và `10` request `send`) $\rightarrow$ `9` dòng `(case, kind)`/lượt × `3` = `27` dòng summary.
  - Đủ **`33/33` file `*-resources.json`** cho toàn bộ các cửa sổ đo 30 giây (`30.0006s <= seconds <= 30.0314s`, không có cửa sổ nào bị treo/gián đoạn), **`6/6` file `*-invariants.json`** (`2000|1000|2000|0`), **`6/6` file `*-chat.json`** (`10/10` tin nhắn, `0` lỗi), và **`9/9` file `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)`**.

---

## 3. Đối Chiếu Query-Plan Recommendation Với T19/T20 & Quy Tắc Tách Biệt Cold / Resume (Bước 2 & 3)

### 3.1 Bảng tổng hợp 9 file `EXPLAIN (ANALYZE, BUFFERS)` trong `t25-final` (`H = 20.000` liên tục, `LIMIT 21`, 200.000 users, PG 17.4)

| Nhóm & File Plan | Chế độ API | Cây thực thi & Index sử dụng | `Plan Width` | Outer `users_pkey` (Rows / Hit Blk) | Inner `uq_swipe_pair` (Rows / Hit Blk / Heap Fetches) | Tổng Blocks | SQL Exec (`ms`) | HTTP Median RPS / `p95` |
|---|---|---|---:|---:|---:|---:|---:|---:|
| `phase1-{1,2,3}-cold-plan.json` | **COLD** (`cursor = null`) | `Limit -> Merge Anti Join (u.id = s.target_id)` trên `users_pkey` + `uq_swipe_pair` | `65 B` (`SELECT u.*`) | `20.021` rows / **`295` blk** (`Filter: id <> 3`) | `20.000` rows / `248` blk (`Heap Fetches = 20.000`) | **`543` blk** (`0` read) | `9.625 / 6.311 / 6.640` *(med `6.640 ms`)* | `308.74` RPS / `30.97 ms` |
| `phase2-{1,2,3}-cold-plan.json` | **COLD** (`cursor = null`) | `Limit -> Merge Anti Join (u.id = s.target_id)` trên `users_pkey` + `uq_swipe_pair` | **`27 B`** (`id, name, bio`) | `20.021` rows / **`295` blk** (`Filter: id <> 3`) | `20.000` rows / `82` blk (`Heap Fetches = 0`) | **`377` blk** (`0` read) | `7.250 / 5.772 / 6.004` *(med `6.004 ms`)* | `374.56` RPS / `24.40 ms` |
| `phase2-{1,2,3}-resume-plan.json` | **RESUME** (`afterId = 20021`) | `Limit -> Merge Anti Join (u.id = s.target_id)` trên `users_pkey` + `uq_swipe_pair` | **`27 B`** (`id, name, bio`) | **`21` rows / `7` blk** (`Index Cond: id > 20021`) | **`0` rows / `2` blk** (`swiper_id = 3 AND target_id > 20021`, `Heap = 0`) | **`9` blk** (`0` read) | `0.076 / 0.097 / 0.090` *(med `0.090 ms`)* | **`793.94` RPS / `17.69 ms`** |

### 3.2 Kết quả đối chiếu với T19 / T20 và `UserRepository.java`

1. **Khớp cấu trúc 100% với `Q1_t12_projection_sargable` đã chốt ở T19 & T20:**
   - Hai câu SQL trong `paired_final_benchmark.py` (dòng 350–359) tương đương chính xác 1–1 với `UserRepository.findRecommendations` và `UserRepository.findRecommendationsAfter` ([UserRepository.java](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/src/main/java/com/example/heartlink/repository/UserRepository.java#L36-L63)).
   - Trên nhánh **RESUME**, T25-A đo được **`9` Shared Hit Blocks (`7` outer + `2` inner, `0.076–0.097 ms`)** trên bảng 200.000 users (PG 17.4), hoàn toàn nhất quán với **`8` blocks (`0.296 ms`)** của T19 trên bảng 30.000 users (PG 16.16 — chênh đúng `+1` mức trang B-tree khi quy mô bảng tăng từ 30k lên 200k dòng).
   - Trên nhánh **COLD**, `Plan Width` giảm từ **`65` byte xuống `27` byte** chứng minh narrow projection `(id, name, bio)` của T11 đã loại bỏ `email`, `password_hash`, `created_at`.
2. **Giải trình kỹ thuật về chênh lệch block nhánh trong (`248` vs `82` blocks) ở COLD plan (tránh kết luận sai ở T26):**
   - Ở cả `phase1-cold` và `phase2-cold`, nhánh ngoài `Index Scan on users_pkey` quét **y hệt nhau: `20.021` dòng và `295` blocks**.
   - Nhánh trong `Index Only Scan on uq_swipe_pair` của `phase1-cold` đọc `248` blocks (`Heap Fetches = 20.000`), còn `phase2-cold` đọc `82` blocks (`Heap Fetches = 0`). Nguyên nhân **không phải** do thêm index mới, mà vì `paired_final_benchmark.py` chạy `INSERT ...; ANALYZE swipes;` (không chạy `VACUUM`), và ở `phase2` tiến trình autovacuum có gấp đôi thời gian (60 giây đo `cold` + `resume` trước khi thu `cold-plan.json`) để bật visibility-map bits cho `swipes`.
3. **Chốt chặn bắt buộc tách Cold và Resume cho T26 (Bước 3):**
   - **Tuyệt đối không dùng số liệu `recommendation_resume_h20000` (`9` blocks, `0.090 ms` SQL, `793.94 RPS`) để kết luận `cold-start` đã giảm độ phức tạp thuật toán.**
   - Ở chế độ `cold` (`cursor = null`), Phase 2 vẫn phải quét tiền tố `20.021` dòng trên `users_pkey` (`O(H_prefix)`, `377` blocks, `6.004 ms` SQL); mức tăng thông lượng HTTP `cold` (`308.74 -> 374.56 RPS`, `+21.3%`, `p95` `30.97 -> 24.40 ms`) đến từ thu hẹp projection T11 và giảm dữ liệu truyền/ánh xạ Entity, đúng với kết quả âm đã báo cáo minh bạch ở T20.

---

## 4. Danh Mục Phân Loại Raw Artifact Hợp Lệ, Bản Chạy Đã Loại & Benchmark Thiếu / Cần Chạy Lại (Bước 4)

### 4.1 Danh sách Raw Artifact HỢP LỆ trong `benchmark/results/t25-final/` (`66` file — Không cần chạy lại cho mục tiêu so sánh cặp local T25)

| Nhóm file | Số lượng | Danh sách / Mẫu tên file | Trạng thái thẩm định T25-B |
|---|---:|---|---|
| Manifest & Index | `3` | `evidence_manifest.json`, `evidence_index.json`, `.gitattributes` | **HỢP LỆ** (SHA-256 LF khớp 100%) |
| Provenance & Cấu hình | `2` | `env.json`, `baseline_provenance.json` | **HỢP LỆ KÈM LƯU Ý** (`--reuse-phase1` tách 2 phiên liên tiếp trên cùng máy/JAR/config; không phải crossover ngẫu nhiên) |
| Kiểm chứng test trước đo | `2` | `verification.json`, `verify.log.gz` | **HỢP LỆ** (`73` unit + `61` ITs pass `100%`) |
| Raw HTTP & Tổng hợp | `5` | `raw_requests.json.gz` (`944.810` dòng), `summary.json`, `summary.csv`, `status_counts.csv`, `comparison.json` | **HỢP LỆ** (đối soát khớp `54/54` dòng summary) |
| Kiểm toán lỗi transport | `1` | `response_audit.json` | **HỢP LỆ KÈM LƯU Ý CHO T26** (giữ nguyên `1` lỗi `URLError` `status=0` ở `phase1-1-uniform`, chiếm `1/45.877` request; đã loại khỏi `successful_rps` và không ảnh hưởng trung vị Run 2) |
| Query Plans (`EXPLAIN`) | `9` | `phase1-{1..3}-cold-plan.json` (`3`), `phase2-{1..3}-cold-plan.json` (`3`), `phase2-{1..3}-resume-plan.json` (`3`) | **HỢP LỆ** (đủ `BUFFERS` + `ANALYZE`, tách bạch `cold`/`resume`, SQL hand-written khớp 1–1 JPQL `UserRepository`) |
| Resource Counters | `33` | `phase1-{1..3}-{5 timed cases}-resources.json` (`15`), `phase2-{1..3}-{6 timed cases}-resources.json` (`18`) | **HỢP LỆ** (chỉ đo CPU/RSS của JVM app, không bao gồm PG/client) |
| Invariants & Chat Proofs | `12` | `phase{1,2}-{1..3}-invariants.json` (`6`), `phase{1,2}-{1..3}-chat.json` (`6`) | **HỢP LỆ** (`2000|1000|2000|0` & `10/10` chat delivery) |

### 4.2 Các đợt chạy KHÔNG HỢP LỆ trong lịch sử T25-A (đã bị loại bỏ đúng quy trình, không nằm trong gói `t25-final`)

1. **Pilot chạy chồng lên Maven tests (`max_connections = 100`):** Không hợp lệ do nhiễu tài nguyên và cạn pool kết nối $\rightarrow$ đã loại bỏ.
2. **Đợt chạy `50.000` users đầu tiên:** Không hợp lệ do cạn dải user ghi duy nhất trước khi hết cửa sổ 30s $\rightarrow$ đã loại bỏ và nâng lên `200.000` users.
3. **Tiến trình Phase 2 bị OS pause (`3346s` cho cửa sổ 30s ở `target/t25-final-v2`):** Không hợp lệ do gián đoạn lập lịch $\rightarrow$ toàn bộ dữ liệu Phase 2 của tiến trình đó đã bị loại bỏ và chạy lại sạch trong `target/t25-final-complete`.

### 4.3 Danh sách Benchmark THIẾU trong gói `t25-final` & Điều kiện CẦN CHẠY LẠI cho T26

| Mã | Hạng mục thiếu hoặc giới hạn trong `t25-final` | Hiện trạng bằng chứng thay thế trong repo | Có bắt buộc chạy lại ngay không? | Lệnh / Điều kiện cần chạy lại |
|---|---|---|---|---|
| **GAP-01** | Thiếu `EXPLAIN` Recommendation ở các mức `H in {0, 1.000, 5.000}` và lịch sử quẹt **thưa (`sparse`)** trong `t25-final` (chỉ có `H = 20.000` liên tục) | Đã có đủ 95 ô tại [t19_plan_matrix_summary.csv](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/plans/t19_plan_matrix_summary.csv) & [t19_plan_matrix_highlights.json](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/plans/t19_plan_matrix_highlights.json) (PG 16.16, 30k users) | **Không** (trừ khi T26 đòi cùng PG 17.4 / 200k users) | `python benchmark/recommendation_query_plan_matrix.py --save-committed-artifacts` |
| **GAP-02** | Thiếu workload HTTP & file `EXPLAIN` của **`GET /api/v1/matches` (`OFFSET`/`COUNT`)** trong `paired_final_benchmark.py` | Đã có đủ 35 phép đo `M0/M1/M2` tại [t20_match_audit_summary.csv](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/plans/t20_match_audit_summary.csv) & [t20_match_audit_highlights.json](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/plans/t20_match_audit_highlights.json) | **Không** (dùng trực tiếp artifact T20 cho phần match query audit) | `python benchmark/match_and_read_tuning_audit.py --save-committed-artifacts` |
| **GAP-03** | Kịch bản đọc chat (`read_only`, `mixed:chat_read`) có đo HTTP RPS/`p95` nhưng **không xuất file `EXPLAIN` JSON** cho `messages` | HTTP `read_only` (`632.63 -> 865.72 RPS`, `p95` `23.08 -> 17.58 ms`) + index `idx_messages_match_id (match_id, id)` từ `V1` | **Không** (trừ khi T26 yêu cầu đính kèm `EXPLAIN` SQL của bảng `messages`) | Thu thêm `EXPLAIN (ANALYZE, BUFFERS)` trên `messages` nếu T26 yêu cầu |
| **RERUN-01** | Khác biệt môi trường giữa `t25-final` (`Windows 11 / PG 17.4 / 16 vCPU / heap 512MB`) và baseline T02 gốc (`Kaggle Linux 4 vCPU / PG 16 / heap 2GB`) | `t25-final` tự chạy cặp `phase1` vs `phase2` trên **cùng máy local** nên so sánh tỷ đối nội bộ hợp lệ | **CẦN CHẠY TRÊN KAGGLE NẾU** T26 so số tuyệt đối `ms`/RPS trực tiếp với [Evaluation-Phase1-v1.0.pdf](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/docs/Evaluation-Phase1-v1.0.pdf) | Chạy [heartlink_kaggle_bench.ipynb](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/heartlink_kaggle_bench.ipynb) trên Kaggle CPU với `HL_QUICK` unset và `HL_REF` cố định |
| **RERUN-02** | `phase1` dùng `--reuse-phase1` tách phiên và có `1` lỗi `URLError` (`status=0`, `1/45.877`) ở `phase1-1-uniform` | `baseline_provenance.json` chứng minh cùng JAR/DB/config; lỗi đơn lẻ đã ghi trong `response_audit.json` | **Tùy chọn theo gate T26** (chạy lại nếu T26 yêu cầu `0` lỗi transport tuyệt đối và chạy liền mạch không `--reuse-phase1`) | Chạy lại `paired_final_benchmark.py` không truyền `--reuse-phase1` trên máy rỗi |
| **RERUN-03** | Tắt Rate-Limit (`rate-limit.enabled=false`) và chỉ mở `20` kết nối SSE trong `idle_chat` | Báo cáo chuyên biệt T15, T18 ([t18_capacity_summary.json](file:///d:/Voiceover/HeartLink_Phase2/Heart_Link/heartlink/benchmark/plans/t18_capacity_summary.json)), T23, T24 | **Không dùng `t25-final` để kết luận quota `429` hoặc tải `1.000+` SSE** | Tham chiếu bằng chứng của T15 / T18 / T24 / T30-B |

---

## 5. Lệnh Kiểm Chứng Lại Toàn Bộ Gói Bằng Chứng T25-B

```powershell
cd heartlink
python benchmark/audit_t25b_query_plans_and_evidence.py
python -m unittest discover -s benchmark -p "test_audit_t25b.py" -v
```


# BÁO CÁO SO SÁNH TỐI ƯU PHASE 1 VÀ PHASE 2 — HEART_LINK

Ngày khảo sát: **14/12/2026**, múi giờ Asia/Saigon. Phạm vi khóa tại commit main **27d4b76feca36407ea8328f1c418a6ed9b5846f4**. Báo cáo này là một artifact độc lập; không sửa code nghiệp vụ hoặc dữ liệu production. Các link source GitHub ghim commit; link tương đối trỏ cây repo hiện tại. Code trong khối Before/After là trích đoạn nguyên bản, có thể bị cắt ở cuối; không phải toàn bộ method.

<a id="muc-luc"></a>
## Mục lục

1. [Phần I — Tổng quan và phạm vi bằng chứng](#phan-i)
2. [Phần II — Kiến trúc và luồng dữ liệu](#phan-ii)
3. [Phần III — 19 vấn đề và giải pháp](#phan-iii)
   - [ISSUE-01 — Khóa user quá rộng khi swipe](#issue-01)
   - [ISSUE-02 — Recommendation đọc dữ liệu dư và cold vẫn quét sâu](#issue-02)
   - [ISSUE-03 — Thiếu cursor tiếp tục recommendation](#issue-03)
   - [ISSUE-04 — Match list nạp hai User và còn OFFSET/COUNT](#issue-04)
   - [ISSUE-05 — Retry swipe không trả lại snapshot phản hồi](#issue-05)
   - [ISSUE-06 — Không có quota theo user/route](#issue-06)
   - [ISSUE-07 — Swipe làm cạn tài nguyên phục vụ read](#issue-07)
   - [ISSUE-08 — Chat phụ thuộc polling, thiếu hint và phục hồi rõ](#issue-08)
   - [ISSUE-09 — SSE gửi đồng bộ và thiếu giới hạn tài nguyên](#issue-09)
   - [ISSUE-10 — BCrypt giới hạn byte nhưng validation đếm ký tự](#issue-10)
   - [ISSUE-11 — Mọi lỗi integrity đăng ký bị báo email trùng](#issue-11)
   - [ISSUE-12 — Secret mặc định và cấu hình môi trường yếu](#issue-12)
   - [ISSUE-13 — Schema tự cập nhật và thiếu upgrade contract](#issue-13)
   - [ISSUE-14 — Dữ liệu token/key tạm tăng không giới hạn theo thời gian](#issue-14)
   - [ISSUE-15 — Test DB opt-in và thiếu gate regression bắt buộc](#issue-15)
   - [ISSUE-16 — Thiếu bằng chứng deploy và phục hồi có thể kiểm lại](#issue-16)
   - [ISSUE-17 — Regression uniform và đánh đổi mixed chat](#issue-17)
   - [ISSUE-18 — Benchmark client cạn tài nguyên socket](#issue-18)
   - [ISSUE-19 — Frontend demo chưa khai thác giao thức Phase2](#issue-19)
4. [Phần IV — Ma trận rà soát toàn dự án](#phan-iv)
5. [Phần V — Benchmark, kiểm thử và tái lập](#phan-v)
6. [Phần VI — Thống kê tổng hợp](#phan-vi)
7. [Phần VII — Hạn chế và technical debt](#phan-vii)
8. [Phần VIII — Học tập, thuyết trình và phản biện](#phan-viii)

<a id="phan-i"></a>
## Phần I. Executive Summary — Tổng quan

### 1.1. Bài toán và công nghệ

[VERIFIED] Heart_Link là backend ứng dụng hẹn hò: đăng ký/đăng nhập, chỉnh hồ sơ, gợi ý hồ sơ chưa swipe, like/pass, ghép đôi khi có like hai chiều, thông báo và chat giữa participant của match ACTIVE, hủy match. Không có bằng chứng hệ thống gợi ý bằng AI/ML, khoảng cách địa lý hoặc điểm tương thích.

[VERIFIED] Hai phase vẫn là **monolith theo module nghiệp vụ**, không tách microservice: Java 21, Spring Boot 4.1.1, Spring MVC, Spring Data JPA/Hibernate, PostgreSQL, JWT/JJWT 0.12.6, BCrypt và Maven. Phase 2 thêm Flyway, Actuator/Micrometer, cấu hình traffic/retention và bộ công cụ benchmark/CI. Versions khai báo ở [pom.xml](heartlink/pom.xml); không lấy README thay dependency thực tế. Bản build cụ thể phụ thuộc dependency resolution; không đoán patch Hibernate nếu không đọc log của chính lần build.

Phase 1 ưu tiên hoàn tất nghiệp vụ đúng và atomic. Phase 2 ưu tiên tải nóng, đọc có giới hạn, giảm polling, giới hạn tài nguyên, migration/validation và bằng chứng có thể tái lập. Mục tiêu nhóm ban đầu: 4 người, 4 tuần, 20 giờ/người/tuần, tập trung backend/database. Báo cáo không suy ra thời gian làm thực tế từ số commit.

### 1.2. Mốc so sánh và nguyên tắc nhận định

| Mốc | Commit / nguồn | Được phép kết luận |
|---|---|---|
| Phase 1 chuẩn | `6703b4fe7c33d319a0eb9154033e9719d3e48974` | Code trước chuỗi tối ưu; 8 file Java test, đã có auth/chat/SSE notification |
| Phase 2 tại T25 | `72e0eddf2dff25fb04bb4fa8c469a5214f6a995e` | Số đo cặp T25 và T26, trước một số thay đổi retention/release |
| Main trước supplement | `82177c457f73d9c1a09a56416bafde72841a5a24` | Baseline của phép đo giảm round trip |
| Candidate supplement | Source pair-lock tại `92814b5`; evidence ở `881ea265aa80b5a9639f6aa7ce2f3ce85bfa3b41` | Main/candidate trong cùng từng thí nghiệm, không thay Phase 1 |
| Main đang khảo sát | `27d4b76feca36407ea8328f1c418a6ed9b5846f4` | Đã merge PR #36; phạm vi source cuối của báo cáo |
| Staging supplement | candidate `78a5ddf64548047867913135918881ce9521b330` | Source Java đã qua image smoke/rollback/restore; không phải benchmark T25 |

[VERIFIED] `git tag --list` không trả tag lúc khảo sát; vì vậy ghim commit thay vì tự đặt release version. Nhánh và PR có thể tiếp tục thay đổi sau báo cáo.

Quy ước bắt buộc:

- **[VERIFIED]**: trực tiếp kiểm source, Git, cấu hình hoặc artifact.
- **[MEASURED]**: có phép đo và raw/report cụ thể; “tính lại từ raw” không có nghĩa đã phát tải lại.
- **[THEORETICAL]**: cơ chế/độ phức tạp lý thuyết, phụ thuộc giả định.
- **[ESTIMATED]**: dự toán với giả định, không phải giờ thực làm.
- **[UNVERIFIED]**: thiếu bằng chứng; không biến giả thuyết thành nguyên nhân đã xác định.

“Hoàn toàn” trong phần thống kê nghĩa là đáp ứng **đúng acceptance scope của vấn đề**, không chứng minh hết mọi lỗi bảo mật hoặc sẵn sàng production. Riêng ISSUE-18 là công cụ đo Phase 2, ISSUE-17 là regression sau tối ưu, ISSUE-19 là khoảng trống frontend; không gán chúng thành lỗi vốn có của Phase 1.

### 1.3. Bảng trước/sau trọng tâm

[MEASURED] Các dòng T25 là trung vị của ba lượt; không cộng phần trăm khác chỉ tiêu.

| STT | Hạng mục | Phase 1 | Phase 2 | Chênh lệch đã đo | Bằng chứng |
|---|---|---:|---:|---:|---|
| 1 | Hot swipe successful RPS | 423,73 | 1.404,43 | +231,4%, khoảng 3,31× | [benchmark/results/t26/summary.json](heartlink/benchmark/results/t26/summary.json) |
| 2 | Hot swipe p95 ms | 34,12 | 8,25 | −75,8% | T25 raw/T26 |
| 3 | Cold recommendation p95 ms, H=20k | 30,97 | 24,40 | −21,2% | T25/T25-B |
| 4 | Resume recommendation p95 ms | Không có API tương đương | 17,69 | −42,9% so proxy cold cũ; không phải cùng API | T26 |
| 5 | Mixed chat read p95 ms | 19,64 | 6,82 | −65,3% | T25 cùng workload |
| 6 | Read-only chat RPS | 632,63 | 865,72 | +36,8% | T25 |
| 7 | Uniform swipe RPS | 1.630,34 | 1.081,62 | **−33,7%** | T25, kết quả âm |
| 8 | Uniform swipe p95 ms | 7,88 | 10,49 | **+33,1%** | T25 |
| 9 | Idle REST trong runner mỗi lượt | 80 | 0 | −100% idle poll; không gồm fetch sau hint | 3 chat artifact T25 |
| 10 | User được đọc trong recommendation | Full entity | id/name/bio projection | Giảm cột; chưa đo % RAM | UserRepository hai commit |
| 11 | Schema chính | 6 bảng, Hibernate update | 7 bảng, Flyway V1–V3 + validate | Thay quy trình kiểm soát, không có % | migration/validator |
| 12 | Test Java trong source | 8 file, 43 @Test | 42 file, 146 @Test | Không đồng nhất số test thực chạy | Git tree/regex @Test |

[MEASURED] Phép đo **bổ sung riêng**, main `82177c4` → candidate pair-lock, client keep-alive:

| Chỉ tiêu | Main trước bổ sung | Candidate | Thay đổi |
|---|---:|---:|---:|
| Uniform swipe RPS | 545,89 | 768,11 | +40,7% |
| Uniform p95 ms | 18,81 | 13,12 | −30,3% |
| Uniform CPU ms/success | 3,766 | 2,591 | −31,2% |
| Hot swipe RPS | 608,22 | 739,72 | +21,6% |
| Mixed swipe RPS | 289,72 | 332,42 | +14,7% |
| Mixed chat RPS | 695,30 | 642,50 | **−7,6%** |
| Mixed chat p95 ms | 7,71 | 8,48 | **+10,0%** |
| Unexpected HTTP/transport | 0 | 0 | 433.735 request hai bản, ba cặp |

Nguồn: [benchmark/results/supplement-keepalive/comparison.json](heartlink/benchmark/results/supplement-keepalive/comparison.json), [docs/Supplement-Swipe-Performance.md](heartlink/docs/Supplement-Swipe-Performance.md). Không dùng các số này nhân với RPS T25 để suy ra Phase 2 mới đã vượt Phase 1.

**Kết luận và bài học chương I:** cải thiện mạnh tại hot contention không có nghĩa mọi workload tốt hơn. Nhận định đúng phải nêu commit, workload, môi trường và kết quả âm.

<a id="phan-ii"></a>
## Phần II. Kiến trúc hệ thống và luồng xử lý

### 2.1. Kiến trúc trước

```mermaid
flowchart LR
    C["Client REST / polling"] --> J["JWT filter"]
    J --> CT["Controller"]
    CT --> S["Service + transaction"]
    S --> R["JPA Repository"]
    R --> DB[("PostgreSQL: 6 bảng")]
    S --> EV["Spring event sau commit"]
    EV --> SS["SSE send đồng bộ tới client"]
    DB -. "Hibernate ddl-auto update" .-> R
```

[VERIFIED] Baseline đã có layered flow, JWT, DTO, transaction và SSE notification. “Sau commit” không mới ở Phase 2: baseline `NotificationStream.onNotificationsCreated` đã dùng `@TransactionalEventListener`. Điểm yếu là send có thể chậm và không có ngân sách connection/queue rõ ràng.

### 2.2. Kiến trúc sau

```mermaid
flowchart LR
    C["Client REST / SSE hint"] --> Q["Request ID + JWT"]
    Q --> G["Quota 429 / admission 503"]
    G --> CT["Controller + DTO validation"]
    CT --> S["Service + transaction"]
    S --> R["Projection / keyset / JPA + JDBC"]
    R --> DB[("PostgreSQL: Flyway V1-V3")]
    S --> E["EventPublisherPort"]
    E --> A["Listener sau commit"]
    A --> B["UserEventStream: bounded enqueue"]
    B --> W["Writer pool + queue giới hạn"]
    W --> C
    C --> H["REST after cursor phục hồi"]
    H --> S
    JOB["Retention batch + timeout"] --> DB
    V["SchemaDriftValidator lúc startup"] --> DB
    M["Actuator nội bộ + metrics"] -.-> S
```

[VERIFIED] Monolith vẫn nguyên; port event/metric làm ranh giới phụ thuộc. JPA dùng cho nghiệp vụ/entity, JDBC dùng cho khóa/query đặc thù PostgreSQL. Không có Redis/Kafka ở runtime đang khảo sát. [THEORETICAL] Thêm abstraction đúng tại điểm async/observability giúp test fake port, nhưng không có số liệu “maintainability tăng x%”.

### 2.3. Sequence swipe trước/sau

```mermaid
sequenceDiagram
    participant A as Request A-X
    participant B as Request B-X
    participant P as PostgreSQL
    A->>P: BEGIN, khóa hai user theo ID
    B->>P: BEGIN, cần khóa user X
    Note over B,P: Khác cặp nhưng đợi cùng dòng X
    A->>P: Ghi swipe, kiểm like ngược
    A->>P: COMMIT
    P-->>B: Có thể tiếp tục khóa X
```

```mermaid
sequenceDiagram
    participant C as Client
    participant I as Admission / idempotency
    participant S as SwipeService
    participant P as PostgreSQL
    participant H as Bounded SSE
    C->>I: POST swipe, key tùy chọn
    I->>I: Quota và permit trước transaction
    I->>P: BEGIN, reserve key nếu có
    I->>S: Thực hiện hoặc replay snapshot
    S->>P: Advisory lock hash(minID,maxID), timeout 2s
    S->>P: Ghi swipe, kiểm reverse like
    opt Hai chiều like
        S->>P: Ghi match + hai notification cùng transaction
    end
    I->>P: Lưu snapshot, COMMIT
    P-->>H: Listener sau commit enqueue hint
    I-->>C: Phản hồi, giải phóng permit
```

[VERIFIED] Key là tùy chọn: request không key vẫn theo business swipe. Cặp A-X/B-X không dùng cùng advisory key trừ hash collision; A-X/X-A phải dùng cùng key. Giải phóng permit phải chạy cả exception; snapshot không được commit trước nghiệp vụ.

### 2.4. Data Flow — nguồn sự thật và dữ liệu tạm

```mermaid
flowchart TD
    AU["Auth register/login"] --> U[("users")]
    AU --> RT[("refresh_tokens: hash")]
    SW["Swipe + optional key"] --> IK[("swipe_idempotency_keys")]
    SW --> SP[("swipes")]
    SP --> MA[("matches")]
    MA --> NO[("notifications")]
    CH["Chat participant ACTIVE"] --> ME[("messages")]
    ME --> HI["Hint sau commit: ID, không thay DB"]
    HI --> CL["Client"]
    CL --> RE["REST cursor catch-up"]
    RE --> ME
    CLEAN["Retention"] --> RT
    CLEAN --> IK
```

Refresh token và idempotency key có chính sách retention; messages/matches không nằm trong job xóa. Cursor/history và quyền participant nằm ở REST service, không chuyển quyền quyết định sang payload hint.

### 2.5. Index và phụ thuộc module

[VERIFIED] V1 có unique pair swipe/match, unique email/token hash, index messages(match_id,id), notifications(user_id,id), hai index matches(user_*,status,created_at). Nhiều index quan trọng **đã tồn tại trong mô hình Phase 1**; V1 mã hóa baseline không đồng nghĩa toàn bộ index được phát minh ở Phase 2. V3 thêm expiry index cho key. V2 bổ sung CHECK dữ liệu trước khi DDL.

[THEORETICAL] B-tree composite dùng cột đầu để thu hẹp, ID để seek. Không đủ dữ liệu để nói query luôn index-only scan; visibility map, vacuum và heap fetch ảnh hưởng plan. FK không tự tạo mọi index phía referencing.

Luồng phụ thuộc `SwipeService → MatchService → NotificationService` giữ transaction chung; `ChatService → EventPublisherPort` tách hint khỏi lưu tin. Nhược điểm còn lại: module cùng DB, cùng process, failure và deploy còn chia sẻ; local quota/stream không thành distributed system chỉ nhờ port.

**Kết luận và bài học chương II:** giữ monolith và xử lý đúng phạm vi khóa/budget đã đem lợi ích mà không phải trả chi phí microservices. Async không thay ACID, chỉ tách đường hint khỏi thời gian ghi dữ liệu.

<a id="phan-iii"></a>
## Phần III. Phân tích chi tiết từng vấn đề

Đọc mỗi mục theo 11 phần. Mức độ là đánh giá trong bối cảnh demo/backend; rủi ro security “High” không phải kết quả pentest hay CVSS. Các test link là nguồn kiểm chứng cụ thể, không mặc định từng test đã chạy tại Phase 1.

<a id="issue-01"></a>
### 3.1. ISSUE-01 — Khóa user quá rộng khi swipe

#### 1. Nhận diện và phạm vi

**Nhóm:** Concurrency. **Mức độ:** High. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `swipe/SwipeService.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] Phase 1 khóa hai dòng users theo ID tăng dần. A→X và B→X khác cặp vẫn đợi dòng X, tạo điểm nóng khi nhiều người thích cùng hồ sơ. Thứ tự khóa đã giảm deadlock; không được nói Phase 1 không có bảo vệ race.

[THEORETICAL] Tình huống minh họa: một hồ sơ X được nhiều người like cùng lúc; hàng đợi trên user X tăng dù mỗi lượt ghi một cặp khác nhau.

#### 3. Root Cause — cơ chế gốc

Phase 1 khóa hai dòng users theo ID tăng dần. A→X và B→X khác cặp vẫn đợi dòng X, tạo điểm nóng khi nhiều người thích cùng hồ sơ. Thứ tự khóa đã giảm deadlock; không được nói Phase 1 không có bảo vệ race. [THEORETICAL] Đơn vị serialization là user, rộng hơn đơn vị invariant là cặp user.

#### 4. Bằng chứng Before

[heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java:43](https://github.com/ThePhapp/Heart_Link/blob/6703b4fe7c33d319a0eb9154033e9719d3e48974/heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java#L43)

```java
        User first = lockUser(Math.min(userId, targetId), userId);
        User second = lockUser(Math.max(userId, targetId), userId);
        User swiper = first.getId().equals(userId) ? first : second;
        User target = first.getId().equals(targetId) ? first : second;

        if (swipes.existsBySwiperIdAndTargetId(userId, targetId)) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_SWIPED", "You have already swiped this user");
        }
        SwipeAction action = "like".equals(request.action()) ? SwipeAction.LIKE : SwipeAction.PASS;
```



#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Pair advisory transaction lock trên hash cặp đã sắp xếp. READ COMMITTED cho truy vấn reverse-like sau khi lấy khóa nhìn thấy commit vừa giải phóng khóa. Bản bổ sung gộp SHOW/set/acquire/restore từ 4 JDBC statement thành một CTE MATERIALIZED có phụ thuộc; SQLSTATE 55P03 vẫn trả 503.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Transaction lock tự nhả khi commit/rollback. Hash collision có thể làm hai cặp không liên quan đợi nhau, không biến thành cùng cặp nghiệp vụ. Không thay bằng khóa theo một user; không bỏ lock vì unique constraint chỉ chống trùng, không bảo đảm nhìn thấy reciprocal like. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java:45](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java#L45)

```java
        pairLocks.acquire(userId, targetId);
        User first = requireUser(Math.min(userId, targetId), userId);
        User second = requireUser(Math.max(userId, targetId), userId);
        User swiper = first.getId().equals(userId) ? first : second;
        User target = first.getId().equals(targetId) ? first : second;

        if (swipes.existsBySwiperIdAndTargetId(userId, targetId)) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_SWIPED", "You have already swiped this user");
        }
```

**Truy xuất:** [src/test/java/com/example/heartlink/swipe/PairLockCollisionIT.java](heartlink/src/test/java/com/example/heartlink/swipe/PairLockCollisionIT.java) · [src/test/java/com/example/heartlink/swipe/SwipeServiceTests.java](heartlink/src/test/java/com/example/heartlink/swipe/SwipeServiceTests.java) · [docs/T10-Swipe-Concurrency-Test-Report.md](heartlink/docs/T10-Swipe-Concurrency-Test-Report.md).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java
```

#### 7. Số liệu trước/sau và giới hạn

[MEASURED] T25 hot: 423,73→1.404,43 successful RPS (+231,4%); p95 34,12→8,25 ms (−75,8%). Đây là hiệu quả toàn bộ bản T25, không cô lập riêng pair lock. Bản bổ sung keep-alive so main: hot +21,6% RPS, không phải so Phase 1.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Hash hai ID có độ dài cố định là O(1) theo số user; số DB round trip phần acquire là4→1 ở bản bổ sung. Tổng swipe vẫn có nhiều query khác và chờ lock, không giảm từ4 query xuống1 cho cả API.

#### 9. Kiến thức cần học

[THEORETICAL] Transaction lock tự nhả khi commit/rollback. Hash collision có thể làm hai cặp không liên quan đợi nhau, không biến thành cùng cặp nghiệp vụ. Không thay bằng khóa theo một user; không bỏ lock vì unique constraint chỉ chống trùng, không bảo đảm nhìn thấy reciprocal like. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là khóa user quá rộng khi swipe. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-01. Chúng tôi dùng giải pháp Pair advisory transaction lock trên hash cặp đã sắp xếp. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Tại sao không dùng synchronized?

**Trả lời:** Chỉ bảo vệ một JVM. PostgreSQL là điểm đồng bộ giữa mọi connection; khóa theo cặp giữ đúng phạm vi dữ liệu và collision đã có test.

**Kết luận/bài học ISSUE-01:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-02"></a>
### 3.2. ISSUE-02 — Recommendation đọc dữ liệu dư và cold vẫn quét sâu

#### 1. Nhận diện và phạm vi

**Nhóm:** Database. **Mức độ:** Medium. **Trạng thái:** Một phần trong scope đã nêu. Module đối chiếu: `repository/UserRepository.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] findRecommendations trả full User, bao gồm email/password hash dù response chỉ cần id/name/bio. NOT EXISTS phải bỏ qua vùng ID đã swipe; lịch sử liên tục đầu bảng khiến cold duyệt nhiều hàng trước khi đủ LIMIT.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

findRecommendations trả full User, bao gồm email/password hash dù response chỉ cần id/name/bio. NOT EXISTS phải bỏ qua vùng ID đã swipe; lịch sử liên tục đầu bảng khiến cold duyệt nhiều hàng trước khi đủ LIMIT. [THEORETICAL] Narrow projection chỉ giảm lượng dữ liệu của mỗi ứng viên; không xóa vùng lịch sử cần loại.

#### 4. Bằng chứng Before

[heartlink/src/main/java/com/example/heartlink/repository/UserRepository.java:20](https://github.com/ThePhapp/Heart_Link/blob/6703b4fe7c33d319a0eb9154033e9719d3e48974/heartlink/src/main/java/com/example/heartlink/repository/UserRepository.java#L20)

```java
            select u from User u
            where u.id <> :userId
              and not exists (select s.id from Swipe s
                              where s.swiper.id = :userId and s.target.id = u.id)
            order by u.id
            """)
    List<User> findRecommendations(@Param("userId") Long userId, Pageable pageable);

    /** Call in ascending ID order inside the swipe transaction. */
```



#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Interface projection chỉ lấy ba trường; truy vấn cold/resume tách nhánh. Giữ anti-join cùng uq_swipe_pair. T19/T20 loại deferred join và covering index không có lợi đồng đều; không thêm index theo cảm tính.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Projection giảm cột, không tự biến một anti-join thành O(limit). Với B-tree, chi phí còn phụ thuộc số ứng viên phải loại. Hash password không trả qua DTO từ trước; đây là giảm đọc nội bộ, không phải sửa lộ password API đã được xác nhận. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/repository/UserRepository.java:37](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/repository/UserRepository.java#L37)

```java
            select u.id as id, u.name as name, u.bio as bio from User u
            where u.id <> :userId
              and not exists (select 1 from Swipe s
                              where s.swiper.id = :userId and s.target.id = u.id)
            order by u.id
            """)
    List<RecommendationProjection> findRecommendations(@Param("userId") Long userId, Pageable pageable);

    /**
```

**Truy xuất:** [src/test/java/com/example/heartlink/recommendation/RecommendationProjectionAndQueryPlanIT.java](heartlink/src/test/java/com/example/heartlink/recommendation/RecommendationProjectionAndQueryPlanIT.java) · [docs/T19-Recommendation-Query-Plan-Matrix.md](heartlink/docs/T19-Recommendation-Query-Plan-Matrix.md) · [docs/T20-Read-Query-Tuning-and-Match-Plan-Audit.md](heartlink/docs/T20-Read-Query-Tuning-and-Match-Plan-Audit.md).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/repository/UserRepository.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/repository/UserRepository.java
```

#### 7. Số liệu trước/sau và giới hạn

[MEASURED] T25 cold H=20k: p95 30,97→24,40 ms (−21,2%), RPS 308,74→374,56. Cold vẫn duyệt khoảng 20.021 dòng ở nhánh users_pkey. Không có benchmark byte RAM/row để nói giảm RAM bao nhiêu phần trăm.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Một phần theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Gọi H là số ứng viên đầu đã loại và k là page size. Cold có thể cần O(H+k) ứng viên với các lần dò B-tree; resume seek giảm phần quét lặp nhưng vẫn phụ thuộc mật độ unseen sau cursor. Không được kết luận toàn bộ query O(1).

#### 9. Kiến thức cần học

[THEORETICAL] Projection giảm cột, không tự biến một anti-join thành O(limit). Với B-tree, chi phí còn phụ thuộc số ứng viên phải loại. Hash password không trả qua DTO từ trước; đây là giảm đọc nội bộ, không phải sửa lộ password API đã được xác nhận. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là recommendation đọc dữ liệu dư và cold vẫn quét sâu. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-02. Chúng tôi dùng giải pháp Interface projection chỉ lấy ba trường; truy vấn cold/resume tách nhánh. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là một phần trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Tại sao không index bio?

**Trả lời:** bio là TEXT, covering index làm phình index và tăng chi phí ghi; không loại bỏ việc dò lịch sử swipe. T20 đã đo ứng viên thay thế gây regression cold/sparse.

**Kết luận/bài học ISSUE-02:** đã cải thiện một phần đường xử lý, nhưng hợp đồng hoặc giới hạn còn lại cần task riêng.

<a id="issue-03"></a>
### 3.3. ISSUE-03 — Thiếu cursor tiếp tục recommendation

#### 1. Nhận diện và phạm vi

**Nhóm:** API. **Mức độ:** Medium. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `recommendation/RecommendationService.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] Phase 1 chỉ mở lại danh sách đầu; không có hợp đồng truyền afterId. User xem tiếp phải quét lại vùng đầu đã loại, nhất là lịch sử dày.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

Phase 1 chỉ mở lại danh sách đầu; không có hợp đồng truyền afterId. User xem tiếp phải quét lại vùng đầu đã loại, nhất là lịch sử dày. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[VERIFIED] [heartlink/src/main/java/com/example/heartlink/recommendation/RecommendationService.java:20](https://github.com/ThePhapp/Heart_Link/blob/6703b4f/heartlink/src/main/java/com/example/heartlink/recommendation/RecommendationService.java#L20)

```java
    public RecommendationResponse list(Long userId, int limit) {
        if (limit < 1 || limit > 50) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_LIMIT", "limit must be between 1 and 50");
        }
        if (!userRepository.existsById(userId)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "USER_NOT_FOUND", "User does not exist");
        }
        var profiles = userRepository.findRecommendations(userId, PageRequest.of(0, limit))
                .stream().map(RecommendationResponse.Profile::from).toList();
        return new RecommendationResponse(profiles);
```

#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Cursor Base64 URL v1:rec:userId:afterId, giới hạn độ dài và kiểm canonical encoding/user scope/ID dương. Query u.id > :afterId, LIMIT k+1 để biết còn trang. Cursor không phải token xác thực hay chữ ký bảo mật.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Keyset dùng mốc khóa đã thấy thay vì OFFSET đếm bỏ hàng. Snapshot danh sách không được đóng băng: insert/update đồng thời có thể đổi những mục đủ điều kiện. Không dùng cursor làm quyền truy cập. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/recommendation/RecommendationService.java:37](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/recommendation/RecommendationService.java#L37)

```java
        Long afterId = cursor == null ? null : decodeCursor(userId, cursor);
        if (!userRepository.existsById(userId)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "USER_NOT_FOUND", "User does not exist");
        }

        var page = PageRequest.of(0, limit + 1);
        var rows = afterId == null
                ? userRepository.findRecommendations(userId, page)
                : userRepository.findRecommendationsAfter(userId, afterId, page);
```

**Truy xuất:** [src/test/java/com/example/heartlink/recommendation/RecommendationCursorAndResumeIT.java](heartlink/src/test/java/com/example/heartlink/recommendation/RecommendationCursorAndResumeIT.java) · [docs/T11-Recommendation-Projection-and-Cursor-Contract.md](heartlink/docs/T11-Recommendation-Projection-and-Cursor-Contract.md).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/recommendation/RecommendationService.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/recommendation/RecommendationService.java
```

#### 7. Số liệu trước/sau và giới hạn

[MEASURED] T25 resume Phase 2 p95 17,69 ms, 793,94 RPS. So proxy Phase 1 cold 30,97 ms giảm 42,9%; Phase 1 không có API resume tương đương. Không gọi đây là cùng request được tăng tốc.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Gọi H là số ứng viên đầu đã loại và k là page size. Cold có thể cần O(H+k) ứng viên với các lần dò B-tree; resume seek giảm phần quét lặp nhưng vẫn phụ thuộc mật độ unseen sau cursor. Không được kết luận toàn bộ query O(1).

#### 9. Kiến thức cần học

[THEORETICAL] Keyset dùng mốc khóa đã thấy thay vì OFFSET đếm bỏ hàng. Snapshot danh sách không được đóng băng: insert/update đồng thời có thể đổi những mục đủ điều kiện. Không dùng cursor làm quyền truy cập. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là thiếu cursor tiếp tục recommendation. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-03. Chúng tôi dùng giải pháp Cursor Base64 URL v1:rec:userId:afterId, giới hạn độ dài và kiểm canonical encoding/user scope/ID dương. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Sửa cursor sang user khác được không?

**Trả lời:** Decoder kiểm user scope, nhưng Base64 không chống sửa mã chủ ý. Quyền vẫn do JWT và query userId server quyết định; cursor chỉ là mốc duyệt.

**Kết luận/bài học ISSUE-03:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-04"></a>
### 3.4. ISSUE-04 — Match list nạp hai User và còn OFFSET/COUNT

#### 1. Nhận diện và phạm vi

**Nhóm:** Database. **Mức độ:** Medium. **Trạng thái:** Một phần trong scope đã nêu. Module đối chiếu: `match/MatchService.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] Phase 1 listActive dùng join fetch hai User rồi mới map đối tác, kèm truy vấn count. Có dữ liệu nội bộ dư; OFFSET sâu và count theo user vẫn tăng chi phí.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

Phase 1 listActive dùng join fetch hai User rồi mới map đối tác, kèm truy vấn count. Có dữ liệu nội bộ dư; OFFSET sâu và count theo user vẫn tăng chi phí. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[heartlink/src/main/java/com/example/heartlink/match/MatchService.java:55](https://github.com/ThePhapp/Heart_Link/blob/6703b4fe7c33d319a0eb9154033e9719d3e48974/heartlink/src/main/java/com/example/heartlink/match/MatchService.java#L55)

```java
    public MatchPageResponse listActive(Long userId, int limit, long offset) {
        requireUser(userId);
        if (offset > Integer.MAX_VALUE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_OFFSET", "offset is too large");
        }
        var matches = entityManager.createQuery("""
                        select m from Match m
                        join fetch m.userA
                        join fetch m.userB
```



#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Repository dùng truy vấn đọc chuyên biệt/projection cho response thay vì full entity, giữ contract page/total. T20 khảo sát biến thể M0/M1/M2 và không suy ra bắt buộc thay tất cả pagination bằng cursor.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] COUNT và OFFSET là chi phí hợp đồng tổng trang. Nếu UI cần nhảy trang chính xác có thể chấp nhận; keyset phù hợp cuộn tiếp. EXPLAIN là số đo query cụ thể, không bao gồm network/serialization. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/match/MatchService.java:53](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/match/MatchService.java#L53)

```java
    public MatchPageResponse listActive(Long userId, int limit, long offset) {
        requireUser(userId);
        if (offset > Integer.MAX_VALUE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_OFFSET", "offset is too large");
        }
        long total = matchRepository.countActiveByUserId(userId);
        if (total == 0 || offset >= total) {
            return new MatchPageResponse(List.of(), limit, offset, total);
        }
```

**Truy xuất:** [src/test/java/com/example/heartlink/match/MatchAndRecommendationReadTuningIT.java](heartlink/src/test/java/com/example/heartlink/match/MatchAndRecommendationReadTuningIT.java) · [docs/T20-Read-Query-Tuning-and-Match-Plan-Audit.md](heartlink/docs/T20-Read-Query-Tuning-and-Match-Plan-Audit.md) · [benchmark/plans/t20_match_audit_summary.csv](heartlink/benchmark/plans/t20_match_audit_summary.csv).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/match/MatchService.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/match/MatchService.java
```

#### 7. Số liệu trước/sau và giới hạn

[MEASURED] T20 có 35 phép đo plan; không có paired HTTP /matches trong T25. Vì vậy không công bố % latency endpoint. N+1 không được xác nhận chỉ vì có JPA; Phase 1 đã join fetch.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Một phần theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Không có phân tích Big O tổng quát đáng tin chỉ từ số dòng code; phải tách số record đọc, độ sâu page, số connection, thời gian chờ và chi phí mỗi request. Xem bảng quy mô lý thuyết chương V.

#### 9. Kiến thức cần học

[THEORETICAL] COUNT và OFFSET là chi phí hợp đồng tổng trang. Nếu UI cần nhảy trang chính xác có thể chấp nhận; keyset phù hợp cuộn tiếp. EXPLAIN là số đo query cụ thể, không bao gồm network/serialization. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là match list nạp hai user và còn offset/count. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-04. Chúng tôi dùng giải pháp Repository dùng truy vấn đọc chuyên biệt/projection cho response thay vì full entity, giữ contract page/total. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là một phần trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Có phải đã sửa N+1 không?

**Trả lời:** Không có bằng chứng N+1 ở luồng baseline này. Vấn đề đã thấy là full entity/join và count/offset, phải gọi đúng tên.

**Kết luận/bài học ISSUE-04:** đã cải thiện một phần đường xử lý, nhưng hợp đồng hoặc giới hạn còn lại cần task riêng.

<a id="issue-05"></a>
### 3.5. ISSUE-05 — Retry swipe không trả lại snapshot phản hồi

#### 1. Nhận diện và phạm vi

**Nhóm:** Reliability. **Mức độ:** High. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `swipe/IdempotentSwipeService.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] Unique pair đã ngăn swipe trùng. Tuy nhiên response mất sau commit khiến retry nhận ALREADY_SWIPED 409; client không biết kết quả match ban đầu. At-most-once dữ liệu chưa đủ cho replay API.

[THEORETICAL] Tình huống minh họa: điện thoại mất response sau commit rồi gửi lại cùng ý định; cần phân biệt request retry với hành động mới.

#### 3. Root Cause — cơ chế gốc

Unique pair đã ngăn swipe trùng. Tuy nhiên response mất sau commit khiến retry nhận ALREADY_SWIPED 409; client không biết kết quả match ban đầu. At-most-once dữ liệu chưa đủ cho replay API. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[VERIFIED] [heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java:48](https://github.com/ThePhapp/Heart_Link/blob/6703b4f/heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java#L48)

```java
        if (swipes.existsBySwiperIdAndTargetId(userId, targetId)) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_SWIPED", "You have already swiped this user");
        }
        SwipeAction action = "like".equals(request.action()) ? SwipeAction.LIKE : SwipeAction.PASS;
        Swipe swipe = swipes.saveAndFlush(Swipe.builder().swiper(swiper).target(target).action(action).build());

        SwipeResponse.MatchInfo matchInfo = null;
        if (action == SwipeAction.LIKE
                && swipes.existsBySwiperIdAndTargetIdAndAction(targetId, userId, SwipeAction.LIKE)) {
            Match match = matches.createForMutualLike(first, second);
```

#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] V3 thêm PK user/route/key, fingerprint SHA-256 và snapshot status/body. Reserve, swipe, ghi response cùng transaction; cùng key khác body trả 409. FK DEFERRABLE tránh thay đổi thứ tự khóa user trong reservation.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Idempotency key cần scope user và route; cache ngoài transaction có thể để response và dữ liệu lệch nhau. Hết TTL, guarantee replay kết thúc; unique swipe vẫn ngăn bản ghi trùng. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/swipe/IdempotentSwipeService.java:53](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/swipe/IdempotentSwipeService.java#L53)

```java
        if (tryReserve(userId, key, fingerprint)) {
            // The idempotency row is already locked when SwipeService acquires the pair lock.
            String body = json.writeValueAsString(swipes.swipe(userId, request));
            int status = HttpStatus.CREATED.value();
            reservations.saveSnapshot(userId, ROUTE, key, status, body);
            return new Reply(status, body);
        }

        var snapshot = reservations.findSnapshot(userId, ROUTE, key)
```

**Truy xuất:** [src/test/java/com/example/heartlink/swipe/SwipeIdempotencyIT.java](heartlink/src/test/java/com/example/heartlink/swipe/SwipeIdempotencyIT.java) · [src/test/java/com/example/heartlink/swipe/SwipeIdempotentReplayIT.java](heartlink/src/test/java/com/example/heartlink/swipe/SwipeIdempotentReplayIT.java) · [docs/T18-Mixed-Chat-Capacity-Report.md](heartlink/docs/T18-Mixed-Chat-Capacity-Report.md).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/swipe/IdempotentSwipeService.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/swipe/IdempotentSwipeService.java
```

#### 7. Số liệu trước/sau và giới hạn

[VERIFIED] Không có % latency riêng. T17 ba lượt: 2.000 swipe, 1.000 match, 2.000 notification, 2.000 key; missing/duplicate/orphan bằng 0 theo báo cáo T18. Không tuyên bố exactly-once mạng vô hạn.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Không có phân tích Big O tổng quát đáng tin chỉ từ số dòng code; phải tách số record đọc, độ sâu page, số connection, thời gian chờ và chi phí mỗi request. Xem bảng quy mô lý thuyết chương V.

#### 9. Kiến thức cần học

[THEORETICAL] Idempotency key cần scope user và route; cache ngoài transaction có thể để response và dữ liệu lệch nhau. Hết TTL, guarantee replay kết thúc; unique swipe vẫn ngăn bản ghi trùng. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là retry swipe không trả lại snapshot phản hồi. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-05. Chúng tôi dùng giải pháp V3 thêm PK user/route/key, fingerprint SHA-256 và snapshot status/body. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Key tồn tại bao lâu?

**Trả lời:** TTL mặc định 24h trong chính sách retention. Replay sau thời hạn lưu không được bảo đảm trả snapshot cũ; cần client hiểu cửa sổ retry.

**Kết luận/bài học ISSUE-05:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-06"></a>
### 3.6. ISSUE-06 — Không có quota theo user/route

#### 1. Nhận diện và phạm vi

**Nhóm:** Security. **Mức độ:** High. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `common/traffic/TokenBucketRegistry.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] Không thấy rate-limit interceptor trong baseline. JWT hợp lệ không giới hạn tốc độ một user; auth ẩn danh cần bảo vệ theo địa chỉ đáng tin. Đây là rủi ro tải, chưa có chứng cứ tấn công thật.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

Không thấy rate-limit interceptor trong baseline. JWT hợp lệ không giới hạn tốc độ một user; auth ẩn danh cần bảo vệ theo địa chỉ đáng tin. Đây là rủi ro tải, chưa có chứng cứ tấn công thật. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java:43](https://github.com/ThePhapp/Heart_Link/blob/6703b4fe7c33d319a0eb9154033e9719d3e48974/heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java#L43)

```java
        User first = lockUser(Math.min(userId, targetId), userId);
        User second = lockUser(Math.max(userId, targetId), userId);
        User swiper = first.getId().equals(userId) ? first : second;
        User target = first.getId().equals(targetId) ? first : second;

        if (swipes.existsBySwiperIdAndTargetId(userId, targetId)) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_SWIPED", "You have already swiped this user");
        }
        SwipeAction action = "like".equals(request.action()) ? SwipeAction.LIKE : SwipeAction.PASS;
```



#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Token bucket trong registry có giới hạn số entry, cleanup và chia khóa theo route/user hoặc auth IP; xử lý proxy tin cậy; trả 429/Retry-After. Token tích lũy theo thời gian, mỗi request tiêu token.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Rate limit giới hạn tốc độ trung bình/burst, không giới hạn số request đồng thời đang giữ DB. Không tin mọi X-Forwarded-For. Registry local không cộng quota giữa nhiều instance. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/common/traffic/TokenBucketRegistry.java:9](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/common/traffic/TokenBucketRegistry.java#L9)

```java
public final class TokenBucketRegistry {
    private final ConcurrentHashMap<Key, Bucket> buckets = new ConcurrentHashMap<>();
    private final Object admissionLock = new Object();
    private final int maximumEntries;
    private final Duration idleTtl;

    public TokenBucketRegistry(int maximumEntries, Duration idleTtl) {
        if (maximumEntries < 1) {
            throw new IllegalArgumentException("maximumEntries must be positive");
```

**Truy xuất:** [src/test/java/com/example/heartlink/common/traffic/RateLimitIT.java](heartlink/src/test/java/com/example/heartlink/common/traffic/RateLimitIT.java) · [src/test/java/com/example/heartlink/common/traffic/ClientIpResolverTests.java](heartlink/src/test/java/com/example/heartlink/common/traffic/ClientIpResolverTests.java) · [docs/T15-Rate-Limit-Operations.md](heartlink/docs/T15-Rate-Limit-Operations.md).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/common/traffic/TokenBucketRegistry.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/common/traffic/TokenBucketRegistry.java
```

#### 7. Số liệu trước/sau và giới hạn

[MEASURED] RateLimitIT kiểm quota. T25 và bổ sung tắt limiter cả hai phía nên không dùng các RPS đó để khẳng định chi phí/quota production.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Token bucket update một key có thể O(1) trung bình; cleanup và registry contention là phần riêng, không hứa mọi thao tác constant time.

#### 9. Kiến thức cần học

[THEORETICAL] Rate limit giới hạn tốc độ trung bình/burst, không giới hạn số request đồng thời đang giữ DB. Không tin mọi X-Forwarded-For. Registry local không cộng quota giữa nhiều instance. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là không có quota theo user/route. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-06. Chúng tôi dùng giải pháp Token bucket trong registry có giới hạn số entry, cleanup và chia khóa theo route/user hoặc auth IP; xử lý proxy tin cậy; trả 429/Retry-After. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Sao chưa dùng Redis?

**Trả lời:** Scope một instance và nguồn lực bốn người. Redis có giá trị khi cần quota toàn cụm; hiện chưa có phép đo chứng minh chi phí triển khai đó cần thiết.

**Kết luận/bài học ISSUE-06:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-07"></a>
### 3.7. ISSUE-07 — Swipe làm cạn tài nguyên phục vụ read

#### 1. Nhận diện và phạm vi

**Nhóm:** Concurrency. **Mức độ:** High. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `common/traffic/SwipeAdmissionGate.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] Transaction/DB lock có thể chờ trong khi đã chiếm connection. Khi mọi request được nhận, writer có thể làm reader phải chờ pool. Baseline không có admission gate trước transaction.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

Transaction/DB lock có thể chờ trong khi đã chiếm connection. Khi mọi request được nhận, writer có thể làm reader phải chờ pool. Baseline không có admission gate trước transaction. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java:43](https://github.com/ThePhapp/Heart_Link/blob/6703b4fe7c33d319a0eb9154033e9719d3e48974/heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java#L43)

```java
        User first = lockUser(Math.min(userId, targetId), userId);
        User second = lockUser(Math.max(userId, targetId), userId);
        User swiper = first.getId().equals(userId) ? first : second;
        User target = first.getId().equals(targetId) ? first : second;

        if (swipes.existsBySwiperIdAndTargetId(userId, targetId)) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_SWIPED", "You have already swiped this user");
        }
        SwipeAction action = "like".equals(request.action()) ? SwipeAction.LIKE : SwipeAction.PASS;
```



#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Interceptor nhận permit trước service/transaction, cap mặc định 8 với pool10, acquire timeout250ms, hàng đợi có giới hạn. Hết chỗ trả 503 mã rõ, finally giải phóng permit; rate quota vẫn là cơ chế riêng.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Bulkhead là dành ngân sách riêng cho nhóm tác vụ. Cần đếm rejected/offered/admitted/successful riêng; throughput thấp do từ chối có chủ đích không tự là lỗi. Cap8 không bảo đảm hai connection luôn rảnh trong mọi truy vấn khác. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/common/traffic/SwipeAdmissionGate.java:12](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/common/traffic/SwipeAdmissionGate.java#L12)

```java
public class SwipeAdmissionGate {
    private final SwipeAdmissionProperties properties;
    private final Semaphore permits;
    private final Semaphore waitingSlots;
    private final long acquireTimeoutNanos;
    private final SwipeAdmissionMetrics metrics;

    public SwipeAdmissionGate(SwipeAdmissionProperties properties, SwipeAdmissionMetrics metrics) {
        if (properties.getMaximumInFlight() < 1) {
```

**Truy xuất:** [src/test/java/com/example/heartlink/common/traffic/SwipeAdmissionIT.java](heartlink/src/test/java/com/example/heartlink/common/traffic/SwipeAdmissionIT.java) · [docs/T16-Swipe-Admission-Runbook.md](heartlink/docs/T16-Swipe-Admission-Runbook.md) · [benchmark/plans/t18_capacity_summary.json](heartlink/benchmark/plans/t18_capacity_summary.json).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/common/traffic/SwipeAdmissionGate.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/common/traffic/SwipeAdmissionGate.java
```

#### 7. Số liệu trước/sau và giới hạn

[MEASURED] T18 cap8: 64,80–65,61 successful RPS trong workload trigger delay65ms, 123–127 reject, Hikari pending max0; 24 chat và24 profile read/lượt đều200. Không so RPS này với T25 vì workload khác.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Không có phân tích Big O tổng quát đáng tin chỉ từ số dòng code; phải tách số record đọc, độ sâu page, số connection, thời gian chờ và chi phí mỗi request. Xem bảng quy mô lý thuyết chương V.

#### 9. Kiến thức cần học

[THEORETICAL] Bulkhead là dành ngân sách riêng cho nhóm tác vụ. Cần đếm rejected/offered/admitted/successful riêng; throughput thấp do từ chối có chủ đích không tự là lỗi. Cap8 không bảo đảm hai connection luôn rảnh trong mọi truy vấn khác. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là swipe làm cạn tài nguyên phục vụ read. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-07. Chúng tôi dùng giải pháp Interceptor nhận permit trước service/transaction, cap mặc định 8 với pool10, acquire timeout250ms, hàng đợi có giới hạn. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Vì sao không tăng pool thật lớn?

**Trả lời:** Tăng connection có thể dồn quá nhiều việc vào PostgreSQL. Admission bảo vệ trước điểm nghẽn; cap phải đo theo CPU/lock/reader SLO thay vì suy từ số user.

**Kết luận/bài học ISSUE-07:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-08"></a>
### 3.8. ISSUE-08 — Chat phụ thuộc polling, thiếu hint và phục hồi rõ

#### 1. Nhận diện và phạm vi

**Nhóm:** API. **Mức độ:** Medium. **Trạng thái:** Một phần trong scope đã nêu. Module đối chiếu: `chat/ChatService.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] ChatService baseline lưu tin nhưng không phát MessageCreated. Client phải hỏi REST liên tục dù không có tin; có độ trễ bằng chu kỳ poll. Baseline đã khóa match khi send và kiểm participant, không phải Phase 2 mới bổ sung toàn bộ authorization.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

ChatService baseline lưu tin nhưng không phát MessageCreated. Client phải hỏi REST liên tục dù không có tin; có độ trễ bằng chu kỳ poll. Baseline đã khóa match khi send và kiểm participant, không phải Phase 2 mới bổ sung toàn bộ authorization. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[heartlink/src/main/java/com/example/heartlink/chat/ChatService.java:37](https://github.com/ThePhapp/Heart_Link/blob/6703b4fe7c33d319a0eb9154033e9719d3e48974/heartlink/src/main/java/com/example/heartlink/chat/ChatService.java#L37)

```java
        var message = messages.saveAndFlush(Message.builder().match(match).sender(sender)
                .content(request.content()).createdAt(clock.instant()).build());
        return MessageResponse.from(message);
    }

    @Transactional(readOnly = true)
    public MessagePageResponse list(Long userId, Long matchId, int limit, Long before) {
        if (limit < 1 || limit > 50 || (before != null && before < 1)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Invalid limit or before cursor");
```



#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Lưu message rồi phát domain event; listener sau commit gửi hint message_created tới participant. REST after cursor, has_more, next_after là đường catch-up; nội dung vẫn đọc bằng REST có kiểm quyền. Frontend static hiện chưa chuyển sang SSE.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] SSE hint không phải durable message queue. Có thể mất hint khi offline; DB giữ sự thật. Cursor ID phục hồi cần phân biệt after tiến tới và before đọc lịch sử, không dùng timestamp làm khóa duy nhất. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/chat/ChatService.java:43](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/chat/ChatService.java#L43)

```java
        events.publish(new MessageCreated(matchId, message.getId(), match.getUserA().getId(), match.getUserB().getId()));
        return MessageResponse.from(message);
    }

    @Transactional(readOnly = true)
    public MessagePageResponse list(Long userId, Long matchId, int limit, Long before, Long after) {
        if (limit < 1 || limit > 50 || (before != null && before < 1) || (after != null && after < 0)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Invalid limit or message cursor");
        }
```

**Truy xuất:** [src/test/java/com/example/heartlink/chat/MessageCreatedStreamIT.java](heartlink/src/test/java/com/example/heartlink/chat/MessageCreatedStreamIT.java) · [src/test/java/com/example/heartlink/chat/MatchChatHttpFlowIT.java](heartlink/src/test/java/com/example/heartlink/chat/MatchChatHttpFlowIT.java) · [docs/chat.md](heartlink/docs/chat.md).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/chat/ChatService.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/chat/ChatService.java
```

#### 7. Số liệu trước/sau và giới hạn

[MEASURED] T25 20 kết nối: mỗi lượt idle REST80→0, ba lượt nhận10/10 hint; p95 hint79,74/33,07/31,14ms. Không gồm REST fetch sau hint; không chứng minh giảm100% tổng request thực tế.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Một phần theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Giới hạn C connection, Q pending/connection, W writer làm số frame pending O(CQ), worker O(W). Payload lớn hoặc task đang send vẫn cần tính riêng; bound số frame chưa phải bound byte tuyệt đối.

#### 9. Kiến thức cần học

[THEORETICAL] SSE hint không phải durable message queue. Có thể mất hint khi offline; DB giữ sự thật. Cursor ID phục hồi cần phân biệt after tiến tới và before đọc lịch sử, không dùng timestamp làm khóa duy nhất. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là chat phụ thuộc polling, thiếu hint và phục hồi rõ. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-08. Chúng tôi dùng giải pháp Lưu message rồi phát domain event; listener sau commit gửi hint message_created tới participant. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là một phần trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Vì sao không WebSocket?

**Trả lời:** Luồng cần server→client một chiều; gửi message vẫn POST. SSE giảm giao thức tự quản, nhưng nhiều instance/fanout lớn cần thiết kế khác.

**Kết luận/bài học ISSUE-08:** đã cải thiện một phần đường xử lý, nhưng hợp đồng hoặc giới hạn còn lại cần task riêng.

<a id="issue-09"></a>
### 3.9. ISSUE-09 — SSE gửi đồng bộ và thiếu giới hạn tài nguyên

#### 1. Nhận diện và phạm vi

**Nhóm:** Reliability. **Mức độ:** High. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `notification/NotificationStream.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] Baseline sau-commit gọi send từng connection trực tiếp; map client không có tổng cap/per-user cap. Client chậm có thể kéo dài dispatch/heartbeat; không có bằng chứng baseline đã làm heap tràn thật.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

Baseline sau-commit gọi send từng connection trực tiếp; map client không có tổng cap/per-user cap. Client chậm có thể kéo dài dispatch/heartbeat; không có bằng chứng baseline đã làm heap tràn thật. [THEORETICAL] Sai đơn vị đo làm validation và thư viện mã hóa bất đồng hợp đồng.

#### 4. Bằng chứng Before

[heartlink/src/main/java/com/example/heartlink/notification/NotificationStream.java:55](https://github.com/ThePhapp/Heart_Link/blob/6703b4fe7c33d319a0eb9154033e9719d3e48974/heartlink/src/main/java/com/example/heartlink/notification/NotificationStream.java#L55)

```java
    @TransactionalEventListener
    public void onNotificationsCreated(NotificationsCreated event) {
        for (var delivery : event.deliveries()) {
            var clients = connections.get(delivery.userId());
            if (clients == null) {
                continue;
            }
            var notification = delivery.notification();
            var payload = new MatchEvent(notification.id(), notification.matchId());
```



#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] UserEventStream port, bounded executor và queue mỗi connection; cap mặc định256 toàn cục,3/user,4 writer,16 pending/connection. Heartbeat coalescing, overflow đóng kết nối, cleanup callback/lifecycle; sau commit chỉ enqueue.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Bounded queue chuyển quá tải thành hành vi rõ ràng thay vì bộ nhớ tăng vô hạn. Executor bounded vẫn có thể bị writer chậm chiếm thread; reconnect cần backoff/REST recovery. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/notification/NotificationStream.java:62](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/notification/NotificationStream.java#L62)

```java
        writers = new ThreadPoolExecutor(workers, workers, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(limits.maximumConnections()), Thread.ofPlatform().daemon()
                .name("heartlink-sse-", 0).factory(), new ThreadPoolExecutor.AbortPolicy());
        Gauge.builder("heartlink.sse.connections", this, NotificationStream::activeConnections).register(registry);
        Gauge.builder("heartlink.sse.dispatch.active", writers, ThreadPoolExecutor::getActiveCount).register(registry);
        Gauge.builder("heartlink.sse.dispatch.threads", writers, ThreadPoolExecutor::getPoolSize).register(registry);
        Gauge.builder("heartlink.sse.dispatch.queued", writers, pool -> pool.getQueue().size()).register(registry);
    }

```

**Truy xuất:** [src/test/java/com/example/heartlink/notification/NotificationStreamLifecycleIT.java](heartlink/src/test/java/com/example/heartlink/notification/NotificationStreamLifecycleIT.java) · [src/test/java/com/example/heartlink/notification/NotificationStreamTests.java](heartlink/src/test/java/com/example/heartlink/notification/NotificationStreamTests.java) · [docs/T24-SSE-Lifecycle-Report.md](heartlink/docs/T24-SSE-Lifecycle-Report.md).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/notification/NotificationStream.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/notification/NotificationStream.java
```

#### 7. Số liệu trước/sau và giới hạn

[VERIFIED] T24 xác nhận queue/connection gauge về0 trong fixture, slow reader/expiry/shutdown. Không có chứng minh capacity1.000 SSE hay CPU idle ở production.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Đếm UTF-8 là O(L) theo chiều dài mật khẩu; ngưỡng72 byte chặn trước BCrypt. Không suy thời gian hash từ Big O của validation.

#### 9. Kiến thức cần học

[THEORETICAL] Bounded queue chuyển quá tải thành hành vi rõ ràng thay vì bộ nhớ tăng vô hạn. Executor bounded vẫn có thể bị writer chậm chiếm thread; reconnect cần backoff/REST recovery. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là sse gửi đồng bộ và thiếu giới hạn tài nguyên. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-09. Chúng tôi dùng giải pháp UserEventStream port, bounded executor và queue mỗi connection; cap mặc định256 toàn cục,3/user,4 writer,16 pending/connection. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Async có làm mất tính nhất quán không?

**Trả lời:** Message/notification vẫn commit đồng bộ trong DB. Hint được phép mất; client phục hồi REST. Không dùng queue trong RAM làm nguồn dữ liệu nghiệp vụ.

**Kết luận/bài học ISSUE-09:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-10"></a>
### 3.10. ISSUE-10 — BCrypt giới hạn byte nhưng validation đếm ký tự

#### 1. Nhận diện và phạm vi

**Nhóm:** Security. **Mức độ:** High. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `auth/dto/RegisterRequest.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] @Size(max=72) đếm UTF-16 length, không phải byte UTF-8. 30 ký tự ba byte là90 byte dù30<72; có thể vượt giới hạn encoder. Không mặc định encoder đang dùng âm thầm cắt mật khẩu.

[THEORETICAL] Tình huống minh họa: đăng ký thất bại vì constraint không phải email nhưng UI lại báo đổi email, làm người dùng thử mãi không đúng nguyên nhân.

#### 3. Root Cause — cơ chế gốc

@Size(max=72) đếm UTF-16 length, không phải byte UTF-8. 30 ký tự ba byte là90 byte dù30<72; có thể vượt giới hạn encoder. Không mặc định encoder đang dùng âm thầm cắt mật khẩu. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[heartlink/src/main/java/com/example/heartlink/auth/dto/RegisterRequest.java:8](https://github.com/ThePhapp/Heart_Link/blob/6703b4fe7c33d319a0eb9154033e9719d3e48974/heartlink/src/main/java/com/example/heartlink/auth/dto/RegisterRequest.java#L8)

```java
public record RegisterRequest(@NotBlank @Email @Size(max = 255) String email,
                              @NotBlank @Size(min = 6, max = 72) String password,
                              @NotBlank @Size(max = 100) String name,
                              @Size(max = 500) String bio) {
    /** Trim the email before validation so surrounding whitespace is not rejected by {@code @Email}. */
    public RegisterRequest {
        email = email == null ? null : email.trim();
    }
}
```



#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] @MaxUtf8Bytes(72), guard ở service cho lời gọi ngoài MVC, phân loại validation/login lỗi, DTO toString che password. Giữ BCrypt, không tự truncate/prehash để tránh thay semantics.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Ký tự, code point, code unit và byte là bốn đơn vị khác nhau. Cần đo đúng đơn vị giới hạn thư viện; không dùng số ký tự hiển thị làm giới hạn byte. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/auth/dto/RegisterRequest.java:12](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/auth/dto/RegisterRequest.java#L12)

```java
public record RegisterRequest(@NotBlank @Email @Size(max = 255) String email,
                              @NotBlank @Size(min = 6) @MaxUtf8Bytes(72) String password,
                              @NotBlank @Size(max = 100) String name,
                              @Size(max = 500) String bio) {
    /** Trim the email before validation so surrounding whitespace is not rejected by {@code @Email}. */
    public RegisterRequest {
        email = email == null ? null : email.trim();
    }

```

**Truy xuất:** [src/test/java/com/example/heartlink/auth/AuthUnicodeAndIntegrityIT.java](heartlink/src/test/java/com/example/heartlink/auth/AuthUnicodeAndIntegrityIT.java) · [src/test/java/com/example/heartlink/auth/validation/MaxUtf8BytesValidatorTests.java](heartlink/src/test/java/com/example/heartlink/auth/validation/MaxUtf8BytesValidatorTests.java).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/auth/dto/RegisterRequest.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/auth/dto/RegisterRequest.java
```

#### 7. Số liệu trước/sau và giới hạn

[VERIFIED] AuthUnicodeAndIntegrityIT và MaxUtf8BytesValidatorTests kiểm72/73byte, Unicode và login. Không có dữ liệu thời gian BCrypt trước/sau để công bố % nhanh hơn.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Không có phân tích Big O tổng quát đáng tin chỉ từ số dòng code; phải tách số record đọc, độ sâu page, số connection, thời gian chờ và chi phí mỗi request. Xem bảng quy mô lý thuyết chương V.

#### 9. Kiến thức cần học

[THEORETICAL] Ký tự, code point, code unit và byte là bốn đơn vị khác nhau. Cần đo đúng đơn vị giới hạn thư viện; không dùng số ký tự hiển thị làm giới hạn byte. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là bcrypt giới hạn byte nhưng validation đếm ký tự. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-10. Chúng tôi dùng giải pháp @MaxUtf8Bytes(72), guard ở service cho lời gọi ngoài MVC, phân loại validation/login lỗi, DTO toString che password. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Sao không chuyển ngay Argon2?

**Trả lời:** Đó là thay đổi chính sách hash/migration tài khoản. Sửa validation phù hợp encoder hiện tại giải quyết lỗi xác định với phạm vi nhỏ hơn.

**Kết luận/bài học ISSUE-10:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-11"></a>
### 3.11. ISSUE-11 — Mọi lỗi integrity đăng ký bị báo email trùng

#### 1. Nhận diện và phạm vi

**Nhóm:** API. **Mức độ:** Medium. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `auth/AuthService.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] AuthService baseline catch mọi DataIntegrityViolationException rồi trả EMAIL_TAKEN. Vi phạm constraint khác bị che nguyên nhân, làm client hiểu nhầm và gây khó điều tra.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

AuthService baseline catch mọi DataIntegrityViolationException rồi trả EMAIL_TAKEN. Vi phạm constraint khác bị che nguyên nhân, làm client hiểu nhầm và gây khó điều tra. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[VERIFIED] [heartlink/src/main/resources/application.properties:12](https://github.com/ThePhapp/Heart_Link/blob/6703b4f/heartlink/src/main/resources/application.properties#L12)

```properties
app.jwt.secret=${JWT_SECRET:heartlink-dev-secret-change-me-please-32b}
app.jwt.expires-in=3600
app.jwt.refresh-expires-in=604800
```

#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Chỉ map constraint email đã biết (uq_users_email/users_email_key); duyệt cause metadata phù hợp, lỗi khác tiếp tục đến handler. Giữ unique DB làm phân xử race, không chỉ dựa existsByEmail.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Precheck phục vụ UX nhưng không khóa điều kiện tới commit. Error mapping phải dựa constraint/SQLSTATE có ngữ nghĩa, tránh bắt quá rộng hoặc lộ SQL cho người dùng. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/auth/AuthService.java:77](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/auth/AuthService.java#L77)

```java
        } catch (DataIntegrityViolationException exception) {
            if (isEmailUniqueViolation(exception)) {
                // Lost a race with a concurrent registration of the same email.
                throw emailTaken();
            }
            throw exception;
        }
    }

```

**Truy xuất:** [src/test/java/com/example/heartlink/auth/AuthUnicodeAndIntegrityIT.java](heartlink/src/test/java/com/example/heartlink/auth/AuthUnicodeAndIntegrityIT.java) · [src/test/java/com/example/heartlink/auth/AuthServiceTests.java](heartlink/src/test/java/com/example/heartlink/auth/AuthServiceTests.java).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/auth/AuthService.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/auth/AuthService.java
```

#### 7. Số liệu trước/sau và giới hạn

[VERIFIED] Test HTTP/DB xác nhận duplicate/concurrent register và non-email integrity. Không có incident rate lịch sử để tính giảm lỗi bao nhiêu phần trăm.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Không có phân tích Big O tổng quát đáng tin chỉ từ số dòng code; phải tách số record đọc, độ sâu page, số connection, thời gian chờ và chi phí mỗi request. Xem bảng quy mô lý thuyết chương V.

#### 9. Kiến thức cần học

[THEORETICAL] Precheck phục vụ UX nhưng không khóa điều kiện tới commit. Error mapping phải dựa constraint/SQLSTATE có ngữ nghĩa, tránh bắt quá rộng hoặc lộ SQL cho người dùng. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là mọi lỗi integrity đăng ký bị báo email trùng. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-11. Chúng tôi dùng giải pháp Chỉ map constraint email đã biết (uq_users_email/users_email_key); duyệt cause metadata phù hợp, lỗi khác tiếp tục đến handler. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** existsByEmail đủ chưa?

**Trả lời:** Hai transaction đều có thể thấy chưa tồn tại. Unique constraint mới là trọng tài cuối; HTTP409 chỉ đúng khi thực sự vi phạm email.

**Kết luận/bài học ISSUE-11:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-12"></a>
### 3.12. ISSUE-12 — Secret mặc định và cấu hình môi trường yếu

#### 1. Nhận diện và phạm vi

**Nhóm:** Security. **Mức độ:** High. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `common/security/JwtProperties.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] application.properties baseline chứa DB password và JWT fallback dev. Nếu cấu hình bị thiếu ở môi trường vận hành, ứng dụng có thể dùng khóa công khai. Đây là đường rủi ro đã thấy trong code, không phải chứng cứ JWT đã bị giả mạo.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

application.properties baseline chứa DB password và JWT fallback dev. Nếu cấu hình bị thiếu ở môi trường vận hành, ứng dụng có thể dùng khóa công khai. Đây là đường rủi ro đã thấy trong code, không phải chứng cứ JWT đã bị giả mạo. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[VERIFIED] [heartlink/src/main/resources/application.properties:7](https://github.com/ThePhapp/Heart_Link/blob/6703b4f/heartlink/src/main/resources/application.properties#L7)

```properties
spring.jpa.hibernate.ddl-auto=update
spring.jpa.open-in-view=false


# JWT (dev defaults - override JWT_SECRET outside local dev; must be >= 32 bytes)
app.jwt.secret=${JWT_SECRET:heartlink-dev-secret-change-me-please-32b}
app.jwt.expires-in=3600
app.jwt.refresh-expires-in=604800
```

#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] JWT >=32 UTF-8byte và thời hạn dương, release bắt buộc secrets, profile guard/seed guard; Docker non-root và file-mounted credentials. Không đưa giá trị secret vào báo cáo.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Fail-fast biến thiếu cấu hình thành lỗi triển khai sớm. Secret dài không bảo đảm entropy nếu người dùng chọn chuỗi dễ đoán; cần nguồn ngẫu nhiên và rotation vận hành. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/common/security/JwtProperties.java:15](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/common/security/JwtProperties.java#L15)

```java
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException("app.jwt.secret must contain at least 32 UTF-8 bytes");
        }
        if (expiresIn <= 0 || refreshExpiresIn <= 0) {
            throw new IllegalArgumentException("JWT expiration values must be positive");
        }
    }
}
```

**Truy xuất:** [src/test/java/com/example/heartlink/common/security/JwtPropertiesTests.java](heartlink/src/test/java/com/example/heartlink/common/security/JwtPropertiesTests.java) · [docs/T06-Secure-Config-OpenAPI-Report.md](heartlink/docs/T06-Secure-Config-OpenAPI-Report.md) · [scripts/staging_smoke.py](heartlink/scripts/staging_smoke.py).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/common/security/JwtProperties.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/common/security/JwtProperties.java
```

#### 7. Số liệu trước/sau và giới hạn

[VERIFIED] JwtPropertiesTests và staging missing-secret startup failure. Đo bằng kết quả startup/HTTP, không phải phần trăm security.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Không có phân tích Big O tổng quát đáng tin chỉ từ số dòng code; phải tách số record đọc, độ sâu page, số connection, thời gian chờ và chi phí mỗi request. Xem bảng quy mô lý thuyết chương V.

#### 9. Kiến thức cần học

[THEORETICAL] Fail-fast biến thiếu cấu hình thành lỗi triển khai sớm. Secret dài không bảo đảm entropy nếu người dùng chọn chuỗi dễ đoán; cần nguồn ngẫu nhiên và rotation vận hành. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là secret mặc định và cấu hình môi trường yếu. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-12. Chúng tôi dùng giải pháp JWT >=32 UTF-8byte và thời hạn dương, release bắt buộc secrets, profile guard/seed guard; Docker non-root và file-mounted credentials. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Token refresh Phase 1 có bị lưu plaintext không?

**Trả lời:** Không. Source Phase 1 đã lưu SHA-256 refresh token và rotation có conditional revoke; không được nhận đó là công mới của Phase 2.

**Kết luận/bài học ISSUE-12:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-13"></a>
### 3.13. ISSUE-13 — Schema tự cập nhật và thiếu upgrade contract

#### 1. Nhận diện và phạm vi

**Nhóm:** Database. **Mức độ:** High. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `common/db/SchemaDriftValidator.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] Baseline ddl-auto=update giao Hibernate chỉnh schema lúc startup, không có lịch sử migration có version. Entity validation không đủ bảo đảm FK/CHECK/index, DB cũ có thể khác DB mới.

[THEORETICAL] Tình huống minh họa: nhiều lần login tạo thêm token hết hạn, làm bảng tạm lớn dần dù dữ liệu active ít.

#### 3. Root Cause — cơ chế gốc

Baseline ddl-auto=update giao Hibernate chỉnh schema lúc startup, không có lịch sử migration có version. Entity validation không đủ bảo đảm FK/CHECK/index, DB cũ có thể khác DB mới. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java:43](https://github.com/ThePhapp/Heart_Link/blob/6703b4fe7c33d319a0eb9154033e9719d3e48974/heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java#L43)

```java
        User first = lockUser(Math.min(userId, targetId), userId);
        User second = lockUser(Math.max(userId, targetId), userId);
        User swiper = first.getId().equals(userId) ? first : second;
        User target = first.getId().equals(targetId) ? first : second;

        if (swipes.existsBySwiperIdAndTargetId(userId, targetId)) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_SWIPED", "You have already swiped this user");
        }
        SwipeAction action = "like".equals(request.action()) ? SwipeAction.LIKE : SwipeAction.PASS;
```



#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Flyway V1 baseline6bảng, V2 audit trước thêm CHECK self/canonical, V3 idempotency; ddl-auto=validate và SchemaDriftValidator kiểm metadata. Không baseline mù DB nonempty; không xóa dữ liệu bẩn để migration qua.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Migration và validation là hai lớp khác nhau. Flyway history đúng không đủ khi ai đó sửa index thủ công. Không sửa migration đã áp dụng; thêm version mới. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/common/db/SchemaDriftValidator.java:22](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/common/db/SchemaDriftValidator.java#L22)

```java
public class SchemaDriftValidator {

    public record ColumnSpec(String table, String column, String dataType, Integer maxLength, boolean nullable) {
    }

    public record ForeignKeySpec(String table, String column, String refTable, String refColumn) {
    }

    private static final List<String> EXPECTED_PHASE1_TABLES = List.of(
```

**Truy xuất:** [src/test/java/com/example/heartlink/common/db/DatabaseUpgradeAndDriftIT.java](heartlink/src/test/java/com/example/heartlink/common/db/DatabaseUpgradeAndDriftIT.java) · [src/test/java/com/example/heartlink/common/retention/UpgradeSchemaAndRetentionBoundaryIT.java](heartlink/src/test/java/com/example/heartlink/common/retention/UpgradeSchemaAndRetentionBoundaryIT.java) · [docs/Database-Upgrade-Runbook.md](heartlink/docs/Database-Upgrade-Runbook.md).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/common/db/SchemaDriftValidator.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/common/db/SchemaDriftValidator.java
```

#### 7. Số liệu trước/sau và giới hạn

[VERIFIED] Sau V3:7bảng,40cột,7PK,5UNIQUE,10FK,5 named CHECK và5 index phụ theo contract validator. Upgrade snapshot/fresh/drift tests; không đo downtime production.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Mỗi batch xóa tối đa B hàng, tối đa M batch mỗi bảng/lượt: lượng mutation O(BM). Chi phí tìm hàng phụ thuộc index/plan/bloat; SKIP LOCKED không làm scan luôn O(B).

#### 9. Kiến thức cần học

[THEORETICAL] Migration và validation là hai lớp khác nhau. Flyway history đúng không đủ khi ai đó sửa index thủ công. Không sửa migration đã áp dụng; thêm version mới. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là schema tự cập nhật và thiếu upgrade contract. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-13. Chúng tôi dùng giải pháp Flyway V1 baseline6bảng, V2 audit trước thêm CHECK self/canonical, V3 idempotency; ddl-auto=validate và SchemaDriftValidator kiểm metadata. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Rollback image có rollback schema không?

**Trả lời:** Không. Cùng schema V3 có thể đổi image tương thích; muốn quay schema/dữ liệu phải restore backup phù hợp sang DB mới.

**Kết luận/bài học ISSUE-13:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-14"></a>
### 3.14. ISSUE-14 — Dữ liệu token/key tạm tăng không giới hạn theo thời gian

#### 1. Nhận diện và phạm vi

**Nhóm:** Reliability. **Mức độ:** Medium. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `common/retention/RetentionCleanupRepository.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] Baseline lưu refresh token và revoke nhưng không thấy job retention trong cây source. Phase 2 thêm idempotency nên cũng thêm nhóm dữ liệu tạm phải dọn, tránh phình bảng theo số lần login/retry.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

Baseline lưu refresh token và revoke nhưng không thấy job retention trong cây source. Phase 2 thêm idempotency nên cũng thêm nhóm dữ liệu tạm phải dọn, tránh phình bảng theo số lần login/retry. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[heartlink/src/main/java/com/example/heartlink/auth/AuthService.java:69](https://github.com/ThePhapp/Heart_Link/blob/6703b4fe7c33d319a0eb9154033e9719d3e48974/heartlink/src/main/java/com/example/heartlink/auth/AuthService.java#L69)

```java
        } catch (DataIntegrityViolationException exception) {
            // Lost a race with a concurrent registration of the same email.
            throw emailTaken();
        }
    }

    @Transactional
    public TokenResponse login(LoginRequest request) {
        // Same error for unknown email and wrong password, so emails cannot be enumerated.
```



#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] TTL/cutoff rõ, delete batch500 tối đa10batch/bảng/lượt mặc định; REQUIRES_NEW mỗi batch, SKIP LOCKED, statement/lock timeout và single-flight local. Không xóa user/swipe/match/message/notification.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] DELETE không lập tức trả file disk cho OS; MVCC cần vacuum và có thể còn bloat. SKIP LOCKED có thể bỏ qua hàng đang bận và xử lý lần sau; không thích hợp đọc snapshot nghiệp vụ đầy đủ. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/common/retention/RetentionCleanupRepository.java:48](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/common/retention/RetentionCleanupRepository.java#L48)

```java
                WITH doomed AS (
                    SELECT id
                      FROM refresh_tokens
                     WHERE expires_at < ?
                        OR (revoked_at IS NOT NULL AND revoked_at < ?)
                     ORDER BY id ASC
                     LIMIT ?
                     FOR UPDATE SKIP LOCKED
                )
```

**Truy xuất:** [src/test/java/com/example/heartlink/common/retention/RetentionPropertiesAndCleanupTests.java](heartlink/src/test/java/com/example/heartlink/common/retention/RetentionPropertiesAndCleanupTests.java) · [src/test/java/com/example/heartlink/common/retention/BatchCleanupRetryAndLockBoundIT.java](heartlink/src/test/java/com/example/heartlink/common/retention/BatchCleanupRetryAndLockBoundIT.java) · [docs/T28-Batch-Cleanup-and-Backup-Restore-Runbook.md](heartlink/docs/T28-Batch-Cleanup-and-Backup-Restore-Runbook.md).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/common/retention/RetentionCleanupRepository.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/common/retention/RetentionCleanupRepository.java
```

#### 7. Số liệu trước/sau và giới hạn

[VERIFIED] Boundary và lock/retry tests đạt; không có số đo dung lượng bảng giảm thực tế hay bloat reclaim. Refresh predicate là expires_at<cutoff OR revoked_at<cutoff, không được nói mọi revoked dưới24h đều được giữ nếu đã expired.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Không có phân tích Big O tổng quát đáng tin chỉ từ số dòng code; phải tách số record đọc, độ sâu page, số connection, thời gian chờ và chi phí mỗi request. Xem bảng quy mô lý thuyết chương V.

#### 9. Kiến thức cần học

[THEORETICAL] DELETE không lập tức trả file disk cho OS; MVCC cần vacuum và có thể còn bloat. SKIP LOCKED có thể bỏ qua hàng đang bận và xử lý lần sau; không thích hợp đọc snapshot nghiệp vụ đầy đủ. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là dữ liệu token/key tạm tăng không giới hạn theo thời gian. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-14. Chúng tôi dùng giải pháp TTL/cutoff rõ, delete batch500 tối đa10batch/bảng/lượt mặc định; REQUIRES_NEW mỗi batch, SKIP LOCKED, statement/lock timeout và single-flight local. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Single-flight có bảo vệ cả cluster không?

**Trả lời:** Không, AtomicBoolean local. Một instance là scope hiện tại; nhiều instance cần distributed scheduling/lock hoặc chấp nhận cạnh tranh có kiểm soát.

**Kết luận/bài học ISSUE-14:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-15"></a>
### 3.15. ISSUE-15 — Test DB opt-in và thiếu gate regression bắt buộc

#### 1. Nhận diện và phạm vi

**Nhóm:** Testing/DevOps. **Mức độ:** High. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `swipe/SwipeService.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] Phase1ApiTests bật theo HEARTLINK_DB_TESTS=true; một build mặc định xanh có thể bỏ qua DB API. Có test từ Phase 1, không được nói bắt đầu từ0.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

Phase1ApiTests bật theo HEARTLINK_DB_TESTS=true; một build mặc định xanh có thể bỏ qua DB API. Có test từ Phase 1, không được nói bắt đầu từ0. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[VERIFIED] [heartlink/src/test/java/com/example/heartlink/Phase1ApiTests.java:31](https://github.com/ThePhapp/Heart_Link/blob/6703b4f/heartlink/src/test/java/com/example/heartlink/Phase1ApiTests.java#L31)

```java
@EnabledIfEnvironmentVariable(named = "HEARTLINK_DB_TESTS", matches = "true")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:55432/heartlink_test",
        "spring.datasource.username=postgres", "spring.datasource.password=test",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.jwt.secret=phase1-test-secret-at-least-32-bytes-long"
})
class Phase1ApiTests {
    @Autowired WebApplicationContext context;
    @Autowired JwtAuthFilter filter;
```

#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Failsafe *IT, test DB cố định, fail khi DB thiếu, CI postgres service và kiểm XML cấm skip/lỗi. Acceptance auth/profile/match/chat/SSE, concurrency/faults, Python audit raw/manifest và transport test.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Unit test kiểm logic cô lập, integration kiểm thật DB/transaction, HTTP acceptance kiểm contract. Số lượng test không đo chất lượng; fault rollback và concurrent interleaving mới kiểm các rủi ro quan trọng. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[VERIFIED] [.github/workflows/heartlink-tests.yml:60](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/.github/workflows/heartlink-tests.yml#L60)

```yaml
          reports = glob.glob("target/failsafe-reports/TEST-*.xml")
          if not reports:
              raise SystemExit("Failsafe produced no integration reports")
          suites = [ET.parse(path).getroot() for path in reports]
          tests = sum(int(suite.attrib.get("tests", 0)) for suite in suites)
          skipped = sum(int(suite.attrib.get("skipped", 0)) for suite in suites)
          failures = sum(int(suite.attrib.get("failures", 0)) for suite in suites)
          errors = sum(int(suite.attrib.get("errors", 0)) for suite in suites)
          print(f"Integration tests: {tests}; skipped: {skipped}; failures: {failures}; errors: {errors}")
          if tests < 20 or skipped or failures or errors:
```

**Truy xuất:** [docs/testing.md](heartlink/docs/testing.md) · [.github/workflows/heartlink-tests.yml](.github/workflows/heartlink-tests.yml) · [src/test/java/com/example/heartlink/chat/MatchChatHttpFlowIT.java](heartlink/src/test/java/com/example/heartlink/chat/MatchChatHttpFlowIT.java).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java
```

#### 7. Số liệu trước/sau và giới hạn

[VERIFIED] Source:8→42 file test Java,43→146 @Test; annotation count không bằng executed test. CI đã có78unit+72integration trước report; full verify hiện tại được chạy lại ở chương V. Chưa có JaCoCo coverage%.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Không có phân tích Big O tổng quát đáng tin chỉ từ số dòng code; phải tách số record đọc, độ sâu page, số connection, thời gian chờ và chi phí mỗi request. Xem bảng quy mô lý thuyết chương V.

#### 9. Kiến thức cần học

[THEORETICAL] Unit test kiểm logic cô lập, integration kiểm thật DB/transaction, HTTP acceptance kiểm contract. Số lượng test không đo chất lượng; fault rollback và concurrent interleaving mới kiểm các rủi ro quan trọng. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là test db opt-in và thiếu gate regression bắt buộc. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-15. Chúng tôi dùng giải pháp Failsafe *IT, test DB cố định, fail khi DB thiếu, CI postgres service và kiểm XML cấm skip/lỗi. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Có thể tuyên bố coverage100% không?

**Trả lời:** Không. Pass100% test đã chạy không có nghĩa coverage100% statement/branch hay không còn bug.

**Kết luận/bài học ISSUE-15:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-16"></a>
### 3.16. ISSUE-16 — Thiếu bằng chứng deploy và phục hồi có thể kiểm lại

#### 1. Nhận diện và phạm vi

**Nhóm:** Testing/DevOps. **Mức độ:** High. **Trạng thái:** Một phần trong scope đã nêu. Module đối chiếu: `common/db/SchemaDriftValidator.java` và các nguồn chuyên biệt dưới đây.

#### 2. Hiện trạng và tình huống

[VERIFIED] Baseline không có pipeline tương đương T31/T32 để build image gắn revision, kiểm readiness khi DB outage, backup/restore và xác nhận HTTP sau restore. Việc có Dockerfile không đồng nghĩa đã thử disaster recovery.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

Baseline không có pipeline tương đương T31/T32 để build image gắn revision, kiểm readiness khi DB outage, backup/restore và xác nhận HTTP sau restore. Việc có Dockerfile không đồng nghĩa đã thử disaster recovery. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java:43](https://github.com/ThePhapp/Heart_Link/blob/6703b4fe7c33d319a0eb9154033e9719d3e48974/heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java#L43)

```java
        User first = lockUser(Math.min(userId, targetId), userId);
        User second = lockUser(Math.max(userId, targetId), userId);
        User swiper = first.getId().equals(userId) ? first : second;
        User target = first.getId().equals(targetId) ? first : second;

        if (swipes.existsBySwiperIdAndTargetId(userId, targetId)) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_SWIPED", "You have already swiped this user");
        }
        SwipeAction action = "like".equals(request.action()) ? SwipeAction.LIKE : SwipeAction.PASS;
```



#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Actuator nội bộ, request ID UUID, metric dimensions đóng; pinned multistage Java21 non-root, staging secrets; dumpcustom/hash/restore DB riêng, đối chiếu7bảng/FK/sequence rồi image rollback và HTTP smoke; evidence index cùng image ID/revision.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Readiness DB outage trả503 để ngừng traffic; liveness và readiness không cùng mục đích. Image digest/revision và dump hash chứng minh đúng artifact, không thay backup policy dài hạn. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[VERIFIED] [heartlink/Dockerfile:1](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/Dockerfile#L1)

```dockerfile
FROM maven:3.9.11-eclipse-temurin-21@sha256:6fdc855a6ed81d288ca7ca37ac6ff5e9308b612485c0801d70b25a858c83d237 AS build
WORKDIR /src
COPY pom.xml ./
COPY src/main/ src/main/
RUN mvn -B -ntp -Dmaven.test.skip=true package \
    && cp target/heartlink-*.jar /tmp/app.jar

FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70

WORKDIR /app
```

**Truy xuất:** [docs/T32-Release-Readiness.md](heartlink/docs/T32-Release-Readiness.md) · [docs/evidence/t32/t32-release/release.json](heartlink/docs/evidence/t32/t32-release/release.json) · [scripts/release_rehearsal.py](heartlink/scripts/release_rehearsal.py) · [.github/workflows/heartlink-staging.yml](.github/workflows/heartlink-staging.yml).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/common/db/SchemaDriftValidator.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/common/db/SchemaDriftValidator.java
```

#### 7. Số liệu trước/sau và giới hạn

[VERIFIED] T32 CI report78unit+71IT, supplement78+72IT; restore local T28 report7bảng parity,10FK0orphan,5nhóm HTTP. Chưa có RPO=0, PITR, production SLO, registry rollout hay multiinstance.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Một phần theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Không có phân tích Big O tổng quát đáng tin chỉ từ số dòng code; phải tách số record đọc, độ sâu page, số connection, thời gian chờ và chi phí mỗi request. Xem bảng quy mô lý thuyết chương V.

#### 9. Kiến thức cần học

[THEORETICAL] Readiness DB outage trả503 để ngừng traffic; liveness và readiness không cùng mục đích. Image digest/revision và dump hash chứng minh đúng artifact, không thay backup policy dài hạn. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là thiếu bằng chứng deploy và phục hồi có thể kiểm lại. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-16. Chúng tôi dùng giải pháp Actuator nội bộ, request ID UUID, metric dimensions đóng; pinned multistage Java21 non-root, staging secrets; dumpcustom/hash/restore DB riêng, đối chiếu7bảng/FK/sequence rồi image rollback và HTTP smoke; evidence index cùng image ID/revision.. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là một phần trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Restore có mất ghi sau snapshot không?

**Trả lời:** Có thể mất. Rehearsal chứng minh quay đúng snapshot; muốn giảm RPO cần WAL/PITR và quy trình failover được diễn tập.

**Kết luận/bài học ISSUE-16:** đã cải thiện một phần đường xử lý, nhưng hợp đồng hoặc giới hạn còn lại cần task riêng.

<a id="issue-17"></a>
### 3.17. ISSUE-17 — Regression uniform và đánh đổi mixed chat

#### 1. Nhận diện và phạm vi

**Nhóm:** Performance. **Mức độ:** Medium. **Trạng thái:** Chưa giải quyết trong scope đã nêu. Module đối chiếu: `swipe/PairLockRepository.java` và các nguồn chuyên biệt dưới đây. Vấn đề này bao gồm kết quả âm hoặc phần bổ sung, không mặc định xuất hiện từ Phase 1.

#### 2. Hiện trạng và tình huống

[VERIFIED] Đây là kết quả âm xuất hiện khi so Phase1/Phase2, không phải lỗi baseline: T25 uniform giảm throughput dù hot cải thiện. Không có profiling đủ để gán toàn bộ nguyên nhân cho một class.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

Đây là kết quả âm xuất hiện khi so Phase1/Phase2, không phải lỗi baseline: T25 uniform giảm throughput dù hot cải thiện. Không có profiling đủ để gán toàn bộ nguyên nhân cho một class. [UNVERIFIED] Chưa có ablation/profile chứng minh một nguyên nhân duy nhất cho regression T25.

#### 4. Bằng chứng Before

[heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java:43](https://github.com/ThePhapp/Heart_Link/blob/6703b4fe7c33d319a0eb9154033e9719d3e48974/heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java#L43)

```java
        User first = lockUser(Math.min(userId, targetId), userId);
        User second = lockUser(Math.max(userId, targetId), userId);
        User swiper = first.getId().equals(userId) ? first : second;
        User target = first.getId().equals(targetId) ? first : second;

        if (swipes.existsBySwiperIdAndTargetId(userId, targetId)) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_SWIPED", "You have already swiped this user");
        }
        SwipeAction action = "like".equals(request.action()) ? SwipeAction.LIKE : SwipeAction.PASS;
```

[VERIFIED] Đoạn baseline chỉ là bối cảnh nghiệp vụ; bằng chứng trực tiếp của vấn đề bổ sung nằm ở artifact/module được chỉ rõ, không được suy từ đoạn Before này.

#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Bổ sung giảm4→1 JDBCroundtrip và đo main/candidate xen kẽ. Kết quả chứng minh cải thiện cục bộ; chưa chạy lại Phase1 cùng giao thức keep-alive nên chưa chứng minh phục hồi ngang Phase1. Mixed chat vẫn xấu hơn ở trung vị.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Closed-loop RPS thay đổi cả theo latency lẫn chi phí client. A/B thay nhiều biến không cô lập causal effect. Cần paired baseline tương đương, profile SQLroundtrip/CPU/wait trước khi quyết định admission hay query. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[heartlink/src/main/java/com/example/heartlink/swipe/PairLockRepository.java:34](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/java/com/example/heartlink/swipe/PairLockRepository.java#L34)

```java
                    WITH previous AS MATERIALIZED (
                        SELECT current_setting('lock_timeout') AS timeout
                    ), configured AS MATERIALIZED (
                        SELECT set_config('lock_timeout', ?, true) FROM previous
                    ), locked AS MATERIALIZED (
                        SELECT pg_advisory_xact_lock(?) FROM configured
                    )
                    SELECT set_config('lock_timeout', previous.timeout, true)
                    FROM previous CROSS JOIN locked
```

**Truy xuất:** [docs/T26-Performance-Gates.md](heartlink/docs/T26-Performance-Gates.md) · [benchmark/results/supplement-keepalive/comparison.json](heartlink/benchmark/results/supplement-keepalive/comparison.json).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/swipe/PairLockRepository.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/swipe/PairLockRepository.java
```

#### 7. Số liệu trước/sau và giới hạn

[MEASURED] T25 uniform1630,34→1081,62RPS(−33,7%), p957,88→10,49ms(+33,1%). Supplement keep-alive uniform+40,7% so main, mixedchat p957,71→8,48ms(+10,0%), RPS−7,6%. Không cộng hai % để nói đã sửa regression.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Chưa giải quyết theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Hash hai ID có độ dài cố định là O(1) theo số user; số DB round trip phần acquire là4→1 ở bản bổ sung. Tổng swipe vẫn có nhiều query khác và chờ lock, không giảm từ4 query xuống1 cho cả API.

#### 9. Kiến thức cần học

[THEORETICAL] Closed-loop RPS thay đổi cả theo latency lẫn chi phí client. A/B thay nhiều biến không cô lập causal effect. Cần paired baseline tương đương, profile SQLroundtrip/CPU/wait trước khi quyết định admission hay query. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là regression uniform và đánh đổi mixed chat. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-17. Chúng tôi dùng giải pháp Bổ sung giảm4→1 JDBCroundtrip và đo main/candidate xen kẽ. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là chưa giải quyết trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Có thể lấy1081,62 nhân1,407 để suy ra RPS mới không?

**Trả lời:** Không. Hai phép đo khác PostgreSQL/client/thời điểm; phép nhân đó không phải kết quả đo và không đủ so với1630,34.

**Kết luận/bài học ISSUE-17:** giữ nguyên backlog và dữ liệu âm; thay code hoặc thêm báo cáo không đủ để tick solved.

<a id="issue-18"></a>
### 3.18. ISSUE-18 — Benchmark client cạn tài nguyên socket

#### 1. Nhận diện và phạm vi

**Nhóm:** Benchmark. **Mức độ:** Medium. **Trạng thái:** Hoàn toàn trong scope đã nêu. Module đối chiếu: `swipe/PairLockRepository.java` và các nguồn chuyên biệt dưới đây. Vấn đề này bao gồm kết quả âm hoặc phần bổ sung, không mặc định xuất hiện từ Phase 1.

#### 2. Hiện trạng và tình huống

[VERIFIED] Đây là lỗi công cụ phát hiện trong Phase2 bổ sung: tạo kết nối cho mỗi urllib request gây churn socket trên Windows. Lượt xác nhận main có URLError WinError10055; lỗi URLError cũ thiếu chi tiết nên chưa chứng minh cùng nguyên nhân.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

Đây là lỗi công cụ phát hiện trong Phase2 bổ sung: tạo kết nối cho mỗi urllib request gây churn socket trên Windows. Lượt xác nhận main có URLError WinError10055; lỗi URLError cũ thiếu chi tiết nên chưa chứng minh cùng nguyên nhân. [VERIFIED] Exception mới chỉ ra thiếu tài nguyên socket phía client ở chính lượt xác nhận main.

#### 4. Bằng chứng Before

[VERIFIED] Client trước/sau trong Phase 2 bổ sung; không gán lỗi công cụ cho Phase 1. [heartlink/benchmark/paired_final_benchmark.py:81](https://github.com/ThePhapp/Heart_Link/blob/82177c4/heartlink/benchmark/paired_final_benchmark.py#L81)

```python
                response = urlopen(Request(f"http://127.0.0.1:{port}" + path, data=data,
                                           headers=headers), timeout=15)
            except HTTPError as exc:
                response = exc
            with response:
                status, raw = response.status, response.read()
            value = json.loads(raw) if raw else {}
        except Exception as exc:
            status, value, error = 0, {}, type(exc).__name__
        if record is not None:
```

#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Ghi error_detail, keep-alive cho cả main/candidate, connection riêng thread/port, close khi lỗi/kết thúcapp; không retry che lỗi. Giữ cả raw lỗi và raw sạch, không chọn bỏ một run xấu khỏi trung vị.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] Socket buffer/port là tài nguyên hệ điều hành. Reuse giảm churn nhưng đổi điều kiện đo; phải dùng cùng client cho hai bản, gắn nhãn experiment mới. Zero observed errors không bảo đảm xác suất lỗi bằng0. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[VERIFIED] Client trước/sau trong Phase 2 bổ sung; không gán lỗi công cụ cho Phase 1. [heartlink/benchmark/paired_final_benchmark.py:83](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/benchmark/paired_final_benchmark.py#L83)

```python
            if getattr(self.args, 'keep_alive', False):
                connection_key = (threading.get_ident(), port)
                connection = self.connections.setdefault(connection_key, http.client.HTTPConnection('127.0.0.1', port, timeout=15))
                connection.request('GET' if data is None else 'POST', path, body=data, headers=headers)
                response = connection.getresponse()
                status, raw = response.status, response.read()
            else:
                try:
                    response = urlopen(Request(f"http://127.0.0.1:{port}" + path, data=data,
                                               headers=headers), timeout=15)
```

**Truy xuất:** [benchmark/test_http_connection_reuse.py](heartlink/benchmark/test_http_connection_reuse.py) · [benchmark/paired_final_benchmark.py](heartlink/benchmark/paired_final_benchmark.py) · [benchmark/results/supplement-confirmation/](heartlink/benchmark/results/supplement-confirmation/) · [benchmark/results/supplement-keepalive/](heartlink/benchmark/results/supplement-keepalive/).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/swipe/PairLockRepository.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/swipe/PairLockRepository.java
```

#### 7. Số liệu trước/sau và giới hạn

[MEASURED] Gói lỗi đầu350.650request có1transport; xác nhận352.638 có1WinError10055(main); keep-alive433.735request,30summary,0unexpected. Đây là cải thiện client đo, không tuyên bố server đã sửa tất cả network failure.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Hoàn toàn theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Không có phân tích Big O tổng quát đáng tin chỉ từ số dòng code; phải tách số record đọc, độ sâu page, số connection, thời gian chờ và chi phí mỗi request. Xem bảng quy mô lý thuyết chương V.

#### 9. Kiến thức cần học

[THEORETICAL] Socket buffer/port là tài nguyên hệ điều hành. Reuse giảm churn nhưng đổi điều kiện đo; phải dùng cùng client cho hai bản, gắn nhãn experiment mới. Zero observed errors không bảo đảm xác suất lỗi bằng0. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là benchmark client cạn tài nguyên socket. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-18. Chúng tôi dùng giải pháp Ghi error_detail, keep-alive cho cả main/candidate, connection riêng thread/port, close khi lỗi/kết thúcapp; không retry che lỗi. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là hoàn toàn trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Có retry khi lỗi để benchmark xanh không?

**Trả lời:** Không. Test server ngắt kết nối kiểm lỗi được ghi đúng một lần; request kế tiếp có thể mở connection mới, nhưng request lỗi không được phát lại.

**Kết luận/bài học ISSUE-18:** đã có cơ chế và bằng chứng phù hợp mục tiêu hẹp; không mở rộng kết luận sang capacity/security toàn hệ thống.

<a id="issue-19"></a>
### 3.19. ISSUE-19 — Frontend demo chưa khai thác giao thức Phase2

#### 1. Nhận diện và phạm vi

**Nhóm:** Frontend. **Mức độ:** Medium. **Trạng thái:** Chưa giải quyết trong scope đã nêu. Module đối chiếu: `chat/ChatService.java` và các nguồn chuyên biệt dưới đây. Vấn đề này bao gồm kết quả âm hoặc phần bổ sung, không mặc định xuất hiện từ Phase 1.

#### 2. Hiện trạng và tình huống

[VERIFIED] Mốc Phase1 6703b4f không có staticdemo; demo được thêm sau đó ở b889e90. Main hiện có static/app.js dùng polling và localStorage token. Vì vậy không có baseline rendering/bundle tương đương để nói frontend nhanh hơn.

[THEORETICAL] Tình huống minh họa: khi user/data/concurrency tăng, chi phí hoặc khoảng trống mô tả ở trên xuất hiện thường hơn; đây là ví dụ để hiểu cơ chế, không phải incident đã đo.

#### 3. Root Cause — cơ chế gốc

Mốc Phase1 6703b4f không có staticdemo; demo được thêm sau đó ở b889e90. Main hiện có static/app.js dùng polling và localStorage token. Vì vậy không có baseline rendering/bundle tương đương để nói frontend nhanh hơn. [THEORETICAL] Cần giữ ranh giới giữa cơ chế đã thấy trong code và tần suất/mức độ tác động thực tế; thiếu raw không đủ để suy ra tỷ lệ incident.

#### 4. Bằng chứng Before

[VERIFIED] `git ls-tree -r 6703b4f -- heartlink/src/main/resources/static` không có frontend demo. Không có frontend Before tương đương; code chat backend không là bằng chứng rendering UI. Demo thêm tại commit `b889e90`.

#### 5. Giải pháp, lựa chọn và cách tự triển khai

[VERIFIED] Chưa tích hợp SSEclient vào demo. Backend có hint/cursor nhưng cần client reconnect/backoff, catch-up/dedup, refresh tokenrace và trạng thái offline/loading. Không sửa nghiệp vụ/giao diện trong nhiệm vụ viết báo cáo.

Các bước thực hành: (a) đọc test/contract liên quan; (b) xác định invariant và failure mode trước khi đổi implementation; (c) triển khai đúng cơ chế nêu trên; (d) chạy test riêng rồi verify; (e) nếu có performance claim, đo cùng workload và lưu cả lỗi. Với trạng thái chưa giải quyết, đây là trình tự kiểm chứng bước tiếp theo, không mô tả công đã hoàn tất.

[THEORETICAL] localStorage đọc được bởi JavaScript; XSS có thể lấy token. Đây là bề mặt rủi ro, không phải bằng chứng đã có XSS exploitable. Không mặc định cần React/lazyloading cho demo vanilla nhỏ. Lựa chọn có bằng chứng được ghi trong Txx tương ứng; phương án thay thế và suy luận trade-off trong đoạn này là nhận định người phân tích, không phải lời khẳng định nhóm đã thử mọi phương án.

#### 6. Bằng chứng After, diff và kiểm thử

[VERIFIED] [heartlink/src/main/resources/static/app.js:330](https://github.com/ThePhapp/Heart_Link/blob/27d4b76feca36407ea8328f1c418a6ed9b5846f4/heartlink/src/main/resources/static/app.js#L330)

```javascript
  setInterval(() => {
    if (state.token && state.currentMatch) refreshMessages(state.currentMatch.id);
  }, 7000);
})();
```

**Truy xuất:** [src/main/resources/static/app.js](heartlink/src/main/resources/static/app.js) · [src/main/resources/static/index.html](heartlink/src/main/resources/static/index.html) · [docs/chat.md](heartlink/docs/chat.md).

Để xem thay đổi đầy đủ thay vì hiểu sai trích đoạn:

```powershell
git diff 6703b4fe7c33d319a0eb9154033e9719d3e48974 27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/chat/ChatService.java
git log --oneline 6703b4fe7c33d319a0eb9154033e9719d3e48974..27d4b76feca36407ea8328f1c418a6ed9b5846f4 -- heartlink/src/main/java/com/example/heartlink/chat/ChatService.java
```

#### 7. Số liệu trước/sau và giới hạn

[MEASURED] Không có browser performance trace, Lighthouse, bundlebuild hay frontend E2E. Idle REST80→0 trong T25 thuộc runner SSE thử nghiệm, không đại diện staticdemo hiện tại.

| Chỉ tiêu phù hợp | Before → After / kết quả | Cơ sở |
|---|---|---|
| Kết quả mục tiêu | Chưa giải quyết theo scope | Source + test/artifact trên |
| Số đo định lượng | Xem đoạn số liệu ngay trên; không có chỉ tiêu phù hợp thì không gán % | Chương V quy định môi trường/công thức |
| RAM, năng lượng, incident production | Chưa đủ dữ liệu để kết luận | [UNVERIFIED], cần phép đo bổ sung theo chương VII |

#### 8. Độ phức tạp và khi tăng quy mô

[THEORETICAL] Không có phân tích Big O tổng quát đáng tin chỉ từ số dòng code; phải tách số record đọc, độ sâu page, số connection, thời gian chờ và chi phí mỗi request. Xem bảng quy mô lý thuyết chương V.

#### 9. Kiến thức cần học

[THEORETICAL] localStorage đọc được bởi JavaScript; XSS có thể lấy token. Đây là bề mặt rủi ro, không phải bằng chứng đã có XSS exploitable. Không mặc định cần React/lazyloading cho demo vanilla nhỏ. Học theo thứ tự: khái niệm → contract của method → test failure → chạy lại → giải thích bằng ví dụ của chính module. Không dùng chỉ số khác môi trường làm bằng chứng thay cho test đúng/sai.

#### 10. Đoạn trình bày có thể dùng

“Vấn đề ở đây là frontend demo chưa khai thác giao thức phase2. Code và artifact cho thấy nguyên nhân nêu trong ISSUE-19. Chúng tôi dùng giải pháp Chưa tích hợp SSEclient vào demo. Bằng chứng nằm ở test và raw được dẫn ngay dưới source. Kết quả là chưa giải quyết trong phạm vi báo cáo; những chỉ tiêu chưa đo và đánh đổi vẫn được công khai.”

#### 11. Phản biện và trả lời

**Hỏi:** Tại sao demo còn polling dù backend đã realtime?

**Trả lời:** Scope Phase2 ưu tiên backend/database. Hợp đồng backend và benchmark push hoàn tất không tự tạo implementation client; cần một task tích hợp riêng.

**Kết luận/bài học ISSUE-19:** giữ nguyên backlog và dữ liệu âm; thay code hoặc thêm báo cáo không đủ để tick solved.

<a id="phan-iv"></a>
## Phần IV. Ma trận rà soát toàn dự án

| Nhóm cần rà soát | Kết luận có căn cứ | Điều chưa đủ bằng chứng / không áp đặt |
|---|---|---|
| Performance | T25 cold/hot/read/mixed cải thiện; uniform xấu hơn. Supplement giảm round trip và CPU/request | Không có “tối ưu chung x%”, không có số năng lượng |
| Database | Projection, keyset, pair lock, Flyway, CHECK/UNIQUE/FK, retention batch | Không khẳng định N+1 mọi nơi; COUNT/OFFSET match còn |
| Backend/API | Idempotency replay, cursor contract, UTF-8 validation, error mapping | Không biến auth baseline thành chức năng mới; chưa có inventory pentest |
| Frontend | Vanilla HTML/CSS/JS demo xuất hiện sau mốc baseline, polling7s, token localStorage | Không có benchmark rendering, bundle, re-render hay Lighthouse; không có cơ sở nói React optimization |
| Architecture | Monolith phân module, event/metric port, after-commit queue bounded | SOLID/DRY là lens review, không phải chỉ số đã đo; chưa có distributed SSE/quota |
| Security | Secret fail-fast, DTO byte validation, participant auth, trusted proxy policy | Không phải chứng chỉ an toàn; chưa scan dependency/SBOM/pentest có report |
| Reliability | Fault rollback/retry, concurrent refresh/register, unmatch/send, queue cleanup | Không có SLO production hay chaos test toàn vùng |
| Testing/DevOps | Unit/IT/HTTP/SSE, CI XML gate, image content ID, backup restore | Chưa đo coverage %, deployment multi-host hoặc PITR |
| Caching | Không thấy business response cache/Redis được tích hợp làm giải pháp chính | Không đề xuất thêm cache để chữa mọi query; invalidation có chi phí riêng |
| Async | Hint sau commit + bounded writer | Không có durable outbox/broker; mất hint được phục hồi REST |
| Dependency | Java21/Boot4.1.1/JPA/JDBC/PostgreSQL, Flyway/Actuator | Không tự nâng version trong nhiệm vụ lập báo cáo; chưa có vulnerability scan hiện hành |

[VERIFIED] Baseline đã có BCrypt, JWT, refresh token hash/rotate, error không phân biệt email sai/password sai, DTO mapping, `open-in-view=false`, transaction và khóa match cho send. Các cơ chế này được bảo tồn/kiểm thử thêm; không được trình bày tất cả là phát minh Phase 2.

[VERIFIED] Frontend hiện `setInterval(...,7000)` trong static/app.js và không có EventSource ở luồng đã rà. Nguồn frontend không có package.json/build bundler trong mô hình static hiện tại; không tạo câu chuyện code-splitting khi không có bằng chứng.

**Kết luận và bài học chương IV:** kiểm cả nhóm không đồng nghĩa tìm ra lỗi trong mọi nhóm. Dùng nhãn “không xác nhận” để ngăn biến checklist thành danh sách bug giả.

<a id="phan-v"></a>
## Phần V. Benchmark và kiểm chứng thực tế

### 5.1. Những kiểm tra đã thực hiện khi viết báo cáo

[MEASURED] Trong lần lập báo cáo này, chạy lại trên DB test riêng `127.0.0.1:55432/heartlink_test`:

| Lệnh / gate | Kết quả thực tế |
|---|---|
| Maven verify | **78 unit + 72 integration**, failures0/errors0/skipped0, BUILD SUCCESS |
| Python scripts unit | **11 test**, pass |
| Python benchmark audit/transport unit | **9 test**, pass |
| audit_t25b_query_plans_and_evidence.py | 65 manifest files, 944.810 raw,54summary,9EXPLAIN; VALIDATED_WITH_EXPLICIT_SCOPE_BOUNDARIES |
| summarize_t26.py --check | 944.810 raw và54run summaries khớp |
| summarize_supplement.py keep-alive --check | 433.735 raw và30summaries khớp, strict zero-error pass |
| CI main 27d4b76 | Run49141069179 SUCCESS tại thời điểm kiểm tra |

Log lần verify local: `heartlink/target/report-verify.log` (ignored, không phải artifact được commit). CI immutable bổ sung cho main: [run49141069179](https://github.com/ThePhapp/Heart_Link/actions/runs/49141069179). Nguồn test độc lập với khẳng định performance: không phát benchmark tải nặng đồng thời với lần verify này.

[MEASURED] Báo cáo **không phát lại toàn bộ paired workload T25**: đã có ba lượt raw/phase có provenance/hash, đủ để tính lại kết luận trong scope môi trường cũ. Lần này ưu tiên kiểm integrity, tính lại p99/average từ raw và regression tests. Không giả vờ số T25 là số mới đo trên main hiện tại. Các khoảng trống production chưa có workload/data/SLO phù hợp; cần chuẩn bị riêng thay vì tăng tải tùy ý trên DB thật.

### 5.2. Điều kiện phép đo T25

Nguồn: [env.json](heartlink/benchmark/results/t25-final/env.json), [baseline_provenance.json](heartlink/benchmark/results/t25-final/baseline_provenance.json), [raw_requests.json.gz](heartlink/benchmark/results/t25-final/raw_requests.json.gz), [evidence_manifest.json](heartlink/benchmark/results/t25-final/evidence_manifest.json).

- [MEASURED] Windows11,16 logical CPU, khoảng16GB RAM; Java21.0.8; Python3.14.5, psutil7.2.2; PostgreSQL17.4 native Windows. Hikari10, heap128–512MiB, shared_buffers128MB, synchronous_commit=on, PG max_connections300.
- [MEASURED] 200.000 user, seed20261210,8 closed-loop worker,5s warmup,30s đo/case,3run/phase. Correctness1.000cặp/run. Rate limiter tắt cả hai bản; Phase2 admission8.
- [VERIFIED] Phase1/candidate chạy lần lượt, không randomized crossover. Một đợt Phase2 bị pause OS3346s đã loại nguyên đợt và chạy lại; reuse Phase1 có provenance. Pilot50k user cạn trace và chạy chồng test/pool100 cũng bị loại. Các lỗi/đợt loại được ghi T25, không tính vào gói cuối.
- [UNVERIFIED] Không đo tổng CPU host/client/DB hoặc p95 WAN. Application CPU chỉ là CPU process JVM; RSS không đồng nhất heap live. Không có cơ sở gọi các con số này là capacity production.
- [VERIFIED] T25 PostgreSQL17 khác baseline Kaggle PostgreSQL16/host khác. Chỉ so tỷ đối hai bản trong chính T25; không so tuyệt đối ms/RPS với PDF Kaggle để suy hiệu quả phần cứng.

### 5.3. Bảng T25 đủ RPS/p50/p95/CPU

[MEASURED] Trung vị3run, CPU core = JVM CPU seconds/window seconds.

| Workload | Successful RPS P1→P2 | p50 ms P1→P2 | p95 ms P1→P2 | JVM CPU core P1→P2 |
|---|---:|---:|---:|---:|
| Recommendation cold H20k | 308,74→374,56 | 8,27→7,53 | 30,97→24,40 | 0,22→0,53 |
| Resume H20k | Không có→793,94 | Không có→3,58 | Không có→17,69 | Không có→0,84 |
| Uniform swipe | 1630,34→1081,62 | 4,22→6,97 | 7,88→10,49 | 2,02→2,21 |
| Hot swipe | 423,73→1404,43 | 19,07→5,26 | 34,12→8,25 | 0,56→2,42 |
| Chat read-only | 632,63→865,72 | 2,93→3,00 | 23,08→17,58 | 0,66→0,91 |
| Mixed chat read | 770,29→937,17 | 2,92→3,70 | 19,64→6,82 | 1,42→2,14 |
| Mixed swipe | 449,96→551,04 | 5,61→6,77 | 26,79→10,09 | Cùng CPU mixed |

CPU tăng không tự là xấu: có thể làm nhiều request hơn; xem thêm CPU/success. Cũng không được dùng CPU/success thấp để kết luận điện năng máy giảm.

[MEASURED] Min–max giữa3run, lấy từ summary T26:

| Chỉ tiêu | Phase1 min–max | Phase2 min–max |
|---|---:|---:|
| Cold successful RPS | 304,55–310,57 | 276,63–410,10 |
| Cold p95 ms | 28,21–31,04 | 24,19–28,44 |
| Uniform successful RPS | 1529,00–1756,97 | 1067,47–1213,60 |
| Hot successful RPS | 344,87–472,20 | 1299,72–1430,34 |
| Hot p95 ms | 33,32–36,53 | 8,05–8,74 |

Phase2 có một cold run276,63RPS kém khoảng baseline; không được giấu vì median tốt hơn.

### 5.4. Average/p99 tính lại từ raw tại lần lập báo cáo

[MEASURED] Mỗi run: mean arithmetic và nearest-rank p99 trên **mọi response ghi được**, kể cả lỗi. Bảng sau lấy median của3mean, median của3p99, không gộp mọi request thành một run duy nhất. Số mẫu là tổng3run của đúng nhóm.

| Workload / bản | Tổng mẫu | Median mean ms | Median p99 ms |
|---|---:|---:|---:|
| Hot Phase1 | 37.252 | 18,848 | 40,741 |
| Hot Phase2 | 124.106 | 5,673 | 13,958 |
| Uniform Phase1 | 147.523 | 4,886 | 20,435 |
| Uniform Phase2 | 100.903 | 7,370 | 19,169 |
| Read-only chat Phase1 | 57.429 | 6,310 | 27,570 |
| Read-only chat Phase2 | 77.860 | 4,608 | 26,420 |

Uniform p99 giảm trong khi p95/mean/RPS xấu đi: phân phối latency thay đổi, không có mâu thuẫn và không nên chỉ chọn percentile đẹp nhất.

### 5.5. Phân loại response và công thức

[MEASURED] T25 toàn3run/phase:

| Response | Phase1 | Phase2 |
|---|---:|---:|
| 200 | 153.115 | 270.832 |
| 201 | 231.924 | 282.938 |
| 409 duplicate dự kiến | 3.000 | 3.000 |
| 429 /503 | 0 /0 | 0 /0 |
| Transport status0 | 1 | 0 |
| HTTP khác | 0 | 0 |

Không gọi 409 trong fixture correctness là lỗi hệ thống; nhưng phải giữ nó trong phân phối latency đã định nghĩa. Error rate “unexpected” khác “non-2xx”.

- Throughput tăng (%) = `(after/before − 1) × 100`.
- Latency giảm (%) = `(before − after)/before × 100`. Bảng dùng dấu âm cho delta latency khi ghi after/before−1.
- Offered RPS = số request client thử trong cửa sổ / seconds; successful RPS chỉ đếm2xx / seconds.
- p95 nearest rank = `sortedLatency[ceil(0.95*N)-1]`; p99 thay0.95 bằng0.99.
- CPU/request = `CPU seconds ×1000 / số successful request`.
- [THEORETICAL] Tương quan không xác lập nguyên nhân: full Phase2 thay nhiều cơ chế; chỉ ablation một thay đổi và workload phù hợp mới giúp cô lập.

### 5.6. Bổ sung pair-lock và lỗi client

[MEASURED] Ba gói giữ độc lập:

| Gói | Raw / nhóm | Lỗi ngoài dự kiến | Ý nghĩa |
|---|---:|---|---|
| supplement-swipe | 350.650 /30 | 1 URLError ở candidate mixed chat | Hoàn tất3cặp nhưng fail strict zero-error |
| supplement-confirmation | 352.638 /30 | 1 WinError10055 ở main mixed chat | Xác nhận thiếu tài nguyên socket client ở lượt này |
| supplement-keepalive | 433.735 /30 | 0 | Cả hai bản cùng keep-alive, không retry, strict pass |

Không gộp3gói thành một phép đo hay cộng thành sample size của một A/B. Lượt confirmation trước đó mất DB vì Docker dừng bị loại do không hoàn tất. WinError10055 không chứng minh nguyên nhân của URLError cũ đã mất chi tiết.

[VERIFIED] Supplement cùng JAR baseline/candidate qua các gói; env có SHA256 JAR:
baseline `b5352721516e6708a6cca473b7ba4ca99e9db1dc7a24a60ab112cd3ee13b39a8`,
candidate `816879095bf39a81422e2600f0b238105b3de9913275a648bc145daa5ce0d64e`.
Keep-alive thay client, không thay business Java. Đối chiếu env của từng gói; runner hash phản ánh file tại thời điểm chạy, không tự thay bằng hash HEAD mới. Một số thay đổi prerequisite/provenance được thêm sau khi process của lượt trước đã bắt đầu; không suy raw đó dùng logic sau này chỉ vì nhánh đã commit.

### 5.7. Tái lập kiểm thử, audit và benchmark an toàn

Chạy từ `heartlink/`. Điều kiện: Java21, Maven wrapper, Docker, Python3.11+, psql; phát tải cần psutil. PostgreSQL test riêng, không trỏ DB phát triển/shared/prod. Verify làm thay đổi dữ liệu fixture test là có chủ đích.

```powershell
docker compose -f docker-compose.test.yml up -d --wait
.\mvnw.cmd -B verify
python -B -m unittest discover -s scripts -p "test_*.py" -v
python -B -m unittest discover -s benchmark -p "test_*.py" -v
python -B benchmark/audit_t25b_query_plans_and_evidence.py
python -B benchmark/summarize_t26.py --check benchmark/results/t26/summary.json
python -B benchmark/summarize_supplement.py benchmark/results/supplement-keepalive --check
```

Kiểm gói cũ có lỗi **công khai**, cờ sau không có nghĩa production gate pass:

```powershell
python -B benchmark/summarize_supplement.py benchmark/results/supplement-swipe --check --allow-transport-errors
python -B benchmark/summarize_supplement.py benchmark/results/supplement-confirmation --check --allow-transport-errors
```

Build baseline trong checkout đúng commit, candidate trong checkout khác; không gắn tên “baseline” cho cùng source. Để giữ yêu cầu đầu ra duy nhất, báo cáo này không tạo checkout/script mới cho người dùng. Quy trình build T25 và protocol đầy đủ đã có tại [benchmark README](heartlink/benchmark/README.md); tùy chọn `--help` là nguồn xác nhận flags hiện hành.

```powershell
python -B benchmark/paired_final_benchmark.py --help
python -B benchmark/supplement_swipe.py --help
$env:PGPASSWORD='test'
# Hai JAR phải được build từ hai checkout đúng version; output phải chưa tồn tại.
python -B benchmark/supplement_swipe.py --baseline-jar target/supplement-main.jar --candidate-jar target/heartlink-0.0.1-SNAPSHOT.jar --output target/new-supplement --psql 'C:/Program Files/PostgreSQL/17/bin/psql.exe'
python -B benchmark/summarize_supplement.py target/new-supplement
python -B benchmark/package_supplement.py target/new-supplement target/new-package
python -B benchmark/summarize_supplement.py target/new-package --check
```

Giữ heap, pool, seed, worker, warmup, thời lượng và client như nhau; không chạy verify cùng benchmark. Runner tự tạo/drop UUID DB thử. Nếu process bị kill trước cleanup, kiểm tên DB/temp instance trước khi dọn; không dùng wildcard drop vào DB thật. Muốn mô phỏng release/retention/limiter bật phải tạo thí nghiệm riêng, không đổi nhãn gói cũ.

Để tự tính lại mean/p99 của một group, chạy trong `heartlink/`:

```python
import gzip, json, math, statistics
with gzip.open("benchmark/results/t25-final/raw_requests.json.gz", "rt", encoding="utf-8") as stream:
    rows = json.load(stream)
samples = sorted(row["latency_ms"] for row in rows
                 if (row["version"], row["run"], row["case"], row["kind"])
                 == ("phase1", 1, "hot", "swipe"))
print(len(samples), statistics.mean(samples), samples[math.ceil(.99 * len(samples)) - 1])
```

### 5.8. Độ phức tạp: phân biệt lý thuyết với thực nghiệm

[THEORETICAL] Ví dụ sau **không phải kết quả đo mới**. Giả định k=20; user đã swipe liên tục H ID đầu; bỏ qua self/visibility/mọi overhead. Số ứng viên tối thiểu cold xấp xỉH+20:

| H lịch sử | Cold ứng viên minh họa | Resume với mốc đúng và vùng kế đủ unseen |
|---:|---:|---:|
| 100 | 120 | khoảng20 |
| 1.000 | 1.020 | khoảng20 |
| 10.000 | 10.020 | khoảng20 |
| 100.000 | 100.020 | khoảng20 |

Không gọi cold O(N) trong mọi dataset: nếu history sparse, LIMIT có thể sớm đủ. Seek vẫn cần B-tree lookup và anti-join; ở mức mô hình thường O(logN + C×lookup), C là số ứng viên. Số query giảm không đồng nghĩa số row/block giảm. OFFSET page sâu cần bỏ qua số row offset trong nhiều plan, còn exact COUNT vẫn đếm tập đủ điều kiện.

**Kết luận và bài học chương V:** bằng chứng mạnh nhất hiện có là raw đã kiểm hash, nhiều lượt cùng điều kiện và test concurrency có failure. Không có lý do phát một benchmark production giả chỉ để lấp ô thiếu số liệu.

<a id="phan-vi"></a>
## Phần VI. Thống kê tổng hợp

### 6.1. Thống kê vấn đề theo danh mục báo cáo

Đây là **19 đơn vị phân tích do báo cáo định nghĩa**, không phải đếm issue tracker. ISSUE-17 và19 chưa giải quyết;4mục một phần không được gộp thành resolved hoàn toàn.

| Trạng thái | Số mục |
|---|---:|
| Hoàn toàn trong scope | 13 |
| Một phần | 4 |
| Chưa giải quyết | 2 |
| Tổng | 19 |

```mermaid
pie title Trạng thái 19 đơn vị phân tích
    "Hoàn toàn trong scope" : 13
    "Một phần" : 4
    "Chưa giải quyết" : 2
```

| Mức độ | Số lượng |
|---|---:|
| Critical | 0 |
| High | 10 |
| Medium | 9 |
| Low | 0 |

Không có Critical được xác nhận chưa xử lý trong phạm vi kiểm thử; không suy ra không có lỗ hổng Critical chưa biết.

| Nhóm chính (mỗi mục tính một lần) | Số lượng |
| Concurrency | 2 |
| Database | 3 |
| API | 3 |
| Reliability | 3 |
| Security | 3 |
| Testing/DevOps | 2 |
| Performance | 1 |
| Benchmark | 1 |
| Frontend | 1 |

### 6.2. Quy mô Git và test

[VERIFIED] Giữa `6703b4f` và `27d4b76`, **trước khi thêm báo cáo này**:

| Chỉ tiêu | Giá trị | Giới hạn |
|---|---:|---|
| File thay đổi toàn repo | 341 | Gồm raw nén, docs, tests, frontend, scripts |
| Dòng thêm / xóa | 35.874 /302 | Git text diff, không diễn giải thành code tối ưu thực |
| File src/main thay đổi | 69 | Java, migration, static và resources |
| Dòng thêm/xóa src/main | 4.063 /161 | Không chỉ Java business |
| Commit reachable từ HEAD không từ baseline | 143 | Bao gồm merge/checkpoint; không đồng nhất143feature hay PR |
| Java test files P1→P2 | 8→42 | Theo Git tree |
| Số annotation @Test P1→P2 | 43→146 | Regex source, không phải executed count |
| Thực chạy Phase2 | 78unit+72IT | 150test ở Maven; parameterization có thể khác annotation |
| Thực chạy Phase1 lịch sử | [UNVERIFIED] chưa dựng lại report XML cùng baseline trong lần này | Không lấy43annotation làm43test pass |
| Python thực chạy hiện tại | 11scripts+9benchmark | 20test pass |
| JaCoCo line/branch coverage | [UNVERIFIED] chưa có report | Không ghi100%coverage |

“Dòng chỉnh sửa” không có định nghĩa Git duy nhất; Git đếm deletion+addition chứ không biết thay một dòng thành một dòng là “1 modified”. Không tự cộng modified vào added/deleted lần nữa.

```powershell
git diff --shortstat 6703b4f 27d4b76
git diff --shortstat 6703b4f 27d4b76 -- heartlink/src/main
git diff --numstat 6703b4f 27d4b76
git rev-list --count 6703b4f..27d4b76
git log --oneline --first-parent 6703b4f..27d4b76
```

### 6.3. Những điểm tác động lớn nhất

Pair lock tháo contention khác cặp; cursor giảm quét lại; projection giảm dữ liệu đọc; bounded SSE/admission làm quá tải có giới hạn; idempotency làm retry có contract; Flyway/restore làm upgrade có đường kiểm chứng. Với correctness/security, giá trị là đúng contract và failure rõ, không nhất thiết RPS tăng.

**Kết luận và bài học chương VI:** đo thay đổi Git, số test và RPS là các trục khác nhau. Không tính trung bình “231% throughput” với “100% idle poll reduction” thành “hiệu quả toàn hệ thống”.

<a id="phan-vii"></a>
## Phần VII. Hạn chế, technical debt và Phase 3

### 7.1. Backlog có cơ sở

[ESTIMATED] Effort dưới đây là ngày công kỹ thuật của một người quen code,8giờ/ngày, gồm test và báo cáo ngắn; không phải cam kết đội và không suy từ giờ thực tế đã làm.

| Vấn đề / bằng chứng | Giải pháp đề xuất | Impact | Effort | Priority |
|---|---|---|---|---|
| Uniform T25 còn regression | Đo Phase1/main hiện tại bằng cùng keep-alive/config, xen kẽ; profile CPU/JDBC/waits; ablation có kiểm soát | Cao nếu traffic uniform chiếm đa số | 3–5ngày | P1 nếu có SLA uniform, P2 cho demo |
| Mixed chat p95 +10%, RPS−7,6% supplement | Thử workload đọc/ghi thực tế, cap8/6/4 cùng baseline; theo dõi queue/Hikari/read p95 | Cao với chat-latency SLO | 2–4ngày | P2 |
| Frontend vẫn poll7s | SSE bearer qua fetch streaming, reconnect backoff, REST after/dedup, loading/offline UI, E2E | Thể hiện đúng lợi ích push | 3–5ngày | P1 nếu demo phải realtime, P2 theo scope backend |
| Cold history dense còn quét sâu | Đo nhu cầu rồi thiết kế watermark bảo toàn unseen sparse; không bỏ ID chưa swipe | Power user | 3–6ngày | P2 |
| Match COUNT/OFFSET sâu | Đo HTTP endpoint, thống nhất cursor/total contract trước refactor | Tùy kích thước match/user | 2–4ngày | P2 |
| Production quota/SSE capacity chưa đo | Limiter bật, soak, client fetch sau hint, fault reconnect; SLO rõ | Điều kiện vận hành | 3–5ngày | P1 trước rollout |
| Stream/quota/single-flight local | Chỉ khi cần multiinstance: shared quota/broker, routing và delivery semantics | Scale-out | 5–10ngày, phụ thuộc infra | P3 hiện tại |
| Thiếu coverage/dependency scan | JaCoCo meaningful gates, dependency/SBOM scan; review finding thay vì sửa mù | Hỗ trợ quality | 1–3ngày | P2 |
| Snapshot không RPO0 | Offsite encrypted backup, restore định kỳ, WAL/PITR có diễn tập và quyền hạn | Dữ liệu thật | 3–6ngày +infra | P1 trước production |
| localStorage token demo | Threat model XSS, CSP, token storage/refresh policy và clientrace | Bảo mật client | 2–4ngày | P2/P1 theo exposure |
| Retention long-run scan/bloat | Đo bảng lớn, VACUUM/autovacuum/EXPLAIN, index nếu plan chứng minh | Dung lượng lâu dài | 2–3ngày | P2 |
| Durable hint/outbox chưa có | Chỉ thêm outbox nếu yêu cầu durable downstream; REST recovery hiện phù hợp hint | Semantics liên dịch vụ | 4–7ngày | P3 |

### 7.2. Failure modes mới cần hiểu

[THEORETICAL] Admission/quota có thể từ chối request hợp lệ lúc burst; client phải phân biệt429/503 và backoff, không retry vô hạn. Queue overflow làm mất hint có chủ đích; thiếu REST recovery sẽ làm client stale. Hash collision làm đợi sai cặp nhưng test phải chứng minh không trộn dữ liệu. Cursor được sửa mốc có thể skip nhưng không tự cấp quyền. Retention sai cutoff có thể mất khả năng replay; test exact-boundary và lock là điều kiện thay đổi. DELETE batch tạo WAL và dead tuple, cần vận hành PostgreSQL phù hợp.

[VERIFIED] Snapshot restore quay về dữ liệu trước triển khai, có thể bỏ ghi sau snapshot. Không mô tả image rollback là undo migration. Staging trong CI là môi trường cô lập trên runner, không phải đã triển khai một staging server public lâu dài.

### 7.3. Bằng chứng còn thiếu và cách bổ sung

| Thiếu | Vì sao chưa kết luận | Bước kiểm chứng cụ thể |
|---|---|---|
| RAM/heap lợi ích projection | Chưa có paired allocation/JFR | Build hai JAR đúng commit, cùng dataset; JFR allocation + RSS/GC sampling; không đo lúc build |
| Database CPU/IO | Raw CPU chỉ JVM | pg_stat_statements + host/container CPU/io counters, cùng cửa sổ workload |
| Chat EXPLAIN trong T25 | Chỉ có HTTP và index | `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` cho message delta với selectivity thực |
| Coverage% | Chưa có JaCoCo XML | Chạy test với coverage profile được thêm riêng, xem branch/fault critical, không yêu cầu100%mù |
| Frontend UX/responsive | Chưa có trace/E2E/browser audit | Viewport/mobile scenarios, poll vs SSE cùng dữ liệu, frame/network trace, không lấy benchmark backend thay |
| Dependency CVE hiện hành | Chưa có scanner report | Inventory resolved dependencies, scan và xác minh reachability; không gọi thư viện “an toàn” vì version mới |
| Production SLO/capacity | Không có target hardware/traffic | Chốt p95/p99/error budget, test capped isolated env gần prod rồi soak/failure rehearsal |

**Kết luận và bài học chương VII:** Phase 2 đã đủ nghiệm thu demo backend trong phạm vi công bố. Production cần xác nhận SLO, data recovery, workload và threat model riêng; không tự phình scope thành microservices hoặc cache khi chưa có dữ liệu.

<a id="phan-viii"></a>
## Phần VIII. Tài liệu học tập và bảo vệ báo cáo

### 8.1. Thuật ngữ Anh–Việt

| Thuật ngữ | Giải nghĩa gắn với Heart_Link |
|---|---|
| Latency | Thời gian một request, không phải số request/giây |
| Throughput / successful RPS | Tốc độ request2xx hoàn tất theo cửa sổ đo |
| p50/p95/p99 | Percentile phân phối; p95 không phải mean hay request xấu nhất |
| Contention | Nhiều transaction tranh tài nguyên, ví dụ user X |
| Advisory transaction lock | Khóa PostgreSQL do app đặt key, nhả ở cuối transaction |
| READ COMMITTED | Mỗi statement nhìn snapshot committed phù hợp thời điểm; không là serializable |
| Atomicity | Swipe/match/notification/key snapshot không được lưu dở dang |
| Idempotency | Retry cùng key/ý định trong cửa sổ lưu trả lại kết quả |
| Fingerprint | SHA256 biểu diễn request có ngữ nghĩa để phát hiện key dùng khác body |
| Projection | Query chỉ lấy trường cần, ví dụ id/name/bio |
| Sargable | Điều kiện phù hợp khai thác index, ví dụ id>afterId tách nhánh |
| Keyset pagination | Trang sau theo khóa mốc, không đếm bỏ OFFSET |
| Anti-join / NOT EXISTS | Chọn candidate không có swipe của user hiện tại |
| Bulkhead / admission | Chặn số tác vụ vào vùng đắt trước khi giữ DB connection |
| Token bucket | Ngân sách request hồi phục theo thời gian, hỗ trợ burst |
| Backpressure | Quá tải có giới hạn và phản hồi, không thêm queue vô hạn |
| SSE | HTTP stream một chiều server→client; không tự durable |
| After-commit event | Listener chỉ phát hint cho thay đổi đã commit |
| Bounded queue | Hàng đợi có sức chứa tối đa và hành vi overflow xác định |
| Schema drift | DB thực tế lệch schema contract dù Flyway history có vẻ đúng |
| Flyway migration | DDL/data upgrade có version và history |
| SKIP LOCKED | Bỏ hàng đang bị khóa khi chọn batch nền |
| MVCC / vacuum | Version row và thu hồi dead tuple; DELETE không nhất thiết shrink file |
| Readiness / liveness | Sẵn sàng nhận traffic / process còn hoạt động, mục đích khác nhau |
| RPO / RTO | Mức mất dữ liệu chấp nhận / thời gian phục hồi mục tiêu |
| PITR | Khôi phục theo thời điểm nhờ base backup và log |
| Keep-alive | Tái sử dụng kết nối HTTP để giảm socket churn |
| Warm-up | Làm nóng JVM/query/cache trước cửa sổ đo |
| Closed-loop load | Worker gửi tiếp sau khi response trước kết thúc |
| Ablation | Bật/tắt một thay đổi để xem tác động, giảm nhiễu nguyên nhân |

### 8.2. Thứ tự học để tự triển khai lại

1. HTTP, DTO, JWT và request identity; lần một request qua controller/service/repository.
2. Transaction/unique/FK/CHECK; tự tái hiện hai like song song và rollback.
3. READ COMMITTED, row lock và advisory pair lock; viết test giữ khóa rồi contender timeout.
4. Index composite, EXPLAIN ANALYZE BUFFERS và anti-join; thay H dense/sparse.
5. Projection và keyset; test boundary/cursor sai user, không trả entity trực tiếp.
6. Idempotency reservation/snapshot cùng transaction; test lost response/retry/different body.
7. Admission/quota và overload semantics; đo offered/admitted/rejected/read latency.
8. Domain event sau commit, bounded executor và REST recovery; deliberately drop hint.
9. BCrypt byte boundary, integrity mapping và secrets; test validation ở cả MVC/service.
10. Migration/drift/retention/restore; chạy trên DB mới và snapshot cũ riêng.
11. Benchmark statistics, raw/hash/provenance; tự giải thích regression thay vì giấu.
12. Production SLO/threat model và giới hạn multiinstance trước khi chọn Redis/outbox.

### 8.3. Mindmap

```mermaid
mindmap
  root((Heart_Link Phase 2))
    Correctness
      Transaction
      Pair lock
      Unique constraints
      Idempotency
    Read performance
      Projection
      Keyset
      Anti join
      Explain buffers
    Resource budget
      Rate limit
      Admission
      Bounded SSE
      Retention batch
    Recovery
      REST cursor
      Flyway drift
      Backup restore
      Image identity
    Evidence
      Unit integration
      HTTP SSE acceptance
      Raw benchmark
      Regression disclosure
```

### 8.4. Top 10 cải tiến đáng trình bày

1. Pair lock thay serialization theo user — lợi ích hot rõ, concurrency test bắt buộc.
2. Recommendation projection — giảm cột, không nhầm với chữa N+1.
3. Cursor resume — tránh quét lại, không hứa cold O(limit).
4. Idempotency snapshot — retry cùng ý định có contract.
5. Admission trước transaction — bảo vệ read và pool khi writer bão hòa.
6. Quota user/route và trusted proxy — giới hạn nguồn tải.
7. Chat hint sau commit + REST recovery — giảm idle polling của client hỗ trợ giao thức.
8. SSE bounded/lifecycle — không cho queue/connection tăng vô hạn.
9. Flyway/drift/retention — nâng cấp và dữ liệu tạm có chính sách.
10. Evidence pipeline + restore rehearsal — chứng minh đúng image/data thay vì chỉ build thành công.

Auth Unicode/error mapping là hai cải tiến correctness/security quan trọng khác; top10 là lựa chọn trình bày, không hàm ý hai mục này ít nghiêm trọng.

### 8.5. Kịch bản thuyết trình 5 phút

**0:00–0:40 — Bài toán.** “Heart_Link ghép đôi bằng like hai chiều rồi chat. Phase1 đã có transaction/auth và chạy đúng các luồng cơ bản. Mục tiêu Phase2 là giảm contention, giảm việc đọc thừa và làm quá tải/triển khai có kiểm soát.”

**0:40–1:40 — Khóa và retry.** “User-row lock khiến nhiều người thích cùng X chờ nhau. Chúng tôi chuyển sang pair transaction lock; A-X và B-X không còn cùng đơn vị khóa. Idempotency reserve/business/snapshot chung transaction cho retry. T25 hot throughput khoảng3,31lần nhưng đây là tổng bản tối ưu, không phải riêng một dòng SQL.”

**1:40–2:30 — Đọc và push.** “Projection lấy đúng id/name/bio; cursor tiếp tục thay quét lại đầu. Cold p95 giảm21,2%, còn cold dense vẫn quét sâu. Chat phát hint sau commit, REST after cursor phục hồi khi offline; runner giảm idlepoll80→0, không bao gồm fetch nội dung và frontend demo chưa tích hợp SSE.”

**2:30–3:20 — Giới hạn tài nguyên.** “Rate limit khác admission. Admission đặt trước transaction để không dùng hết pool. SSE có cap/queue/thread giới hạn. Không dùng queue RAM làm nguồn dữ liệu.”

**3:20–4:20 — Bằng chứng và kết quả âm.** “Chúng tôi chạy78unit+72IT và20Python test. T25 uniform còn giảm33,7%. Supplement có keep-alive main/candidate cải thiện uniform40,7%, nhưng không suy là đã vượt Phase1; mixedchat p95 tăng từ7,71 lên8,48ms.”

**4:20–5:00 — Vận hành và giới hạn.** “Flyway quản schema, restore kiểm digest/FK/sequence và HTTP. Đạt scope demo một instance; chưa đo production capacity/PITR. Bài học là tối ưu đúng invariant và công khai giới hạn, không chỉ đưa một con số đẹp.”

### 8.6. Kịch bản thuyết trình 15 phút

| Thời gian | Nội dung / hình dùng | Điều phải nhấn mạnh |
|---|---|---|
| 0–2phút | Phạm vi commit và sơ đồ monolith | Không so HEAD với artifact T25 như cùng version |
| 2–5phút | Sequence swipe trước/sau + code pair lock | Baseline đã chống race; đổi granularity và round trip |
| 5–7phút | Projection/keyset/EXPLAIN | Cold/resume, dense/sparse, giới hạn anti-join |
| 7–9phút | Idempotency và admission/quota | Atomic snapshot; 429 khác503; reject có chủ đích |
| 9–11phút | Chat event/SSE/REST recovery | Không gửi trước commit; bounded không đồng nghĩa durable |
| 11–13phút | Benchmark và bảng kết quả âm | Raw/sample/p95, uniform/chat regression, client WinError10055 |
| 13–14phút | Flyway/retention/restore | Image rollback khác schema restore, không RPO0 |
| 14–15phút | Backlog và kết luận | Ưu tiên đo SLO trước Redis/microservices |

Trong phần demo, chỉ mở DB test và prepared artifact. Khi hội đồng hỏi số nào của main, chỉ bảng supplement/main và verify hiện tại; khi hỏi Phase1vsPhase2, chỉ T25/provenance.

### 8.7. Ngân hàng phản biện tổng hợp (bổ sung 19 câu theo từng ISSUE)

1. **Phase1 đã có transaction sao còn chậm?** Atomicity không đảm bảo throughput. Khóa user X được chia sẻ bởi nhiều cặp không liên quan; đổi đơn vị khóa giải quyết contention, không thay nghĩa transaction.
2. **Có thể bỏ khóa vì đã unique chưa?** Unique chống trùng pair nhưng không tự bảo đảm hai transaction reciprocal đều nhìn thấy dữ liệu nhau theo đúng thời điểm. Giữ serialize theo cặp rồi query reverse-like sau lock.
3. **Hash collision phá correctness không?** Có thể serialize thêm cặp không liên quan. Match vẫn dựa ID thật và unique; test forced collision xác nhận không trộn match. Không hứa collision không thể xảy ra.
4. **Một CTE có nhả lock khi xong statement không?** pg_advisory_xact_lock thuộc transaction, giữ tới commit/rollback. Test connection khác try-lock trước/sau commit kiểm trực tiếp điều đó.
5. **Tại sao phải restore lock_timeout?** Cùng transaction còn query khác; không nên âm thầm đổi chính sách timeout của caller. Nếu lock lỗi transaction đã abort, không cố “restore thành công” rồi tiếp tục nghiệp vụ.
6. **Projection có index-only scan chắc chắn không?** Không. Chỉ giảm cột chọn; index-only còn phụ thuộc index coverage/visibility map. Xem BUFFERS/heap fetch thực tế.
7. **Keyset đảm bảo O(1) không?** Không. Cần B-tree seek, anti-join và số candidate bị loại. Keyset chủ yếu tránh lặp OFFSET/đầu lịch sử, không phép màu cho cold dense.
8. **Resume giảm42,9% có phải cùng API?** Không. Đây là Phase2 resume so proxy Phase1 cold theo plan; Phase1 chưa có resume. Phải nêu giới hạn đối chứng.
9. **SSE giảm100%request đúng chưa?** Chỉ idlepoll trong runner80→0. Có SSE handshake và REST fetch nội dung/recovery chưa tính vào chỉ tiêu đó. Staticdemo vẫnpoll7s.
10. **SSE event có bị mất không?** Có thể khi offline/overflow/processrestart. Hợp đồng là hint; REST/DB là recovery. Nếu yêu cầu durable downstream, cần outbox/broker với semantics rõ.
11. **Phase2 mới phát sau commit à?** Không. Baseline notification listener đã transactional saucommit. Phase2 bổ sung message event và tách send khỏi đường listener bằng bounded dispatch.
12. **Đâu là cơ sở quota production?** Chưa có trong T25 vì limiter tắt. Unit/IT kiểm logic quota; capacity bật limiter cần phép đo khác.
13. **Rejected request có tính là failure không?** Tùy chỉ tiêu. 429/503 dự kiến phải báo riêng offered/admitted/successful và UXretry; không xóa chúng để báo RPS đẹp.
14. **@Size72 có sai với mật khẩu tiếng Việt?** Có thể. Nó đo length chuỗi, BCrypt giới hạn UTF-8bytes. Test72/73byte mới kiểm đúng hợp đồng encoder.
15. **Refresh rotation là chức năng mới Phase2?** Không. Baseline đã conditional revoke + hash. Phase2 tăng validation/tests/retention; không nhận công của Phase1.
16. **Sau DELETE retention có tiết kiệm disk ngay không?** Không chắc. MVCC/autovacuum/bloat cần đo; batch giới hạn transaction không bảo đảm shrink file.
17. **Full verify xanh có đủ nói hết bug?** Không. Nó xác nhận test chạy qua; thiếu coverage/pentest/traffic thực vẫn là khoảng trống. Phase1 có test opt-in nên xanh mặc định càng không đủ.
18. **Giảm RPS uniform T25 đã sửa hẳn chưa?** Chưa chứng minh cùng Phase1 trên client mới. Supplement +40,7% chỉ so main/candidate riêng; không nhân phần trăm giữa hai môi trường.
19. **Lỗi transport có phải server chat lỗi không?** Lượt mới ghi WinError10055 ở main, cho thấy client socket thiếu tài nguyên. Lỗi cũ chỉURLError nên chưa quy cùng nguyên nhân. Keep-alive sạch trong3cặp, không suy không bao giờ có lỗi mạng.
20. **CPU hot tăng có mâu thuẫn tối ưu không?** Không, có thể xử lý nhiều request hơn; xem CPU/request và CPU tổng song song. Không suy tiết kiệm điện nếu chỉ đo JVM.
21. **Tại sao chưa chọn Redis hay microservices?** Một instance đủ scope, bottleneck đã xác định nằm ở query/lock/budget. Thêm distributed coordination có chi phí failure/consistency/ops, chưa có nhu cầu scale-out được chứng minh.
22. **Rollback image có cứu được schema mới không?** Chỉ nếu schema tương thích. Restore pre-change backup sang DB riêng và image phù hợp mới là đường quay dữ liệu/schema, có thể mất ghi sau snapshot.
23. **Link Git HEAD có đủ cho phản biện sau này?** Không nếu HEAD đổi. Báo cáo ghim commit và source#L, raw manifest và CIrun; đó là lý do phải ghi provenance.
24. **Có thể gọi testpass100% là coverage100%?** Không. Pass rate tính test đã chạy, coverage cần instrumentation line/branch và report riêng.
25. **Có cải thiện RAM chính xác bao nhiêu?** Chưa có paired allocation/heaplive/GC dữ liệu đủ tin cậy. Báo cáo chỉ nêu giảm cột và bound số frame, không gán phần trăm RAM.

### 8.8. Cheat Sheet trước khi báo cáo

- Commit P1 `6703b4f`; P2 T25 `72e0edd`; main report `27d4b76`.
- Kiến trúc: monolith theo module, PostgreSQL chung; không microservices/Redis runtime.
- Baseline đã atomic, có row lock, refreshhash, SSEnotification saucommit, auth participant chat.
- Hot T25:423,73→1404,43RPS; p9534,12→8,25ms.
- Cold T25:p9530,97→24,40ms; resume17,69ms là API khác baselinecold.
- Uniform T25:−33,7%RPS, không giấu. Supplement keepalive:+40,7% so main riêng.
- Mixedchat supplement:p95+10%, RPS−7,6%; chấp nhận demo không đồng nghĩa đạt SLOproduction.
- Idempotency: user/route/key + fingerprint + snapshot, cùng transaction; TTL24h default.
- Admission8 trước transaction, timeout250ms; pairlocktimeout2s; pool10 trong benchmark.
- SSEdefault256global/3user/4writer/16pending; zero-loss chỉ nhờ durable DB+RESTrecovery, không phải stream.
- FlywayV1–V3,7bảng; token/key mới được retention, dữ liệu nghiệp vụ không bị job xóa.
- Test hiện tại78unit+72IT+20Python; không có coverage%.
- Raw/hash/CI cho mọi số đo; số chưa đo phải nói chưa biết.
- Đường rolloutproduction còn SLO, capacity bật limiter, securityreview và backup/PITR.
- Khi bị hỏi “vì sao”: invariant → cơ chế → test/raw → giới hạn, không trả lời bằng tên pattern.

### 8.9. Tài liệu tham khảo chính thống

Danh sách sau dùng để học nguyên lý; **bằng chứng dự án vẫn là source và artifact trong repo**, không lấy ví dụ tài liệu bên ngoài làm benchmark Heart_Link. Một số truy xuất web trong phiên khảo sát gặp lỗi mạng; không coi nội dung ngoài repo là đã được kiểm đầy đủ phiên bản cho từng claim.

- PostgreSQL16: [Explicit Locking / Advisory Locks](https://www.postgresql.org/docs/16/explicit-locking.html) — phân biệt transaction/session lock.
- PostgreSQL16: [Transaction Isolation](https://www.postgresql.org/docs/16/transaction-iso.html) — READ COMMITTED và statement snapshot.
- PostgreSQL16: [Using EXPLAIN](https://www.postgresql.org/docs/16/using-explain.html) — cost/time/rows/buffers, tránh suy từ một plan cho mọi dataset.
- PostgreSQL16: [Indexes](https://www.postgresql.org/docs/16/indexes.html) — composite/index-only và trade-off ghi.
- PostgreSQL16: [SQL SELECT](https://www.postgresql.org/docs/16/sql-select.html) — LIMIT/OFFSET và locking clause.
- PostgreSQL16: [Backup and Restore](https://www.postgresql.org/docs/16/backup.html) — pg_dump/physicalbackup/PITR khác nhau.
- Spring Framework: [Transaction-bound Events](https://docs.spring.io/spring-framework/reference/data-access/transaction/event.html) — listener theo phase transaction.
- Spring Data JPA: [Projections](https://docs.spring.io/spring-data/jpa/reference/repositories/projections.html) — closed projection/DTO.
- Spring Boot: [Actuator](https://docs.spring.io/spring-boot/reference/actuator/index.html) — health/metrics và exposure.
- Flyway: [Documentation](https://documentation.red-gate.com/fd) — migration/history/baseline.
- Microsoft: [Windows Sockets Error Codes](https://learn.microsoft.com/en-us/windows/win32/winsock/windows-sockets-error-codes-2) — WSAENOBUFS10055.
- Python: [http.client](https://docs.python.org/3/library/http.client.html) — connection/response lifecycle.
- MDN: [Server-sent events](https://developer.mozilla.org/en-US/docs/Web/API/Server-sent_events) — giao thức và clientreconnect.
- OWASP: [Password Storage Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html) — BCryptlimit và lựa chọn hash; không thay encoder tùy ý trong task này.

### 8.10. Chỉ mục bằng chứng nội bộ và kiểm tra báo cáo

Nguồn quan trọng nhất:

- [T25](heartlink/docs/T25-Paired-Final-Benchmark.md), [T25-B](heartlink/docs/T25B-Query-Plan-Audit-and-Evidence-Index.md), [T26](heartlink/docs/T26-Performance-Gates.md).
- [T19](heartlink/docs/T19-Recommendation-Query-Plan-Matrix.md), [T20](heartlink/docs/T20-Read-Query-Tuning-and-Match-Plan-Audit.md), [T18](heartlink/docs/T18-Mixed-Chat-Capacity-Report.md).
- [T24](heartlink/docs/T24-SSE-Lifecycle-Report.md), [T27](heartlink/docs/T27-Upgrade-Schema-and-Retention-Boundary.md), [T28](heartlink/docs/T28-Batch-Cleanup-and-Backup-Restore-Runbook.md), [T32](heartlink/docs/T32-Release-Readiness.md).
- [Supplement](heartlink/docs/Supplement-Swipe-Performance.md), [workflow tests](.github/workflows/heartlink-tests.yml), [workflow staging](.github/workflows/heartlink-staging.yml).
- [T25 raw](heartlink/benchmark/results/t25-final/raw_requests.json.gz), [T26 summary](heartlink/benchmark/results/t26/summary.json), [keepalive raw](heartlink/benchmark/results/supplement-keepalive/raw_requests.json.gz).

[VERIFIED] Quy trình kiểm cuối: ghim commit trước khi đếm diff; so snippet trực tiếp `git show`; kiểm link nội bộ trỏ file/thư mục tồn tại; kiểm cân bằng code fence và explicit anchor; xem Mermaid bằng cú pháp flowchart/sequence/pie/mindmap chuẩn. [UNVERIFIED] Không có renderer Mermaid được dùng để xuất/kiểm ảnh trong lần này; kiểm cú pháp cấu trúc không thay thế render thực tế ở mọi Markdownviewer.

Không tạo một CSV/HTML/slide thứ hai: toàn bộ kết quả phân tích dành cho người dùng nằm trong file này. File ignored dưới target chỉ là output kiểm thử thông thường, không phải tài liệu bàn giao thêm.

[VERIFIED] Kiểm tra tự động cuối cùng: **37 trích đoạn** khớp từng dòng với `git show` tại commit dẫn nguồn; **0 link nội bộ hỏng**, **0 anchor mục lục thiếu**; cả **19 vấn đề có đủ 11 tiểu mục**. Có **7 khối Mermaid** và **136 code fence** cân bằng. Kiểm tra Mermaid ở mức cấu trúc văn bản; chưa render hình bằng engine Mermaid. Working tree chỉ thêm file báo cáo này, không thay đổi source nghiệp vụ.

**Kết luận và bài học chương VIII:** hiểu rõ vì sao một giải pháp đúng trong phạm vi nào sẽ bảo vệ báo cáo tốt hơn ghi nhớ phần trăm. Khi thiếu bằng chứng, chỉ ra điều kiện và phép đo cần làm là câu trả lời kỹ thuật chính xác.

## Kết luận cuối

[VERIFIED/MEASURED] Phase2 giải quyết tốt các vấn đề có phạm vi rõ: granularity khóa, snapshotretry, validation đúngbyte, budget tài nguyên, schema và kiểm thử/restore. 19đơn vị phân tích gồm13hoàn toàn,4mộtphần,2chưa giải quyết theo acceptance hẹp của báo cáo. Hiệu năng phụ thuộc workload; T25 uniform và supplement mixedchat là kết quả âm còn được giữ. Main hiện đạt kiểm thử và nghiệm thu demo backend/database, chưa phải chứng nhận productioncapacity hay bảo mật toàn diện.

Bài học thực hành: xác định invariant trước khi tối ưu; đo cùng điều kiện; giảm việc thừa trước khi thêm hạ tầng; tách hint khỏi dữ liệu durable; dùng giới hạn tài nguyên và failure contract rõ; giữ cả raw thất bại để kết luận có thể bị kiểm tra và phản biện.

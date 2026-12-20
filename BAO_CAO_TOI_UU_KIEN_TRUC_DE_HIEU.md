# Heart_Link — Tài liệu dễ hiểu để trình bày tối ưu kiến trúc Phase 2

> Mục đích: hiểu cách làm và có thể thuyết trình khoảng 7–10 phút trong môn Kiến trúc phần mềm.
> Tài liệu rút gọn từ [báo cáo chuyên sâu](PHASE_1_VS_PHASE_2_OPTIMIZATION_REPORT.md).
> Số liệu sử dụng là kết quả đã lưu và kiểm chứng trong dự án, không phải benchmark mới chạy ngày 18/12/2026.

## 1. Câu chuyện chính cần trình bày

**Phase 1 đã có nghiệp vụ hoạt động. Phase 2 tập trung giúp backend xử lý tải tốt hơn, sử dụng tài nguyên có giới hạn và dễ kiểm tra, triển khai, khôi phục hơn.**

Heart_Link là ứng dụng hẹn hò: người dùng đăng nhập, xem gợi ý, like/pass, ghép đôi khi thích nhau và nhắn tin sau khi ghép đôi.

Phase 1 đã có xác thực, transaction, khóa dữ liệu và thông báo SSE. Vì vậy, không nên nói Phase 1 “không có bảo mật” hoặc “không xử lý đồng thời”. Vấn đề là một số cách xử lý chưa phù hợp khi nhiều yêu cầu cùng đến.

**Điểm thay đổi về kiến trúc:** điều chỉnh cách các thành phần phối hợp, đơn vị khóa dữ liệu, cách gửi sự kiện và cách phân bổ tài nguyên. Dự án vẫn là một ứng dụng **monolith** — các module cùng chạy trong một backend và dùng chung PostgreSQL.

Không chuyển sang microservices hay thêm Redis. Với phạm vi nhóm 4 người, cải thiện đúng điểm nghẽn trong kiến trúc hiện tại là lựa chọn khả thi; thêm hệ thống phân tán sẽ làm tăng công việc vận hành và đồng bộ dữ liệu.

## 2. Hình dung kiến trúc trước và sau

### Phase 1

```mermaid
flowchart LR
    C[Client] --> API[Controller]
    API --> S[Service nghiệp vụ]
    S --> R[Repository]
    R --> DB[(PostgreSQL)]
    S --> N[Gửi thông báo sau commit]
    N --> C
```

Luồng chính đã được chia lớp. Tuy nhiên, khóa dữ liệu còn rộng, một số truy vấn lấy dữ liệu thừa và gửi thông báo có thể phải chờ client chậm.

### Phase 2

```mermaid
flowchart LR
    C[Client] --> G[Giới hạn tốc độ và số yêu cầu đồng thời]
    G --> API[Controller]
    API --> S[Service nghiệp vụ]
    S --> R[Khóa theo cặp và truy vấn chọn lọc]
    R --> DB[(PostgreSQL)]
    S --> E[Sự kiện sau commit]
    E --> Q[Hàng đợi có giới hạn]
    Q --> W[Nhóm luồng gửi thông báo]
    W --> C
    C --> REC[REST để lấy nội dung và phục hồi]
    REC --> S
```

**Ý nghĩa:** vẫn giữ cấu trúc nhiều lớp, nhưng bổ sung cơ chế bảo vệ trước khi vào nghiệp vụ, giảm phạm vi chờ khóa, giảm dữ liệu đọc và tách việc gửi thông báo ra khỏi đường xử lý chính.

## 3. Sáu hướng tối ưu đã triển khai

### Hướng 1. Thu hẹp phạm vi khóa khi người dùng swipe

**Vấn đề trước đây:** mỗi lần swipe, hệ thống khóa dòng dữ liệu của hai người dùng. Nếu A và B cùng thích X, cả hai yêu cầu đều cần khóa X dù đó là hai cặp khác nhau.

**Ví dụ dễ nhớ:** giống như khóa cả tòa nhà chỉ để xử lý một cuộc hẹn trong một phòng.

**Cách làm mới:** dùng **pair lock**, tức khóa theo cặp người dùng. A–X và B–X thường không phải chờ cùng một khóa; A–X và X–A phải dùng cùng khóa để xử lý like hai chiều chính xác.

```text
Trước: A → X và B → X đều tranh khóa user X.
Sau:   A → X dùng khóa cặp A–X; B → X dùng khóa cặp B–X.
       A → X và X → A vẫn được xử lý lần lượt theo cùng khóa cặp.
```

Khóa do PostgreSQL quản lý, giữ đến khi transaction kết thúc. Transaction giúp swipe, match và thông báo được lưu cùng nhau hoặc cùng hoàn tác khi lỗi.

**Bổ sung sau đó:** gộp phần lấy khóa từ 4 lần trao đổi với DB xuống 1 câu SQL. Đây chỉ là phần lấy khóa, không phải toàn bộ API swipe chỉ còn một query.

**Liên hệ môn học:** concurrency, tính nhất quán dữ liệu, giảm contention — nhiều yêu cầu tranh cùng tài nguyên.

**Câu trình bày:** “Nhóm thay đổi đơn vị đồng bộ từ người dùng sang cặp người dùng, giúp các cặp độc lập xử lý song song tốt hơn nhưng vẫn giữ đúng nghiệp vụ ghép đôi.”

Nguồn: [PairLockRepository](heartlink/src/main/java/com/example/heartlink/swipe/PairLockRepository.java), [SwipeService](heartlink/src/main/java/com/example/heartlink/swipe/SwipeService.java).

### Hướng 2. Đọc đúng dữ liệu cần thiết và hỗ trợ xem tiếp bằng cursor

**Vấn đề trước đây:** truy vấn gợi ý đọc cả đối tượng User, trong khi màn hình chỉ cần ID, tên và giới thiệu. Người dùng có lịch sử swipe dài còn có thể phải quét qua nhiều hồ sơ đã xem.

**Cách làm mới gồm hai việc:**

- **Projection:** chỉ chọn `id`, `name`, `bio`. Giống như chỉ lấy ba cột cần dùng trong bảng thay vì lấy cả dòng.
- **Cursor:** trả lại mốc ID để lần sau tiếp tục từ vị trí đã xem, thay vì bắt đầu lại từ đầu.

```text
Trước: mở danh sách → bắt đầu lại → loại các hồ sơ đã swipe → lấy đủ hồ sơ.
Sau:   xem tiếp → truyền cursor → tìm sau mốc ID → lấy trang kế tiếp.
```

Cursor giúp luồng xem tiếp. Lần mở đầu không có cursor vẫn có thể phải quét sâu nếu lịch sử đã swipe dày; nhóm chưa giải quyết triệt để trường hợp này.

**Liên hệ môn học:** tối ưu truy cập dữ liệu, giảm dữ liệu dư và thiết kế hợp đồng API phân trang.

**Câu trình bày:** “Nhóm giảm lượng dữ liệu đọc từ database và bổ sung cursor để không quét lại phần đầu khi người dùng xem tiếp danh sách.”

Nguồn: [UserRepository](heartlink/src/main/java/com/example/heartlink/repository/UserRepository.java), [RecommendationService](heartlink/src/main/java/com/example/heartlink/recommendation/RecommendationService.java).

### Hướng 3. Dùng sự kiện và hàng đợi cho thông báo/chat

**Vấn đề trước đây:** chat cần client hỏi REST định kỳ để phát hiện tin mới. Luồng gửi thông báo SSE vốn có còn gọi gửi trực tiếp đến từng kết nối; client chậm có thể làm việc gửi kéo dài.

**Cách làm mới:**

1. Lưu dữ liệu thành công vào database.
2. Sau khi transaction commit, phát sự kiện.
3. Đưa thông báo vào hàng đợi có giới hạn.
4. Nhóm luồng gửi riêng đẩy một **hint** — tín hiệu có dữ liệu mới — đến client.
5. Client dùng REST để lấy nội dung; nếu mất kết nối, dùng cursor để lấy phần còn thiếu.

**Ví dụ:** ứng dụng báo “có tin nhắn mới”, rồi client lấy tin từ database thông qua API. Thông báo có thể bị lỡ, nhưng dữ liệu tin nhắn vẫn tồn tại để lấy lại.

**Điểm cần nói đúng:** Phase 1 đã có thông báo sau commit. Phase 2 bổ sung sự kiện cho chat và tách việc gửi bằng hàng đợi/luồng có giới hạn. Không nên nói “Phase 2 mới bắt đầu dùng event”.

**Liên hệ môn học:** kiến trúc hướng sự kiện trong nội bộ ứng dụng, xử lý bất đồng bộ, giảm phụ thuộc vào tốc độ bên nhận, khả năng phục hồi.

**Câu trình bày:** “Nhóm tách việc lưu nghiệp vụ và việc gửi tín hiệu đến client. Database giữ dữ liệu chính thức; SSE chỉ hỗ trợ phát hiện thay đổi nhanh hơn.”

**Giới hạn:** backend và runner thử nghiệm đã có luồng này; frontend demo hiện vẫn polling 7 giây, chưa tích hợp đầy đủ chat SSE.

Nguồn: [ChatService](heartlink/src/main/java/com/example/heartlink/chat/ChatService.java), [NotificationStream](heartlink/src/main/java/com/example/heartlink/notification/NotificationStream.java).

### Hướng 4. Giới hạn tài nguyên để tránh một luồng làm quá tải cả hệ thống

Trước đây không có đầy đủ cơ chế kiểm soát lượng yêu cầu đi vào. Nhiều yêu cầu ghi cùng lúc có thể chiếm connection DB, khiến yêu cầu đọc cũng chậm theo.

Phase 2 bổ sung ba lớp bảo vệ:

| Cơ chế | Hiểu đơn giản | Khi quá giới hạn |
|---|---|---|
| Rate limit | Một người không gửi quá nhiều yêu cầu trong một khoảng thời gian | Trả HTTP 429 |
| Admission control | Chỉ cho một số yêu cầu swipe xử lý đồng thời, trước khi mở transaction | Trả HTTP 503 có mã lỗi rõ |
| Bounded queue/connection | Giới hạn hàng đợi và kết nối SSE | Từ chối/đóng kết nối theo chính sách, client phục hồi bằng REST |

Cấu hình mặc định được triển khai: tối đa 8 swipe đang xử lý; SSE tối đa 256 kết nối toàn hệ thống, 3 kết nối/người, 4 luồng gửi và 16 frame chờ/kết nối. Đây là cấu hình giới hạn, **không phải kết quả chứng minh chịu được bao nhiêu người dùng production**.

**Ví dụ:** giống nhà hàng có số bàn và chỗ chờ hữu hạn. Khách đến quá đông được báo chờ/thử lại, thay vì nhận hết rồi mọi người đều không được phục vụ.

**Liên hệ môn học:** giới hạn tài nguyên, bulkhead — cô lập ngân sách xử lý — và kiểm soát quá tải.

**Câu trình bày:** “Nhóm ưu tiên hệ thống còn phục vụ được khi quá tải: giới hạn yêu cầu ghi trước khi giữ tài nguyên DB, để luồng đọc không bị kéo chậm hoàn toàn.”

Nguồn: [các thành phần traffic](heartlink/src/main/java/com/example/heartlink/common/traffic/), [cấu hình SSE](heartlink/src/main/java/com/example/heartlink/notification/NotificationStreamProperties.java).

### Hướng 5. Giúp client gửi lại yêu cầu một cách an toàn

**Vấn đề:** server lưu swipe thành công nhưng điện thoại mất mạng trước khi nhận kết quả. Client gửi lại thì nhận lỗi “đã swipe”, không biết kết quả ban đầu là gì. Phase 1 đã ngăn bản ghi swipe trùng, nhưng chưa có cơ chế trả lại cùng phản hồi cho retry.

**Cách làm mới:** hỗ trợ **idempotency key** — mã đại diện cho một yêu cầu. Server lưu kết quả cùng transaction nghiệp vụ.

```text
Lần 1: key K + like X → xử lý và lưu phản hồi.
Lần 2: key K + like X → trả lại phản hồi đã lưu.
        key K + nội dung khác → báo xung đột.
```

**Liên hệ môn học:** thiết kế API đáng tin cậy khi mạng có lỗi; đảm bảo dữ liệu và phản hồi đã lưu nhất quán.

**Câu trình bày:** “Nhóm không chỉ chống dữ liệu trùng mà còn lưu kết quả để client retry cùng yêu cầu có thể nhận lại phản hồi ban đầu.”

**Giới hạn:** cơ chế replay có thời hạn lưu; không phải đảm bảo gửi đúng một lần vĩnh viễn trong mọi tình huống mạng.

Nguồn: [IdempotentSwipeService](heartlink/src/main/java/com/example/heartlink/swipe/IdempotentSwipeService.java).

### Hướng 6. Làm database và quá trình triển khai dễ kiểm soát hơn

| Trước | Đã triển khai trong Phase 2 | Giá trị |
|---|---|---|
| Hibernate tự cập nhật cấu trúc DB lúc chạy | Flyway quản lý migration V1–V3; kiểm tra schema khi startup | Biết DB được nâng cấp qua những bước nào, phát hiện sai lệch |
| Chưa có job retention tương đương | Dọn token/key hết hạn theo batch, có timeout | Hạn chế dữ liệu tạm tích lũy; không xóa dữ liệu chat/match |
| Một số test DB chỉ chạy khi bật biến môi trường | CI bắt buộc chạy integration test và cấm skip/lỗi | Tránh build xanh nhưng chưa kiểm tra DB |
| Chưa có diễn tập release/restore tương đương | Build image gắn commit, kiểm health, backup/restore và smoke API | Có bằng chứng triển khai và khôi phục dữ liệu |

Ngoài ra đã sửa validation mật khẩu theo số byte UTF-8 của BCrypt, phân loại đúng lỗi email trùng và yêu cầu cấu hình JWT phù hợp.

**Liên hệ môn học:** khả năng triển khai, kiểm thử, bảo trì và phục hồi cũng là thuộc tính chất lượng kiến trúc, không chỉ tốc độ xử lý.

**Câu trình bày:** “Phase 2 bổ sung quy trình nâng cấp, kiểm tra và khôi phục. Nhóm có thể chứng minh đúng phiên bản ứng dụng và dữ liệu sau khi restore, thay vì chỉ nói ứng dụng build thành công.”

Nguồn: [migration](heartlink/src/main/resources/db/migration/), [hồ sơ nghiệm thu T32](heartlink/docs/T32-Release-Readiness.md).

## 4. Bảng số liệu trước–sau nên đưa vào slide

### 4.1. So sánh Phase 1 và Phase 2 trong benchmark T25

**Cách hiểu hai chỉ số chính:**

- **RPS:** số request thành công mỗi giây; cao hơn nghĩa là xử lý được nhiều yêu cầu hơn trong bài đo.
- **p95:** mốc thời gian mà 95% request có latency không vượt quá; thấp hơn thường tốt hơn. Đây không phải thời gian trung bình hay request chậm nhất.

| Bài đo / chỉ số | Phase 1 | Phase 2 | Nhận xét |
|---|---:|---:|---|
| Nhiều người cùng swipe một hồ sơ — RPS | 423,73 | 1.404,43 | Tăng **231,4%**, đạt khoảng **3,31 lần** |
| Cùng bài đo trên — p95 | 34,12 ms | 8,25 ms | Giảm **75,8%** |
| Gợi ý lần đầu, lịch sử 20.000 swipe — p95 | 30,97 ms | 24,40 ms | Giảm **21,2%** |
| Đọc chat khi chạy cùng swipe — p95 | 19,64 ms | 6,82 ms | Giảm khoảng **65,3%** |
| Swipe phân bố nhiều hồ sơ — RPS | 1.630,34 | 1.081,62 | **Giảm 33,7%**, là kết quả chưa tốt |
| REST polling lúc chat rảnh trong runner, mỗi lượt | 80 request | 0 request | Không còn idle polling trong runner SSE; chưa tính REST lấy nội dung sau hint |

**Câu kết luận phù hợp:** “Phase 2 cải thiện rõ bài toán tranh chấp trên một hồ sơ nổi bật, đọc gợi ý và chat hỗn hợp. Tuy nhiên, không phải mọi bài đo đều tốt hơn; swipe phân bố đều còn giảm throughput.”

**Điều kiện đo:** cùng máy local Windows, PostgreSQL 17.4, Java 21, 200.000 người dùng giả lập, 8 worker phát tải; warm-up 5 giây, đo 30 giây/case, chạy 3 lượt mỗi phiên bản. Bảng lấy trung vị 3 lượt. Rate limiter tắt ở cả hai bản, Phase 2 giữ admission cap 8.

Mốc code: Phase 1 `6703b4f`, Phase 2 của phép đo T25 `72e0edd`. Đây không phải benchmark phát lại toàn bộ main ngày hôm nay.

Nguồn: [T26 — diễn giải kết quả](heartlink/docs/T26-Performance-Gates.md), [summary máy đọc được](heartlink/benchmark/results/t26/summary.json).

### 4.2. Phép đo bổ sung sau khi giảm 4 xuống 1 lần gọi DB để lấy khóa

**Bảng này so Phase 2 trước và sau tối ưu bổ sung, không phải so Phase 1 với Phase 2.**

| Chỉ số | Phase 2 trước bổ sung | Sau bổ sung | Thay đổi |
|---|---:|---:|---:|
| Swipe phân bố nhiều hồ sơ — RPS | 545,89 | 768,11 | **+40,7%** |
| Cùng bài đo — p95 | 18,81 ms | 13,12 ms | **−30,3%** |
| CPU app trên một request thành công, cùng bài đo | 3,766 ms | 2,591 ms | **−31,2%** |
| Nhiều người cùng swipe một hồ sơ — RPS | 608,22 | 739,72 | **+21,6%** |
| Đọc chat khi chạy cùng swipe — p95 | 7,71 ms | 8,48 ms | **+10,0%**, vẫn có đánh đổi |
| Cùng luồng đọc chat — RPS | 695,30 | 642,50 | **−7,6%** |

Ba cặp chạy xen kẽ hai phiên bản, cùng client HTTP keep-alive; tổng **433.735 request**, không có lỗi HTTP/transport ngoài dự kiến. PostgreSQL 16.16 Docker và cách dùng kết nối client khác T25, nên không so trực tiếp các giá trị tuyệt đối giữa hai bảng.

**Không nên nói:** “Tăng 40,7% nên chắc chắn đã khắc phục mức giảm 33,7% của T25.” Hai tỷ lệ đến từ hai thí nghiệm khác nhau; cần đo lại Phase 1 và bản mới trong cùng điều kiện để kết luận đó.

Nguồn: [báo cáo bổ sung](heartlink/docs/Supplement-Swipe-Performance.md), [comparison.json](heartlink/benchmark/results/supplement-keepalive/comparison.json).

### 4.3. Bằng chứng về độ đúng và vận hành

| Kiểm chứng | Kết quả đã ghi nhận |
|---|---|
| Unit test Java | 78 test đạt |
| Integration test Java với DB | 72 test đạt |
| Python test công cụ và kiểm toán benchmark | 20 test đạt |
| Correctness trong bài reciprocal/duplicate T25, mỗi lượt | 1.000 match, 2.000 notification; kiểm số notification sai bằng 0 |
| Diễn tập restore | Kiểm dữ liệu 7 bảng khớp, 10 quan hệ FK không có bản ghi mồ côi; API sau restore đạt |

Đây là kết quả kiểm chứng được ghi trong hồ sơ ngày 14/12/2026, không có nghĩa coverage 100% hoặc hệ thống không còn lỗi. Test tăng thêm chủ yếu giúp kiểm các tình huống concurrent, rollback, retry, quyền chat và phục hồi.

## 5. Cách nói đúng về những hạn chế còn lại

Nên tự nêu ngắn gọn để thể hiện hiểu hệ thống:

1. **Hiệu năng có đánh đổi:** uniform T25 còn giảm; chat mixed ở phép đo bổ sung vẫn chậm hơn một chút. Chưa có một tỷ lệ “cải thiện chung cho cả hệ thống”.
2. **Cursor không chữa hết cold query:** xem tiếp tốt hơn, nhưng mở danh sách lần đầu với lịch sử dày vẫn có thể tốn truy vấn.
3. **Frontend demo chưa dùng hết backend:** vẫn polling, nên không lấy kết quả runner SSE để nói giao diện hiện tại đã hết polling.
4. **Scope một instance:** hàng đợi SSE và bộ đếm quota ở bộ nhớ của một backend; chưa xác nhận mở rộng nhiều instance.
5. **Chưa kết luận production:** số đo local chưa chứng minh tải người dùng thật, bảo mật toàn diện hoặc khả năng khôi phục không mất dữ liệu.

## 6. Dàn ý trình bày 7–10 phút

| Thời lượng | Nội dung | Ý cần nhớ |
|---|---|---|
| 1 phút | Giới thiệu hệ thống và mục tiêu | Phase 1 có nghiệp vụ; Phase 2 cải thiện thuộc tính chất lượng |
| 1 phút | Hai sơ đồ kiến trúc | Vẫn monolith, bổ sung budget tài nguyên và đường sự kiện |
| 2 phút | Pair lock và truy vấn/cursor | Giảm phạm vi chờ; giảm dữ liệu dư và quét lại |
| 2 phút | Event/queue, admission và idempotency | Tách việc gửi, giới hạn tải, retry có kết quả rõ |
| 1–2 phút | Bảng trước–sau | Nhấn hot 3,31 lần; nêu cả uniform giảm 33,7% |
| 1–2 phút | Kiểm thử, restore và giới hạn | Có bằng chứng đúng/sai; không chỉ chạy nhanh; biết phần chưa xong |

### Đoạn mở đầu có thể dùng trực tiếp

“Nhóm em nhận hệ thống Heart_Link ở Phase 1 đã có các chức năng đăng nhập, gợi ý, swipe, match và chat. Sang Phase 2, nhóm giữ kiến trúc monolith và tập trung cải thiện hiệu năng, độ ổn định và khả năng bảo trì. Các hướng chính là thu hẹp khóa dữ liệu, tối ưu truy vấn, xử lý thông báo qua sự kiện và hàng đợi, giới hạn tài nguyên, hỗ trợ retry an toàn và bổ sung quy trình kiểm thử, quản lý database, khôi phục.”

### Đoạn kết có thể dùng trực tiếp

“Kết quả rõ nhất là throughput ở bài nhiều người cùng swipe một hồ sơ tăng khoảng 3,31 lần, p95 giảm 75,8%. Tuy nhiên, nhóm không kết luận mọi trường hợp đều nhanh hơn: uniform ở T25 còn giảm và chat trong phép đo bổ sung có đánh đổi. Bài học là tối ưu phải dựa vào điểm nghẽn thực tế, giữ đúng nghiệp vụ và có số liệu kiểm chứng, thay vì chỉ thay công nghệ.”

## 7. Tám câu hỏi phản biện dễ gặp

**1. Vẫn monolith thì có được xem là tối ưu kiến trúc không?**  
Có. Kiến trúc còn bao gồm cách đồng bộ dữ liệu, điều phối xử lý, phân bổ tài nguyên và ranh giới phụ thuộc. Pair lock, bounded queue và admission thay đổi các quyết định đó, dù chưa tách dịch vụ.

**2. Vì sao không chuyển sang microservices?**  
Các điểm nghẽn đã thấy nằm ở khóa DB, truy vấn và ngân sách xử lý. Chia dịch vụ không tự sửa chúng, còn phát sinh đồng bộ dữ liệu và vận hành phân tán. Nhóm chọn giải pháp phù hợp phạm vi.

**3. Bỏ khóa để chạy nhanh hơn được không?**  
Không nên. Hai like ngược chiều phải được phối hợp để tạo match đúng. Nhóm thu hẹp khóa sang cặp, không bỏ yêu cầu nhất quán.

**4. SSE bị mất tín hiệu thì có mất tin nhắn không?**  
Tin được lưu trong database trước khi phát hint. Client cần dùng REST cursor để lấy lại tin còn thiếu. SSE ở đây không thay thế lưu trữ dữ liệu.

**5. Rate limit khác admission control thế nào?**  
Rate limit kiểm số yêu cầu theo thời gian; admission kiểm số yêu cầu đang xử lý đồng thời. Một cái hạn chế gửi quá nhanh, một cái hạn chế chiếm tài nguyên cùng lúc.

**6. Vì sao số request idle về 0 nhưng client vẫn cần REST?**  
Client không phải hỏi liên tục lúc không có tin. Khi có hint hoặc cần phục hồi, nó vẫn gọi REST lấy nội dung. Số 0 chỉ áp dụng idle polling trong runner thử nghiệm.

**7. Có phải mọi index đều được thêm ở Phase 2 không?**  
Không. Phase 1 đã có nhiều unique/index quan trọng. Phase 2 cải thiện cách truy vấn và quản lý schema, không được nhận tất cả index là cải tiến mới.

**8. Có thể nói hệ thống đã chịu được 1.400 người dùng không?**  
Không. Khoảng 1.400 là request thành công mỗi giây trong một workload local cụ thể, không phải số người dùng đồng thời. Cần mô hình hành vi người dùng và môi trường thật để quy đổi.

## 8. Tờ ôn tập nhanh

| Từ khóa | Một câu để nhớ |
|---|---|
| Monolith | Một backend, nhiều module nghiệp vụ, chung database |
| Pair lock | Cặp độc lập được chạy song song; cặp đảo chiều dùng chung khóa |
| Projection | Chỉ đọc cột cần dùng |
| Cursor | Xem tiếp sau mốc đã nhận |
| Event sau commit | Chỉ báo thay đổi sau khi dữ liệu lưu thành công |
| Bounded queue | Hàng đợi có trần, không tăng vô hạn |
| Admission | Kiểm soát lượng việc vào vùng xử lý đắt |
| Idempotency | Retry cùng key nhận lại kết quả trong thời hạn lưu |
| Flyway | Nâng cấp cấu trúc database theo phiên bản |
| p95 / RPS | Độ trễ của phân phối / số request thành công mỗi giây |

**Bốn số cần nhớ:** hot RPS **423,73 → 1.404,43**; hot p95 **34,12 → 8,25 ms**; cold p95 **30,97 → 24,40 ms**; uniform RPS **giảm 33,7%** ở T25.

Nếu bị hỏi sâu hơn, mở [báo cáo chuyên sâu](PHASE_1_VS_PHASE_2_OPTIMIZATION_REPORT.md) để xem code Before/After, commit và bằng chứng từng vấn đề. Không cần học thuộc toàn bộ code để trình bày được quyết định kiến trúc và đánh đổi của nhóm.

# Tài liệu học Phase 2 — Heart_Link

## Mục tiêu

Tài liệu này trình bày kiến thức cần nắm về các thay đổi Phase 2 của Heart_Link. Nội dung tập trung vào kiến trúc, cơ chế xử lý, mục đích của từng thay đổi, số liệu benchmark và giới hạn kết luận. Không dùng ví dụ giả lập để thay thế mô tả kỹ thuật.

Nguồn đối chiếu chính: [báo cáo so sánh Phase 1 và Phase 2](PHASE_1_VS_PHASE_2_OPTIMIZATION_REPORT.md), các báo cáo T09–T32 trong `heartlink/docs/`, mã nguồn backend và kết quả benchmark trong `heartlink/benchmark/results/`.

## 1. Bối cảnh hệ thống

Heart_Link là backend cho ứng dụng hẹn hò. Các chức năng nghiệp vụ gồm đăng ký và đăng nhập, quản lý hồ sơ, lấy hồ sơ gợi ý, gửi lượt like/pass, tạo match khi có like hai chiều, gửi và đọc tin nhắn, hủy match, đọc thông báo và nhận sự kiện qua SSE.

Hệ thống vẫn là một ứng dụng monolith chia module theo nghiệp vụ. Các module chạy trong cùng ứng dụng Spring Boot và dùng chung PostgreSQL. Phase 2 không chuyển hệ thống sang microservices và không thêm Redis hoặc Kafka làm thành phần runtime.

Luồng xử lý tổng quát:

```text
HTTP request → xác thực JWT → controller → service → repository/JDBC → PostgreSQL
```

Controller tiếp nhận và kiểm tra request ở ranh giới API. Service thực hiện quy tắc nghiệp vụ và điều phối transaction. Repository hoặc JDBC thực hiện truy vấn. Dữ liệu trả ra API được giới hạn bằng DTO/projection.

## 2. Phân biệt phạm vi Phase 1 và Phase 2

Phase 1 đã có các luồng nghiệp vụ chính, transaction cho thao tác ghi, khóa khi xử lý swipe, JWT, BCrypt, refresh token, kiểm tra quyền chat và một số xử lý notification sau commit. Vì vậy, không nên mô tả Phase 1 là không có bảo vệ đồng thời hoặc không có xác thực.

Phase 2 tập trung vào các thay đổi sau:

- thu hẹp phạm vi khóa swipe từ user sang cặp user;
- giới hạn dữ liệu truy vấn và hỗ trợ cursor cho recommendation;
- thêm hợp đồng idempotency cho retry swipe;
- giới hạn tần suất và số swipe đang chạy đồng thời;
- mở rộng sự kiện chat qua SSE và giới hạn tài nguyên stream;
- quản lý schema, kiểm tra drift và dọn dữ liệu tạm theo batch;
- mở rộng test, benchmark, CI, staging smoke, rollback và backup/restore rehearsal.

## 3. Đồng thời, transaction và khóa swipe

### 3.1. Đồng thời và tính đúng đắn

Đồng thời là việc nhiều request được xử lý trong những khoảng thời gian chồng lấn. Khi các request đọc hoặc ghi cùng dữ liệu, thứ tự thực thi có thể ảnh hưởng kết quả nghiệp vụ. Hệ thống cần cơ chế đồng bộ để bảo đảm invariants, tức các điều kiện dữ liệu luôn phải đúng.

Transaction gom nhiều thao tác database thành một đơn vị nguyên tử. Nếu toàn bộ thao tác thành công, transaction commit. Nếu một thao tác thất bại, transaction rollback để loại bỏ các thay đổi dở dang.

Với swipe hai chiều, invariant quan trọng là chỉ tạo một match hợp lệ cho cặp user khi cả hai đã like nhau. Swipe, match và các bản ghi thông báo liên quan phải được ghi theo transaction phù hợp.

### 3.2. Khóa Phase 1 và điểm nghẽn

Baseline Phase 1 khóa dòng user theo cặp user có ID được sắp thứ tự. Cách này bảo vệ thao tác đồng thời liên quan đến cùng user và tránh một số race condition. Tuy nhiên, phạm vi khóa rộng hơn đơn vị nghiệp vụ cần tuần tự hóa: hai cặp khác nhau có thể phải chờ nếu cùng chứa một user nổi tiếng.

### 3.3. Pair advisory transaction lock ở Phase 2

Phase 2 sử dụng PostgreSQL transaction-scoped advisory lock được tạo từ hai ID user đã chuẩn hóa theo thứ tự. Hai chiều của cùng cặp tạo cùng khóa. Các cặp khác nhau thường có khóa khác nhau và có thể tiến hành song song. Khóa transaction được PostgreSQL tự giải phóng khi transaction commit hoặc rollback.

Khóa advisory dựa trên hash có thể va chạm. Va chạm chỉ có thể khiến một cặp phải chờ thêm; việc xác định cặp, kiểm tra like ngược và tạo match vẫn dựa trên ID thật cùng các ràng buộc dữ liệu. Ràng buộc unique ở database tiếp tục là lớp bảo vệ chống dữ liệu trùng.

Pair lock không loại bỏ transaction và không loại bỏ mọi khả năng chờ. Nó thay đổi đơn vị tuần tự hóa để phù hợp hơn với invariant của swipe. Timeout khóa được cấu hình để request không chờ vô hạn.

## 4. Recommendation: projection, keyset và cursor

### 4.1. Projection

Projection trả về tập trường cần thiết thay vì hydrate toàn bộ entity User. Trong recommendation, dữ liệu đọc được giới hạn vào các trường phục vụ kết quả API như ID, tên và bio.

Tác dụng trực tiếp là giảm lượng cột đọc, object tạo trong ứng dụng và dữ liệu chuyển giữa database với backend. Projection không tự bảo đảm index-only scan. Kế hoạch truy vấn còn phụ thuộc index, selectivity, visibility map, vacuum và heap fetch.

### 4.2. Keyset pagination và cursor

Offset pagination xác định trang bằng cách bỏ qua một số dòng đầu. Khi lịch sử lớn, database có thể phải duyệt qua nhiều dòng bị bỏ qua. Keyset pagination tiếp tục dựa trên khóa/thứ tự đã đọc, thường là ID hoặc cặp trường sắp xếp ổn định.

Cursor là trạng thái cần thiết để tiếp tục đọc từ vị trí trước. Hợp đồng cursor phải xác định được thứ tự, giới hạn trang, cách mã hóa/kiểm tra cursor và hành vi khi cursor không hợp lệ.

Keyset giảm công việc lặp lại do offset lớn và hỗ trợ resume. Nó không bảo đảm thời gian truy vấn luôn là O(limit): truy vấn vẫn cần loại hồ sơ đã swipe, hồ sơ không hợp lệ và các dòng không thỏa điều kiện. Cold dense workload vẫn có thể phải xét nhiều candidate.

## 5. Idempotency cho swipe retry

Idempotency cung cấp hợp đồng để một ý định được gửi lại không bị xử lý như một ý định mới. Request có thể mang idempotency key. Backend gắn key với user, fingerprint của request và snapshot phản hồi.

Quy trình ở mức khái niệm:

1. Xác thực request và kiểm tra key/fingerprint.
2. Đăng ký key hoặc xác định key đã tồn tại.
3. Nếu key đã được xử lý với cùng nội dung, trả snapshot trước đó.
4. Nếu là key mới, thực hiện nghiệp vụ swipe.
5. Lưu kết quả phản hồi cùng transaction nghiệp vụ.

Key dùng lại với fingerprint khác phải bị từ chối để không gắn nhầm một kết quả cũ với request khác. Reservation, nghiệp vụ và snapshot cần có tính nguyên tử. Retention cho idempotency key có thời hạn; sau khi hết hạn, hợp đồng replay không còn được đảm bảo vô thời hạn.

Idempotency xử lý retry của request có key. Request không có key vẫn tuân theo hợp đồng swipe thông thường.

## 6. Bảo vệ tài nguyên: rate limit và admission control

### 6.1. Rate limit

Rate limit giới hạn tần suất request theo user hoặc route. Cấu hình dùng token bucket: mỗi nhóm có dung lượng token, token được nạp lại theo chu kỳ; request hợp lệ tiêu thụ token. Khi vượt quota, server trả HTTP 429 và thông tin thời gian thử lại phù hợp.

State limiter trong cấu hình hiện tại là process-local và có giới hạn số entry cùng TTL dọn trạng thái nhàn rỗi. Điều đó có nghĩa quota không tự đồng bộ giữa nhiều instance. Khi scale nhiều instance, cần một thiết kế phân tán hoặc chấp nhận quota theo từng instance.

Proxy trust được cấu hình riêng để chỉ dùng forwarded client IP từ proxy đã tin cậy. Nếu tin mọi header do client gửi, người dùng có thể giả mạo IP.

### 6.2. Swipe admission control

Admission control giới hạn số request swipe đang chạy đồng thời. Permit được lấy trước khi mở transaction, giúp request bị từ chối không chiếm connection database trong thời gian chờ admission. Permit phải được giải phóng ở cả đường thành công lẫn exception.

Quá tải admission trả HTTP 503 theo cấu hình retry-after. 429 biểu thị quota tần suất; 503 ở đây biểu thị không nhận thêm công việc swipe đồng thời.

Rate limit và admission kiểm soát hai chiều tải khác nhau. Chúng không thay thế connection pool, timeout, giám sát hoặc phép đo capacity.

## 7. Chat notification: SSE, dispatch giới hạn và REST recovery

SSE là một kết nối HTTP lâu dài theo chiều server gửi sự kiện xuống client. Phase 2 dùng sự kiện `message_created` làm hint cho client biết có cập nhật. Nội dung và quyền truy cập vẫn được kiểm tra qua REST API.

Sự kiện được phát sau khi transaction lưu message commit. Do đó client không nhận thông báo về dữ liệu chưa commit. Việc dispatch được đưa ra khỏi đường xử lý ghi bằng bounded dispatcher; số connection, số connection mỗi user, writer thread và pending event mỗi connection đều có giới hạn.

Stream trong bộ nhớ có thể mất sự kiện khi client offline, queue đầy hoặc process dừng. Vì vậy SSE không phải nguồn dữ liệu bền vững. Client dùng REST cursor để lấy delta và phục hồi sau reconnect. Database vẫn là nguồn sự thật.

Kết quả runner T25 giảm idle REST polling từ 80 request mỗi lượt xuống 0 trong workload đó. Chỉ tiêu này không gồm REST fetch sau hint, handshake SSE hoặc mọi hành vi của frontend demo hiện tại.

## 8. Xác thực đầu vào và dữ liệu tài khoản

BCrypt giới hạn mật khẩu theo số byte UTF-8, không chỉ theo số ký tự Unicode. Hai chuỗi cùng số ký tự có thể có độ dài UTF-8 byte khác nhau. Phase 2 bổ sung kiểm tra đúng giới hạn byte trước khi gọi BCrypt và kiểm thử các biên Unicode.

Phase 2 cũng cải thiện phân loại lỗi khi đăng ký để không diễn giải mọi lỗi integrity database thành email đã tồn tại. Đây là cải thiện correctness và thông báo lỗi; nó không thay đổi việc Phase 1 đã có BCrypt, JWT và refresh token hash/rotation.

## 9. Schema migration, drift và retention

### 9.1. Flyway và Hibernate validation

Flyway áp dụng migration có phiên bản theo thứ tự. Cấu hình protected profile dùng Hibernate `ddl-auto=validate`: Hibernate kiểm tra mapping entity với schema, không tự sửa schema. Blind baseline, destructive demo seed và SQL init không phù hợp bị chặn ở protected profile.

Schema drift validator kiểm tra các cấu trúc hợp đồng bổ sung như constraint và index sau migration. Migration V1–V3 tạo schema hiện hành với 7 bảng. Đổi schema cần migration mới và kiểm chứng tương thích, không sửa database tùy tiện ngoài lịch sử migration.

### 9.2. Retention theo batch

Retention giới hạn dọn refresh token bị revoke và idempotency key hết hạn. Job xóa theo batch có giới hạn kích thước, số batch, transaction timeout và cơ chế tránh chạy chồng. Bảng nghiệp vụ như users, swipes, matches, messages và notifications không thuộc phạm vi xóa của job này.

Xóa hàng không đồng nghĩa file database giảm ngay dung lượng. PostgreSQL cần quản lý MVCC/autovacuum; mức reclaim dung lượng phải đo riêng.

## 10. Kiểm thử, staging và khôi phục

Các kiểm tra trong dự án bao gồm unit test cho logic riêng, integration test với PostgreSQL cho hành vi database/HTTP, test benchmark tooling, staging smoke và release rehearsal.

Staging smoke kiểm tra các trường hợp cấu hình, health/readiness và luồng HTTP. Release rehearsal lưu snapshot, restore sang database riêng, so sánh row count, digest, constraint, orphan và sequence, sau đó kiểm tra một số luồng ứng dụng trên dữ liệu phục hồi.

Rollback image và restore database là hai việc khác nhau. Đổi ứng dụng về image cũ không tự hoàn tác schema hoặc dữ liệu đã ghi. Khả năng rollback phụ thuộc tương thích schema và quy trình backup/restore. Bằng chứng hiện có thuộc phạm vi demo/staging một instance; không chứng minh RPO=0, PITR, production SLO hay capacity production.

## 11. Benchmark và cách đọc kết quả

RPS là số request trong một giây. Offered RPS đếm request client đưa ra; successful RPS đếm phản hồi thành công. Hai đại lượng khác nhau khi có lỗi hoặc request bị từ chối.

p50 là trung vị thời gian phản hồi. p95 là mốc mà 95% mẫu có latency bằng hoặc thấp hơn. p95 không phải trung bình và không biểu thị request chậm nhất.

Kết quả T25 là trung vị của ba lượt paired workload trong môi trường kiểm thử cụ thể. Số liệu chính:

| Workload / chỉ tiêu | Phase 1 | Phase 2 | Diễn giải |
|---|---:|---:|---|
| Hot swipe successful RPS | 423,73 | 1.404,43 | Tăng khoảng 231,4% trong workload T25 |
| Hot swipe p95 | 34,12 ms | 8,25 ms | Giảm khoảng 75,8% |
| Cold recommendation p95, H=20.000 | 30,97 ms | 24,40 ms | Giảm khoảng 21,2% |
| Mixed chat read p95 | 19,64 ms | 6,82 ms | Giảm khoảng 65,3% |
| Read-only chat RPS | 632,63 | 865,72 | Tăng khoảng 36,8% |
| Uniform swipe successful RPS | 1.630,34 | 1.081,62 | Giảm khoảng 33,7% |

Uniform swipe regression cần được báo cáo cùng kết quả tốt. Một phép đo bổ sung main/candidate sử dụng HTTP keep-alive cho kết quả uniform RPS tăng 40,7% so với main của chính phép đo đó. Phép bổ sung không phải Phase 1 so với Phase 2, nên không được nhân hai tỷ lệ để tuyên bố regression T25 đã được sửa.

T25 không chứng minh capacity production. Môi trường benchmark khác production về phần cứng, mạng, database và phân bố workload. Trong T25, limiter tắt; số đo không xác lập capacity khi limiter bật. Các số đo SSE cũng có giới hạn về thời gian và số kết nối.

## 12. Kết quả cần ghi nhớ

1. Phase 1 ưu tiên hoàn thiện nghiệp vụ và tính đúng đắn; Phase 2 tối ưu tải và khả năng vận hành trong phạm vi đã xác định.
2. Pair lock thu hẹp phạm vi đồng bộ hóa; transaction vẫn cần để giữ nghiệp vụ nguyên tử.
3. Projection giảm dữ liệu đọc; cursor giảm việc tiếp tục từ đầu; cả hai không đảm bảo truy vấn luôn nhanh với dữ liệu dày đặc.
4. Idempotency làm retry có hợp đồng và lưu snapshot cùng nghiệp vụ.
5. Rate limit kiểm soát tần suất; admission kiểm soát số request đang chạy.
6. SSE là kênh hint có giới hạn; REST và database đảm nhiệm dữ liệu bền vững và phục hồi.
7. Flyway, schema validation, retention và rehearsal tăng khả năng kiểm soát thay đổi và phục hồi.
8. Kết quả benchmark phải gắn với workload và môi trường; Phase 2 có cải thiện và có regression.

## 13. Thuật ngữ kỹ thuật

| Thuật ngữ | Nội dung |
|---|---|
| Backend | Phần ứng dụng xử lý request, nghiệp vụ và truy cập dữ liệu |
| API | Hợp đồng request/response giữa client và backend |
| Transaction | Nhóm thao tác database commit hoặc rollback như một đơn vị |
| Concurrency | Nhiều thao tác có thời gian thực thi chồng lấn |
| Lock | Cơ chế đồng bộ để bảo vệ dữ liệu trước thao tác cạnh tranh |
| Invariant | Điều kiện dữ liệu phải luôn đúng |
| Projection | Truy vấn chỉ trả về một tập trường cần thiết |
| Keyset pagination | Phân trang tiếp tục theo khóa/thứ tự thay vì bỏ qua offset lớn |
| Cursor | Trạng thái vị trí dùng để tiếp tục truy vấn |
| Idempotency | Hợp đồng retry để cùng một ý định không bị xử lý lặp như ý định mới |
| Rate limit | Giới hạn tần suất request |
| Admission control | Giới hạn số công việc được nhận xử lý đồng thời |
| SSE | Server-Sent Events; kết nối HTTP để server gửi sự kiện tới client |
| Migration | Thay đổi schema database có phiên bản và thứ tự |
| Schema drift | Khác biệt giữa schema đang chạy và schema/mapping mong đợi |
| Retention | Chính sách thời hạn lưu và dọn dữ liệu |
| RPS | Request trên giây; cần phân biệt offered và successful |
| p95 | Mốc latency mà 95% mẫu không vượt quá |
| Readiness | Trạng thái cho biết instance đã sẵn sàng nhận traffic theo health check |

## 14. Trình tự tự học

1. Đọc luồng nghiệp vụ và kiến trúc ở phần 1–2.
2. Học transaction, đồng thời và pair lock ở phần 3.
3. Học projection, keyset và cursor ở phần 4.
4. Học idempotency, rate limit và admission ở phần 5–6.
5. Học SSE, REST recovery, migration và retention ở phần 7–9.
6. Học kiểm chứng, benchmark và giới hạn kết luận ở phần 10–11.
7. Đối chiếu mỗi nội dung với source code, test và report tương ứng; giữ riêng điều đã xác minh với điều mới chỉ là giả thuyết.

# Heartlink — Backend ứng dụng hẹn hò

## 1. Bài toán và phạm vi

Heartlink giúp người dùng tìm người muốn làm quen, ghép đôi khi cả hai cùng thích nhau và nhắn tin sau khi ghép đôi. Ví dụ: Anna thích Bình thì hệ thống chỉ lưu lượt thích. Khi Bình cũng thích Anna, hệ thống tạo một **match** (cặp ghép đôi), thông báo cho hai người và cho phép họ trò chuyện.

Người dùng có thể tạo tài khoản, đăng nhập, chỉnh sửa hồ sơ và xem hồ sơ của người khác để chọn thích hoặc bỏ qua. Khi hai người cùng thích nhau, hệ thống sẽ ghép đôi, gửi thông báo và cho phép họ nhắn tin. Người dùng cũng có thể xem danh sách những người đã ghép đôi với mình hoặc hủy ghép đôi.

**Tech stack**

| Công nghệ | Mục đích |
|---|---|
| Java 21, Spring Boot 4.1.1 | Xây dựng backend và API |
| Spring Data JPA, Hibernate | Đọc/ghi database |
| PostgreSQL 16 | Lưu dữ liệu |
| JWT, BCrypt | Xác thực và băm mật khẩu |
| SSE | Gửi thông báo trực tiếp |
| OpenAPI, Swagger UI | Mô tả và gọi thử API |
| Maven, Docker Compose | Build và chạy dự án |

## 2. Kiến trúc dự án và tổ chức mã nguồn

Dự án dùng kiến trúc **monolithic**: các chức năng đăng nhập, quẹt, match, chat và thông báo cùng chạy trong **một ứng dụng Spring Boot**, dùng chung **một database PostgreSQL**.

Mã nguồn chia theo chức năng: `auth`, `user`, `recommendation`, `swipe`, `match`, `chat`, `notification`. Mỗi module giữ controller, service và DTO của mình; entity và repository nằm trong các package dùng chung.


Luồng xử lý request bên trong ứng dụng:

```text
Client → JWT filter → Controller → Service → Repository → PostgreSQL
```

Controller nhận request; service kiểm tra quy tắc và xử lý nghiệp vụ; repository đọc/ghi database. Entity mô tả dữ liệu lưu trong bảng, còn DTO chọn các trường được nhận/trả qua API, tránh đưa mật khẩu băm ra ngoài.

```text
heartlink/
├── pom.xml, mvnw, mvnw.cmd        # Thư viện và công cụ build Maven
├── Dockerfile, docker-compose.yml # Đóng gói và chạy app + database
├── openapi.yaml, seed/seed.sql    # Đặc tả API và dữ liệu demo
└── src/
    ├── main/java/com/example/heartlink/
    │   ├── HeartlinkApplication.java # Điểm khởi động
    │   ├── auth/                    # Đăng ký, đăng nhập, refresh, logout
    │   ├── user/                    # Xem và sửa hồ sơ của mình
    │   ├── recommendation/          # Lấy hồ sơ chưa quẹt
    │   ├── swipe/                   # Like/pass, kiểm tra like hai chiều
    │   ├── match/                   # Tạo, xem và hủy cặp ghép đôi
    │   ├── chat/                    # Gửi và đọc tin nhắn theo match
    │   ├── notification/            # Lịch sử thông báo và kết nối SSE
    │   ├── entity/, repository/     # Dữ liệu và truy vấn
    │   └── common/                  # JWT và xử lý lỗi chung
    ├── main/resources/              # Cấu hình thường và Docker
    └── test/java/                   # Kiểm thử
```

Database có 6 bảng: `users` (tài khoản), `swipes` (like/pass), `matches` (cặp ghép đôi), `messages` (tin nhắn), `notifications` (thông báo), `refresh_tokens` (token đã hash).

Hai yêu cầu kỹ thuật cần giữ khi sửa code:

- **Không lưu dở dang luồng match:** swipe mới, match và hai thông báo cùng nằm trong transaction; lỗi làm rollback thì hoàn tác các thay đổi đó. Trước khi kiểm tra swipe, service lấy khóa PostgreSQL cho cặp ID đã sắp xếp. A–B và B–A dùng chung khóa đến cuối transaction. Sự kiện SSE chỉ được gửi sau khi commit thành công.
- **Không gửi tin sau khi hủy match:** thao tác gửi giữ khóa dòng match đến cuối transaction. Thao tác hủy cập nhật cùng dòng nên phải chờ nhau; nếu hủy hoàn tất trước thì gửi sau bị từ chối.

## 3. Luồng sử dụng và quy tắc nghiệp vụ

1. **Đăng ký, đăng nhập:** người dùng đăng nhập bằng email và mật khẩu. Backend trả token để xác định tài khoản trong các lần gọi API tiếp theo. Mật khẩu được hash bằng BCrypt trước khi lưu.
2. **Xem hồ sơ:** người dùng có thể xem/sửa tên và giới thiệu của mình. Danh sách gợi ý loại chính mình và những người mình đã quẹt; hiện chỉ sắp xếp theo ID, chưa chọn theo tuổi, vị trí hay sở thích.
3. **Quẹt hồ sơ:** `like` là thích, `pass` là bỏ qua. Không được tự quẹt hoặc quẹt cùng một người nhiều lần. Người đã like mình vẫn xuất hiện nếu mình chưa quẹt họ.
4. **Tạo match:** khi có like hai chiều, backend tạo match ngay trong lần quẹt thứ hai và ghi một thông báo cho mỗi người. Trong database, ID nhỏ luôn nằm ở `user_a_id`, ID lớn ở `user_b_id` để lưu cặp theo cùng một thứ tự.
5. **Chat:** chỉ hai người trong match đang hoạt động được gửi và đọc tin. Nội dung không được chỉ có khoảng trắng, tối đa 2.000 ký tự Java. Client gọi lại API định kỳ để lấy tin mới (polling); hiện chưa có chat realtime, ảnh hay trạng thái đã xem.
6. **Hủy match:** một trong hai người có thể hủy. Backend đổi trạng thái sang `CANCELLED`, giữ dữ liệu cũ nhưng chặn các yêu cầu gửi/đọc tin mới sau khi hủy. Swipe cũ vẫn còn nên không thể quẹt lại để tạo match mới.
7. **Thông báo:** người dùng xem lịch sử hoặc mở kết nối SSE để server gửi thông báo match mới xuống khi đang kết nối. SSE giữ kết nối HTTP để gửi nhiều sự kiện. Thông báo đã lưu vẫn đọc được khi người dùng quay lại app, kể cả sau khi hủy match.

## 4. API và cách xem đặc tả

Đặc tả nằm trong **[heartlink/openapi.yaml](heartlink/openapi.yaml)**. Có thể mở file bằng công cụ hỗ trợ preview OpenAPI, chẳng hạn Swagger Editor. Khi ứng dụng đang chạy, mở [Swagger UI](http://localhost:8080/swagger-ui/index.html) để xem và gọi thử API; bản đặc tả do ứng dụng sinh ra nằm tại `/v3/api-docs`.

Các API nghiệp vụ cần header `Authorization: Bearer <access_token>`, ngoại trừ nhóm `/api/v1/auth/**`. Backend lấy danh tính từ token; client không tự chọn người gửi tin hoặc người thực hiện lượt quẹt.

| API | Công việc |
|---|---|
| `POST /api/v1/auth/register` | Tạo tài khoản |
| `POST /api/v1/auth/login` | Đăng nhập, nhận access token và refresh token |
| `POST /api/v1/auth/refresh` | Đổi refresh token còn hiệu lực lấy bộ token mới |
| `POST /api/v1/auth/logout` | Thu hồi refresh token được gửi lên |
| `GET /api/v1/users/me` | Xem hồ sơ của mình |
| `PATCH /api/v1/users/me` | Sửa tên, giới thiệu; `bio: null` để xóa giới thiệu |
| `GET /api/v1/recommendations?limit=20` | Lấy hồ sơ chưa quẹt |
| `POST /api/v1/swipes` | Gửi `{ "target_id": 2, "action": "like" }` hoặc `pass` |
| `GET /api/v1/matches?limit=20&offset=0` | Xem các match đang hoạt động |
| `DELETE /api/v1/matches/{id}` | Hủy match |
| `POST /api/v1/matches/{matchId}/messages` | Gửi `{ "content": "Chào bạn!" }` |
| `GET /api/v1/matches/{matchId}/messages?limit=20` | Đọc tin; gửi tiếp `before=next_before` để lấy tin cũ |
| `GET /api/v1/notifications?limit=20` | Đọc thông báo; gửi tiếp `cursor=next_cursor` để lấy trang cũ |
| `GET /api/v1/notifications/stream` | Mở SSE nhận sự kiện `match.created` |

API dùng mã HTTP thông thường: `200/201` khi thành công, `204` khi hủy/logout thành công, `400` khi đầu vào không hợp lệ, `401` khi xác thực không hợp lệ, `403` khi thiếu quyền, `404` khi không tìm thấy tài nguyên theo quy tắc API và `409` khi email/lượt quẹt bị trùng. Lỗi nghiệp vụ có dạng:

```json
{ "error": { "code": "ALREADY_SWIPED", "message": "You have already swiped this user" } }
```

Access token mặc định sống 1 giờ, refresh token sống 7 ngày. Database chỉ lưu hash của refresh token; mỗi lần refresh sẽ thu hồi token cũ. Logout thu hồi refresh token được gửi, còn access token đã phát vẫn dùng được tới lúc hết hạn.

## 5. Cách build, chạy và thử dự án

Cần **JDK 21, Docker và Docker Compose v2**; lần đầu cần mạng để tải Maven, thư viện và image. Từ thư mục gốc repo:

```bash
cd heartlink
./mvnw clean package -DskipTests
docker compose up -d --build
```

Maven tạo JAR trong `target/`. Dockerfile chép JAR đã build vào image có Java runtime, nên phải build JAR trước. Compose chạy hai container, chờ PostgreSQL sẵn sàng rồi khởi động app, lưu dữ liệu DB trong volume `postgres_data`.

Mở Swagger tại **http://localhost:8080/swagger-ui/index.html**. Sau khi app đã khởi động và tạo bảng, có thể nạp dữ liệu demo:

```bash
docker compose exec -T postgres psql -U postgres -d heartlink < seed/seed.sql
```

**Seed xóa dữ liệu hiện có rồi nạp lại** 8 tài khoản, các lượt quẹt, 4 match và 8 thông báo. Đăng nhập thử bằng `anna@example.com` / `123456`, sao chép `access_token` vào nút **Authorize** trên Swagger. Muốn demo like hai chiều từ đầu, đăng ký hai tài khoản mới rồi lần lượt like nhau, lấy ID match để chat và thử hủy.

Khi phát triển có thể chỉ chạy DB trong Docker rồi chạy app trong IDE hoặc bằng Maven:

```bash
docker compose up -d postgres
./mvnw spring-boot:run
```

App chạy trực tiếp kết nối `localhost:5432`; app trong Docker dùng profile `docker`, kết nối tới service `postgres:5432`. Database mặc định là `heartlink`, tài khoản `postgres` / `123456`. Hibernate tạo/cập nhật bảng khi app khởi động (`ddl-auto=update`). Trước khi triển khai thực tế cần thay thông tin mặc định, cấp `JWT_SECRET` riêng (ít nhất 32 byte) cho app và quản lý thay đổi schema bằng migration.

Lệnh thường dùng: `docker compose logs -f app` để xem log; `docker compose down` để dừng nhưng giữ dữ liệu. Thêm `-v` sẽ xóa cả volume dữ liệu.

## 6. Vấn đề dễ thấy và hướng Phase 2

**Ở đây, nhóm chú trọng một bài toán cụ thể: Tập trung vào việc khi lượng dữ liệu lớn, các hoạt động đọc ghi vào cơ sở dữ liệu diễn ra nhiều thì có gây ra hiện tượng chậm phản hồi hay không? Vì vậy nhóm đang chọn những công nghệ cụ thể gần gũi nhất, không làm bài toán bị phân rã thành các miền khác nhau, mà tập trung vào một khía cạnh duy nhất: Các thao tác vào cơ sở dữ liệu.**

**Khi A swipe B mà không khóa lại 2 dòng dữ liệu thì có thể xảy ra tình trạng khi A và B cùng swipe nhau trong 1 thời điểm, khi kiểm tra đối phương chưa thích lại => sai lệch dữ liệu, sẽ không bao giờ vào được bảng matches. Nhóm đang chọn solution dễ nhất và đơn giản nhất là khóa theo dòng của các user, chính vì vậy nên cũng sẽ gây ra hiện tượng phải chờ nhả khóa mới có thể thực hiện được tiếp**

**Các vấn đề đi sau là những vấn đề dễ thấy hơn, đọc để loại người đã thích, quá tải lượt swipe, nhiều tài nguyên cho chat, mất response hoặc là rate-limiting lượt quẹt**


| Hiện trạng Phase 1 | Hướng cải tiến cần xem xét |
|---|---|
| **1. Hồ sơ nổi tiếng có thể làm chậm trải nghiệm ghép đôi.** Trong Phase 1, mỗi lượt quẹt khóa cả dòng người gửi và người nhận, nên các request cùng liên quan A phải chờ nhau. | T09 đã chuyển sang khóa theo cặp để A–B và A–C xử lý song song, còn A–B và B–A dùng chung khóa. Xem quyết định thiết kế và quy tắc timeout trong [ADR T09](heartlink/docs/T09-Swipe-Pair-Lock-ADR.md). |
| **2. Quẹt càng nhiều, lấy gợi ý càng chậm.** Ví dụ B đã quẹt 20.000 hồ sơ đầu tiên. Khi B mở app để xem tiếp, truy vấn hiện tại vẫn xét từ đầu danh sách, loại các hồ sơ đã quẹt rồi mới lấy đủ 20 hồ sơ chưa xem. Lịch sử càng dài thì phần phải bỏ qua càng lớn. | Tối ưu cách lấy hồ sơ chưa xem để giảm việc duyệt lại dữ liệu đã quẹt: kiểm tra index/truy vấn, dùng cursor để tiếp tục từ vị trí đã xem, và cân nhắc bộ nhớ đệm nếu cần. So sánh thời gian truy vấn theo độ dài lịch sử và bảo đảm không gợi ý lại hồ sơ đã quẹt. |
| **3. Swipe quá tải có thể làm chậm chức năng khác.** Các chức năng đang dùng chung pool kết nối database. Ví dụ nhiều lượt swipe chờ khóa chiếm hết các kết nối, một người khác chỉ muốn đọc tin nhắn cũng phải chờ có kết nối trống, dù không liên quan đến hồ sơ đang được quẹt. Đây là rủi ro cần đo thêm khi chạy nhiều chức năng cùng lúc. | Phân bổ và giới hạn tài nguyên giữa các nhóm chức năng để swipe không chiếm hết phần phục vụ chat hoặc đọc hồ sơ, giảm ảnh hưởng lan sang người dùng khác. |
| **4. Chat tạo tải thừa khi không có tin mới.** Hiện backend chưa đẩy tin chat mới xuống client. Nếu client gọi lại API định kỳ để cập nhật cuộc trò chuyện, mỗi lần vẫn truy vấn và trả các tin gần nhất dù không ai nhắn thêm. Càng nhiều người mở chat thì càng nhiều request chỉ tải lại dữ liệu cũ. | Cải thiện cách cập nhật tin nhắn để giảm các lần gọi API và đọc database không cần thiết, đồng thời giúp người nhận thấy tin mới sớm hơn. Có thể đẩy tin mới qua kênh SSE hiện có (kết hợp pub/sub nếu chạy nhiều instance), hoặc giữ polling nhưng dùng ETag/304 Not Modified. |
| **5. Mất phản hồi khiến người dùng không biết lượt thích đã thành công chưa.** Ví dụ B thích A, server đã lưu và tạo match nhưng phản hồi bị mất do mạng. Khi B gửi lại, Phase 1 trả `409 ALREADY_SWIPED` thay vì kết quả trước đó. Dữ liệu không bị tạo trùng nhưng client chưa nhận lại được kết quả thành công. | Cải thiện việc xử lý yêu cầu gửi lại khi mạng chập chờn, để người dùng nhận được kết quả lượt thích đã thực hiện mà không tạo thêm swipe hoặc match trùng, hoặc có thể sử dụng các idempotent endpoint/ idempotent key. |
| **6. Chưa giới hạn tần suất để hạn chế spam/bot.** Ví dụ một tài khoản dùng bot để quẹt hàng nghìn hồ sơ hoặc gửi tin liên tục, làm tăng tải và ảnh hưởng người dùng khác. Phase 1 có JWT để xác định tài khoản nhưng chưa giới hạn số lần gọi API; bot có token hợp lệ vẫn gửi được request liên tục. | Bổ sung cơ chế hạn chế các thao tác quá dồn dập để giảm spam, bảo vệ tài nguyên hệ thống và tránh ảnh hưởng người dùng khác. Có thể giới hạn theo từng thao tác và từng user (ví dụ token bucket), trả 429 kèm Retry-After, đặt hạn mức swipe, và bổ sung phát hiện bot theo tín hiệu hành vi. |

## 7. Tài liệu và notebook benchmark

- [Đặc tả API (OpenAPI)](heartlink/openapi.yaml).
- Thiết kế database: [v1.1](heartlink/docs/Database-v1.1.pdf), [v1.0](heartlink/docs/Database-v1.0.pdf).
- [Tài liệu đánh giá Phase 1 v1.0](heartlink/docs/Evaluation-Phase1-v1.0.pdf).
- [Notebook benchmark trên Kaggle](heartlink/benchmark/heartlink_kaggle_bench.ipynb).

## Phase 2

Phase 2 cải thiện việc quẹt và ghép đôi, xem hồ sơ gợi ý và trò chuyện trên Heartlink. Nhóm cũng bổ sung cách kiểm tra, nâng cấp và khôi phục hệ thống để bàn giao bản demo trên môi trường staging với một máy chủ ứng dụng.

### Các thay đổi đã triển khai

**Quẹt và ghép đôi.** Nếu hai người bấm thích gần như cùng lúc, hệ thống xử lý lần lượt hai lượt thích của cặp đó để tạo đúng một kết nối. Mỗi người nhận một thông báo. Các cặp khác vẫn có thể được xử lý song song. Nếu mạng ngắt ngay sau khi máy chủ đã lưu lượt thích, ứng dụng có thể gửi lại yêu cầu để lấy kết quả cũ mà không tạo thêm lượt thích hay kết nối.

**Giữ cho các chức năng khác hoạt động khi có nhiều lượt quẹt.** Khi nhiều người cùng quẹt, hệ thống giới hạn số lượt được xử lý cùng lúc và có thể yêu cầu người dùng thử lại sau. Nhờ vậy, các lượt quẹt đang chờ không chiếm hết tài nguyên dùng để đọc hồ sơ và tin nhắn.

**Gợi ý hồ sơ.** Danh sách gợi ý loại hồ sơ của chính người xem và các hồ sơ đã quẹt. Khi xem sang trang tiếp theo, ứng dụng có thể tiếp tục từ vị trí đã xem thay vì duyệt lại từ đầu. Lần mở danh sách đầu tiên vẫn có thể mất thêm thời gian nếu người dùng đã quẹt qua nhiều hồ sơ.

**Trò chuyện.** Máy chủ báo cho người tham gia sau khi lưu tin nhắn thành công. Nếu mất kết nối, ứng dụng có thể lấy lại các tin từ sau tin cuối cùng đã đọc. Giao diện demo hiện kiểm tra tin mới định kỳ. Khi một người hủy ghép đôi, máy chủ chặn việc đọc và gửi tin trong cuộc trò chuyện đó. Tab bên kia đóng cuộc trò chuyện ở lần cập nhật kế tiếp.

**Tài khoản và dữ liệu.** Nhóm đã kiểm thử đăng ký, mật khẩu có ký tự tiếng Việt, cập nhật hồ sơ và làm mới phiên đăng nhập. Hệ thống có quy trình nâng cấp cơ sở dữ liệu và tự dọn dữ liệu tạm hết hạn, như mã làm mới đăng nhập và thông tin dùng để nhận biết yêu cầu gửi lại.

### Kết quả hiệu năng

Nhóm đo hiệu năng ba lần cho mỗi phiên bản trên cùng một môi trường thử nghiệm. Bảng dùng giá trị trung vị của ba lần chạy. **RPS thành công** là số yêu cầu xử lý thành công mỗi giây. **p95** là mốc mà 95% yêu cầu hoàn thành trong khoảng thời gian đó hoặc nhanh hơn.

| Kịch bản thử nghiệm | Phase 1 | Phase 2 | Thay đổi |
|---|---:|---:|---:|
| Quẹt dồn vào một hồ sơ, RPS thành công | 423,73 | 1.404,43 | +231,4% |
| Quẹt dồn vào một hồ sơ, p95 | 34,12 ms | 8,25 ms | −75,8% |
| Mở gợi ý với lịch sử 20.000 lượt quẹt, p95 | 30,97 ms | 24,40 ms | −21,2% |
| Đọc chat khi chạy đồng thời tải quẹt, p95 | 19,64 ms | 6,82 ms | −65,3% |
| Quẹt phân bổ đều, RPS thành công | 1.630,34 | 1.081,62 | −33,7% |

Trong phép đo này, cải thiện rõ nhất là khi nhiều lượt quẹt dồn vào một hồ sơ. Tải quẹt phân bổ đều lại xử lý được ít yêu cầu hơn mỗi giây. Khi tiếp tục từ vị trí đã xem, trang gợi ý kế tiếp đạt p95 **17,69 ms**. Trong bài thử chat với 20 client hỗ trợ thông báo trực tiếp từ máy chủ, số lượt hỏi tin mới định kỳ khi chat rảnh giảm từ 80 xuống 0 mỗi lượt đo. Giao diện demo dùng cách cập nhật định kỳ như mô tả ở trên. [Báo cáo hiệu năng và dữ liệu gốc](heartlink/docs/T26-Performance-Gates.md)

Ở đợt đo bổ sung, nhóm so bản tối ưu với bản Phase 2 ngay trước thay đổi. Số lượt quẹt phân bổ đều xử lý thành công mỗi giây tăng **40,7%**. Khi đọc chat đồng thời với tải quẹt, p95 tăng từ **7,71 ms lên 8,48 ms**. Bảng trên dùng Phase 1 làm mốc so sánh. [Kết quả đo bổ sung](heartlink/docs/Supplement-Swipe-Performance.md)

### Chạy demo Phase 2

Từ thư mục gốc trên PowerShell, tạo file cấu hình local nếu chưa có.

```powershell
cd heartlink
if (-not (Test-Path -LiteralPath .env)) { Copy-Item .env.example .env }
```

Thay các giá trị mẫu trong `.env`. Đặt `DB_USERNAME` và `DB_PASSWORD` khớp với tài khoản PostgreSQL đã cấu hình. Dùng mật khẩu DB và JWT secret riêng cho môi trường demo. Chạy Compose sau khi lưu.

```powershell
docker compose up -d --build --wait
```

Mở [giao diện demo](http://localhost:8082/) hoặc [Swagger UI](http://localhost:8082/swagger-ui/index.html).

1. Đăng ký hai tài khoản trong hai phiên trình duyệt riêng. Cho hai tài khoản thích nhau và kiểm tra mỗi bên thấy một kết nối.
2. Gửi tin nhắn ở một phiên và chờ phiên còn lại cập nhật. Đóng rồi mở lại chat để kiểm tra lịch sử vẫn còn.
3. Hủy kết nối ở một phiên. Khi cập nhật lần tiếp theo, tab bên kia sẽ đóng cuộc trò chuyện và bỏ kết nối khỏi danh sách.
4. Nếu muốn kiểm tra qua API, mở Swagger để thử gửi lại cùng một yêu cầu quẹt hoặc đọc những tin mới từ sau một tin nhắn đã biết.

### Kiểm thử và phạm vi bàn giao

Chạy từ `heartlink/` để kiểm tra trên PostgreSQL test riêng.

```powershell
docker compose -f docker-compose.test.yml up -d --wait
.\mvnw.cmd -B verify
```

Các bài kiểm thử bao phủ đăng nhập, ghép đôi khi hai lượt thích đến cùng lúc, gửi lại lượt quẹt, chat, hủy ghép đôi và nâng cấp cơ sở dữ liệu. Trong buổi diễn tập staging, nhóm kiểm tra việc ứng dụng nhận biết khi cơ sở dữ liệu mất kết nối và báo sẵn sàng trở lại khi kết nối phục hồi. Nhóm cũng đã chạy lại phiên bản ứng dụng trước trên cùng cấu trúc dữ liệu, khôi phục bản sao lưu vào cơ sở dữ liệu riêng, rồi thử đăng nhập, đọc dữ liệu cũ và gửi tin mới.

Kết quả đủ cho demo và nghiệm thu staging trên một máy chủ ứng dụng. Khả năng chịu tải production và gửi thông báo qua nhiều máy chủ vẫn cần được kiểm chứng. Khôi phục bản sao lưu đưa dữ liệu về thời điểm tạo bản sao. [Hướng dẫn kiểm thử](heartlink/docs/testing.md) · [Hồ sơ nghiệm thu Phase 2](heartlink/docs/T32-Release-Readiness.md)

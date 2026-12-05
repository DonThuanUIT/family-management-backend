# Family Management Backend (`familyfund-api`)

Dự án backend quản lý quỹ gia đình và tài chính xây dựng trên nền tảng **Spring Boot 4.1.1**, tích hợp **Spring AI 2.0.1** cùng cơ sở dữ liệu **Neon Serverless PostgreSQL (pgvector)**. Hệ thống quản lý build đã được chuyển đổi toàn diện sang **Gradle Wrapper (Kotlin DSL)** với cơ chế **Java Toolchain** khóa cứng Java 21 LTS và kiểm soát ranh giới module bằng **Spring Modulith 2.1.1**.

---

## 🛠 Tech Stack & Requirements

- **Java Runtime**: Java 21 (LTS)
- **Framework**: Spring Boot 4.1.1
- **Architecture**: Modular Monolith with Spring Modulith 2.1.1
- **Multi-Tenancy**: `TenantFilter` + `TenantContext` (scoping theo `clanId`)
- **Mapping**: MapStruct 1.6.3 (Lombok binding, Java record DTOs)
- **AI Integration**: Spring AI 2.0.1 (Vector Store PGVector)
- **Database**: Neon Serverless PostgreSQL 16 with pgvector extension (Flyway Migrations V1 $\rightarrow$ V4)
- **Build Tool**: Gradle Wrapper 9.x+ (Kotlin DSL: `build.gradle.kts`, `settings.gradle.kts`)

> **Lưu ý về Java Toolchain**: Dự án đã cấu hình `java.toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }`. Ngay cả khi máy tính của bạn cài đặt song song nhiều phiên bản JDK (ví dụ: Java 17, 21, 25), Gradle sẽ luôn tự động nhận diện và ép buộc sử dụng đúng **JDK 21** khi biên dịch và chạy kiểm thử mà không phụ thuộc vào biến môi trường `JAVA_HOME`.

---

## 🚀 Hướng Dẫn Sử Dụng Gradle Wrapper

Bạn có thể chạy trực tiếp bộ Gradle Wrapper đi kèm mà không cần cài đặt Gradle trên máy tính:

- **Windows (PowerShell / CMD)**: `.\gradlew.bat <task>`
- **Linux / macOS**: `./gradlew <task>`

*(Trong các lệnh mẫu bên dưới, nếu bạn dùng Linux/macOS, hãy thay `.\gradlew.bat` bằng `./gradlew`)*

### 1. Kiểm tra Môi trường & Xác thực Java Toolchain
Kiểm tra phiên bản Gradle và danh sách các JDK được Gradle tự động phát hiện trên hệ thống:

```bash
# Kiểm tra phiên bản Gradle và JVM khởi chạy
.\gradlew.bat -v

# Kiểm tra danh sách Java Toolchains (Xác nhận JDK 21 được nhận diện)
.\gradlew.bat javaToolchains
```

---

### 2. Biên dịch Mã Nguồn (Compile)
Biên dịch toàn bộ code Java trong `src/main`:

```bash
.\gradlew.bat compileJava
```

Biên dịch cả mã nguồn kiểm thử trong `src/test`:

```bash
.\gradlew.bat compileTestJava
```

---

### 3. Chạy Kiểm Thử (Test)
Chạy bộ kiểm thử tự động toàn diện (**70/70 tests**):

```bash
# Chạy toàn bộ test
.\gradlew.bat test

# Chạy kiểm thử kiến trúc Spring Modulith
.\gradlew.bat test --tests "com.familyfund.ArchitectureTest"

# Chạy kiểm thử riêng cho module Identity (22 tests)
.\gradlew.bat test --tests "com.familyfund.identity.*"

# Chạy kiểm thử riêng cho module Genealogy (39 tests)
.\gradlew.bat test --tests "com.familyfund.genealogy.*"
```

> Báo cáo kết quả kiểm thử dạng HTML sẽ được tự động tạo tại:  
> `build/reports/tests/test/index.html`

---

### 4. Đóng Gói Ứng Dụng (Package / Build)

```bash
# Đóng gói file Boot JAR thực thi
.\gradlew.bat bootJar

# Làm sạch thư mục build cũ và build trọn gói (bỏ qua kiểm thử khi chưa kết nối Database)
.\gradlew.bat clean build -x test

# Build đầy đủ bao gồm cả chạy test
.\gradlew.bat clean build
```

> File JAR sau khi đóng gói sẽ nằm tại thư mục:  
> `build/libs/familyfund-api-0.0.1-SNAPSHOT.jar`

---

### 5. Khởi Chạy Ứng Dụng (Run Application)
Chạy trực tiếp ứng dụng Spring Boot trong môi trường phát triển (tự động nạp cấu hình từ `.env`):

```bash
# Chạy ứng dụng
.\gradlew.bat bootRun
```

Hoặc chạy từ file JAR đã build:

```bash
java -jar build/libs/familyfund-api-0.0.1-SNAPSHOT.jar
```

---

### 6. Kiểm tra Cây Phụ Thuộc (Dependencies)
Xem toàn bộ cây thư viện phụ thuộc và kiểm tra phiên bản:

```bash
# Xem toàn bộ dependencies của runtime classpath
.\gradlew.bat dependencies --configuration runtimeClasspath

# Tìm kiếm thư viện cụ thể trong cây dependencies
.\gradlew.bat dependencyInsight --dependency spring-modulith-starter-core --configuration runtimeClasspath
```

---

## 🗂 Cấu Trúc Dự Án (Project Structure)

```text
family-management-backend/
├── .env                       # Biến môi trường kết nối Neon Cloud, Supabase & Docker
├── .env.example               # Mẫu cấu hình biến môi trường
├── docker-compose.yml         # Khởi tạo Swagger UI (:8082) & Adminer (:8088)
├── docker/
│   ├── postgres/
│   │   └── init.sql           # Kịch bản DDL tham khảo & dữ liệu mẫu
│   └── swagger/
│       └── openapi.yaml       # Tài liệu API OpenAPI 3.0 cho Swagger UI
├── docs/                      # Tài liệu kỹ thuật chi tiết của dự án
│   ├── README.md              # Bản đồ tài liệu & thứ tự đọc
│   ├── project-status.md      # Trạng thái dự án & Kế hoạch tiếp theo
│   ├── architecture/          # Kiến trúc hệ thống, Database Schema & Business Flows
│   │   ├── 01-system-architecture.md
│   │   ├── 02-database-schema.md
│   │   └── 03-core-business-flows.md
│   ├── user-stories/          # Đặc tả kỹ thuật & Hướng dẫn kiểm thử từng User Story
│   │   ├── README.md          # Danh mục User Stories & hướng dẫn bổ sung
│   │   ├── TEMPLATE-US.md     # Mẫu chuẩn (Barem) cho US mới
│   │   ├── US-04-child-branches-and-hierarchy.md # Đặc tả US-04 Quản lý chi phái phả hệ
│   │   ├── US-16-general-clan-invite.md          # Đặc tả US-16 Mã mời chung dòng họ
│   │   ├── US-18-create-virtual-member-and-generate-position-link-code.md # Đặc tả US-18 Hồ sơ ảo & mã liên kết vị trí
│   │   ├── US-19-enter-position-link-code-and-join-automatically.md # Đặc tả US-19 Nhập mã liên kết khi đăng ký & tự động gia nhập
│   │   ├── US-39-notification-service-fcm-and-read-state.md # Đặc tả US-39 Hộp thư 3 nhóm, push FCM & đánh dấu đã đọc
│   │   ├── US-40-daily-death-anniversary-reminder-and-event-suggestion.md # Đặc tả US-40 Cron nhắc giỗ âm lịch & gợi ý sự kiện Đám giỗ
│   │   ├── US-68-contributions-list-report.md # Đặc tả US-68 API kết xuất danh sách đóng góp (tiền mặt, hiện vật, tổng tiền)
│   │   ├── US-69-branch-contributions-report.md # Đặc tả US-69 API đóng góp theo nhánh, so sánh giữa các chi họ
│   │   ├── US-70-financial-vouchers-report.md # Đặc tả US-70 bảng kê chứng từ tài chính sự kiện + cân đối thu chi
│   │   ├── US-71-annual-fund-flow-report.md # Đặc tả US-71 dòng tiền quỹ theo năm (sức khỏe tài chính dòng họ)
│   │   ├── US-74-database-backup-and-disaster-recovery.md # Đặc tả US-74 sao lưu CSDL hằng tuần & phục hồi
│   │   ├── US-46-event-advance-voucher-management.md # Đặc tả US-46 Lập phiếu tạm ứng & xác nhận giao tiền
│   │   ├── US-47-task-overdue-12h-escalation.md # Đặc tả US-47 Leo thang cảnh báo công việc quá hạn 12h
│   │   ├── US-48-advance-voucher-overdue-job.md # Đặc tả US-48 Job quét phiếu tạm ứng quá hạn & cảnh báo đồng thời
│   │   └── US-14-event-transparency-report.md # Đặc tả US-14 Báo cáo minh bạch thu chi sự kiện Read-only
│   └── guidelines/            # Quy chuẩn phát triển & coding conventions
│       ├── development-guide.md
│       └── modulith-rules.md
├── build.gradle.kts           # Kịch bản build & dependencies (Kotlin DSL, Java 21)
├── settings.gradle.kts        # Cấu hình root project
├── gradlew                    # Gradle wrapper script cho Linux/macOS
├── gradlew.bat                # Gradle wrapper script cho Windows
├── gradle/
│   └── wrapper/
│       ├── gradle-wrapper.jar
│       └── gradle-wrapper.properties
└── src/
    ├── main/
    │   ├── java/com/familyfund/
    │   │   ├── FamilyfundApiApplication.java
    │   │   ├── core/          # Shared Kernel (Security, TenantFilter, Exceptions, ApiResponse)
    │   │   ├── identity/      # Module Định danh, Tài khoản & Lời mời (api & internal)
    │   │   ├── genealogy/     # Module Dòng họ, Chi phái & Thành viên (api & internal)
    │   │   ├── event/         # Module Quản lý Sự kiện & Contextual RBAC
    │   │   ├── finance/       # Module Tạm ứng, Quyết toán & Sổ cái bất biến
    │   │   ├── contribution/  # Module Đóng góp & Quản lý tài sản
    │   │   └── ai/            # Module Trợ lý AI & Vector Store
    │   └── resources/
    │       ├── application.yaml
    │       └── db/migration/  # Flyway database migrations (V1 -> V4)
    └── test/
        └── java/com/familyfund/
            ├── ArchitectureTest.java # Spring Modulith Architecture Verification
            ├── DatabaseMigrationTest.java
            ├── FamilyfundApiApplicationTests.java
            ├── core/          # Unit tests cho Shared Kernel (TenantFilterTest)
            ├── identity/      # Unit & Controller Tests cho Identity & Invitation (22 tests)
            └── genealogy/     # Unit & Mapper Tests cho Chi phái & Phả hệ (39 tests)
```

> 📖 **Xem chi tiết tài liệu hệ thống tại thư mục [docs/](file:///d:/WorkSpace/Family-Management/family-management-backend/docs/README.md)**.

---

## 🐳 Môi Trường Docker (Adminer & Swagger UI)

Dự án cung cấp bộ kịch bản `docker-compose.yml` tích hợp sẵn 2 dịch vụ công cụ phụ trợ:

1. **Adminer Database Manager (`familyfund-adminer`)**:
   - Port: `8088` (truy cập tại: `http://localhost:8088`)
   - Hỗ trợ kết nối trực quan tới Neon Cloud Database qua giao diện web.
2. **Swagger UI (`familyfund-swagger`)**:
   - Port: `8082` (truy cập tại: `http://localhost:8082`)
   - Tải trực tiếp tài liệu OpenAPI từ `docker/swagger/openapi.yaml`.

### Khởi chạy các container:

```bash
# 1. Khởi động Docker Desktop trên máy
# 2. Khởi chạy 2 container ở chế độ nền:
docker compose up -d

# Kiểm tra trạng thái các container:
docker compose ps

# Dừng các container:
docker compose down
```

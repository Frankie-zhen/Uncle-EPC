# 嘴欠叔叔搞备件 · 独立 EPC & H5

GitHub 主线位于 `Uncle-EPC` 仓库根目录。[独立 EPC 项目说明](项目说明.md)

基于 Java 21、Spring Boot 3.5.16 和 PostgreSQL 构建，从 Java 版提取全部 EPC 与 H5 图册功能及登录权限底座（不含客户、库存、预测与采购计划模块）。

## 功能范围

- **桌面端 EPC 与权限管理（默认模式）**：提供登录与账号申请、角色权限配置与预览、人员登录与操作日志、桌面电子备件手册查询（SBOM 投影、目录树、模块与物料照片、替换关系、故障代码检索与关联物料）、技术通告（TN）新增/替换/删除与 PDF 查阅，以及主系统内的角色图册 `/epc-h5/`。
- **独立 EPC H5 图册（`h5` Profile）**：面向外部或移动端按邀请码与工号登记访问，校验邀请码有效期、授权机型范围、IP 名额上限及撤销状态，支持备件购物车。
- **独立 EPC H5 邀请管理（`h5-owner` Profile）**：仅限本机回环地址访问，开关图册服务、刷新 `masterdata` 到 `epc` 的来源投影、创建与撤销限定机型范围和 IP 上限的邀请码，并查看访问记录。
- **Rocky 备份恢复支持**：支持连接恢复后的 Rocky PostgreSQL 备份库并读取外部目录中的 TN PDF 原文副本。

## 构建与验证

```sh
./mvnw verify
```

数据库名须为 `epc_java`、`epc_java_*`（同时兼容 `planning_java` 或 `planning_java_*`）。运行测试或启动服务时通过环境变量传入 JDBC 连接：

| 变量 | 用途 |
| --- | --- |
| `PLANNING_JAVA_DB_URL` | PostgreSQL JDBC URL，例如 `jdbc:postgresql://127.0.0.1:5432/epc_java` |
| `PLANNING_JAVA_DB_USER`、`PLANNING_JAVA_DB_PASSWORD` | 数据库账号与凭据 |
| `PLANNING_JAVA_ROLES_FILE` | 角色配置 JSON 文件路径 |
| `PLANNING_JAVA_PORT` | 主系统端口，默认 `8110` |
| `PLANNING_JAVA_H5_PORT`、`PLANNING_JAVA_H5_OWNER_PORT` | 独立 H5 图册、图册管理端口，默认 `8125`、`8126` |
| `PLANNING_JAVA_ROCKY_TN_DIR` | Rocky 备份恢复模式下的 TN PDF 原文目录 |

角色配置文件可从 `{"version":2,"users":{"admin":{}},"groups":{},"bindings":{},"content":{}}` 初始化。尚未配置 `admin` 口令派生值时，可在本机回环地址设置初始口令或通过 `/roles/local-admin` 确认进入本机管理员。

## 数据库初始化与服务启动

首次在空库启动前执行一次迁移，随后关闭迁移开关分别启动所需进程：

```sh
PLANNING_JAVA_MIGRATE=true java -jar target/epc-java-0.1.0-SNAPSHOT.jar --spring.main.web-application-type=none

# 主系统（含桌面 EPC 手册、TN 维护及 /epc-h5/ 角色图册）
java -jar target/epc-java-0.1.0-SNAPSHOT.jar

# 独立 H5 邀请制图册（默认 127.0.0.1:8125）
java -jar target/epc-java-0.1.0-SNAPSHOT.jar --spring.profiles.active=h5

# 独立 H5 邀请管理端（默认 127.0.0.1:8126）
java -jar target/epc-java-0.1.0-SNAPSHOT.jar --spring.profiles.active=h5-owner
```

若使用恢复的 Rocky 备份库，首次登记迁移时开启 `PLANNING_JAVA_MIGRATE=true PLANNING_JAVA_RESTORE_ROCKY=true` 并设置 `PLANNING_JAVA_ROCKY_TN_DIR`。

在 macOS 上完成构建后，可执行 `./macos/build-app.sh` 打包本地图形启动器。

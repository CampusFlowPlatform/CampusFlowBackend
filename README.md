# CampusFlow Backend

校园学习空间服务端，提供空间查询、推荐、评价、账号管理和 MQTT 设备数据接入。

初始代码取自 [CampusFlow_Last 的 531df85](https://github.com/suoyi127/CampusFlow_Last/commit/531df85676492a096cfa4879783dcd17a4f2cfb8)。保留原有目录结构，方便 Maven 构建时加载相邻的数据库迁移目录。

## 构建和验证

使用 JDK 21 和 Maven 3.9，在仓库根目录运行

```sh
mvn -B -f backend/pom.xml clean verify
```

正式包为 `backend/target/campusflow-0.1.0.jar`。`database/real-migrations` 包含正式 Flyway 迁移，`database/migrations` 仅用于测试历史版本升级。

## 启动

在环境中设置 `CF_DB_URL`、`CF_DB_USER` 和 `CF_DB_PASSWORD` 并确认目标 MySQL 库。应用启动时会执行待应用的迁移。如需初始化管理员，首次启动时提供 `CF_ADMIN_USERNAME` 和 `CF_ADMIN_PASSWORD`。

设备接入使用 `CF_CHECKIN_MQTT_URI`、`CF_CHECKIN_MQTT_USERNAME` 和 `CF_CHECKIN_MQTT_PASSWORD`。本地不接设备时可设置 `CF_CHECKIN_MQTT_ENABLED=false`。完整参数见 [application.yml](backend/src/main/resources/application.yml)。请通过环境变量注入密钥，避免提交真实凭据。

```sh
java -jar backend/target/campusflow-0.1.0.jar
```

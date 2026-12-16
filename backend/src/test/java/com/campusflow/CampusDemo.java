package com.campusflow;

import org.springframework.boot.SpringApplication;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.util.UUID;

/** 仅编入测试类路径。使用独立内存库，演示数据不会打包到正式服务。 */
public final class CampusDemo {
    static final String URL = "jdbc:h2:mem:campus_demo;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

    public static void main(String[] args) {
        var context = SpringApplication.run(CampusFlowApplication.class,
            "--server.address=127.0.0.1", "--server.port=18080",
            "--spring.datasource.url=" + URL, "--spring.datasource.username=sa", "--spring.datasource.password=",
            "--spring.flyway.locations=classpath:db/real-migration",
            "--campusflow.checkin.mqtt.enabled=false", "--campusflow.checkin.device-bindings=",
            "--campusflow.study-profile.enabled=false", "--CF_ADMIN_USERNAME=", "--CF_ADMIN_PASSWORD=");
        try {
            var password = UUID.randomUUID().toString().substring(0, 16);
            seed(context.getBean(JdbcTemplate.class), context.getBean(PasswordEncoder.class), password);
            if (args.length == 1 && "--verify".equals(args[0])) {
                System.out.println("CampusDemo verification passed");
                context.close();
                return;
            }
            System.out.println("本机演示账号 demo_admin / demo_user，本次临时密码 " + password);
        } catch (RuntimeException ex) {
            context.close();
            throw ex;
        }
    }

    static void seed(JdbcTemplate jdbc, PasswordEncoder encoder, String password) {
        // 读取当前连接的真实地址，避免外部配置将演示写入持久库。
        String url = jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<String>)
            connection -> connection.getMetaData().getURL());
        if (!"jdbc:h2:mem:campus_demo".equals(url)) throw new IllegalStateException("仅允许独立演示库");
        var sql = "INSERT INTO sys_user(username,password_hash,role,enabled,created_at) VALUES(?,?,?,TRUE,CURRENT_TIMESTAMP)";
        jdbc.update(sql,"demo_admin",encoder.encode(password),"DATA_ADMIN");
        jdbc.update(sql,"demo_user",encoder.encode(password),"USER");
        int count = jdbc.update("""
            UPDATE study_space SET open_days='1,2,3,4,5,6,7',all_day=TRUE,enabled=TRUE,
              description='仅供本机演示，开放时段非真实课表',version=version+1
            WHERE name='湖南科技大学第一教学楼101教室' AND coordinate_system='GCJ02' AND enabled=FALSE
            """);
        if (count != 1) throw new IllegalStateException("演示教室初始化失败");
    }
}

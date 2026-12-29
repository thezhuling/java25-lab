package lab.orm.jpa;

import org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.data.jdbc.autoconfigure.DataJdbcRepositoriesAutoConfiguration;

@SpringBootApplication(
    exclude = {DataJdbcRepositoriesAutoConfiguration.class, MybatisAutoConfiguration.class})
public class JpaApp {}

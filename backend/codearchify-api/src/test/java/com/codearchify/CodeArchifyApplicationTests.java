package com.codearchify;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "app.redis.listener.enabled=false")
class CodeArchifyApplicationTests {

    @Test
    void contextLoads() {
    }

}

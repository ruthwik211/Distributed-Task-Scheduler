package com.ruthwik.receiver;

import com.ruthwik.common.ApiErrors;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

@SpringBootApplication
@Import(ApiErrors.class)
public class ReceiverApplication {
  public static void main(String[] args) {
    SpringApplication.run(ReceiverApplication.class, args);
  }
}

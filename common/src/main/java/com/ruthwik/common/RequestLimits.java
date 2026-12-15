package com.ruthwik.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.OncePerRequestFilter;

/** Bounds the complete JSON request, including chunked bodies, before Jackson allocates a tree. */
@Configuration
public class RequestLimits {
  private static final int MAX_REQUEST_BYTES = 32 * 1024;

  @Bean
  public OncePerRequestFilter boundedJsonBody() {
    return new OncePerRequestFilter() {
      @Override
      protected void doFilterInternal(
          HttpServletRequest request, HttpServletResponse response, FilterChain chain)
          throws ServletException, IOException {
        if (!"POST".equals(request.getMethod())) {
          chain.doFilter(request, response);
          return;
        }
        byte[] bytes = request.getInputStream().readNBytes(MAX_REQUEST_BYTES + 1);
        if (bytes.length > MAX_REQUEST_BYTES) {
          response.sendError(413, "Request exceeds 32 KiB");
          return;
        }
        chain.doFilter(
            new HttpServletRequestWrapper(request) {
              @Override
              public ServletInputStream getInputStream() {
                var input = new ByteArrayInputStream(bytes);
                return new ServletInputStream() {
                  @Override
                  public int read() {
                    return input.read();
                  }

                  @Override
                  public boolean isFinished() {
                    return input.available() == 0;
                  }

                  @Override
                  public boolean isReady() {
                    return true;
                  }

                  @Override
                  public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("Synchronous MVC request body");
                  }
                };
              }

              @Override
              public BufferedReader getReader() {
                return new BufferedReader(
                    new InputStreamReader(
                        getInputStream(), java.nio.charset.StandardCharsets.UTF_8));
              }
            },
            response);
      }
    };
  }
}

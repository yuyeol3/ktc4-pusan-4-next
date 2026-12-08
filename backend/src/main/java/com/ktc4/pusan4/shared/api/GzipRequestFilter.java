package com.ktc4.pusan4.shared.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;

/**
 * {@code Content-Encoding: gzip} 인 요청 본문을 풀어서 넘긴다.
 *
 * <p>pickle 앞단 nginx 가 1MB 넘는 본문을 413 으로 막아, 화면이 큰 업로드 본문을 gzip 으로 보낸다.
 * 풀린 본문은 {@link #MAX_INFLATED_BYTES} 까지만 읽는다. gzip 이 아니거나 그보다 크면 본문 읽기가 실패해 400 이 된다.
 */
@Component
public class GzipRequestFilter extends OncePerRequestFilter {

    static final long MAX_INFLATED_BYTES = 50L * 1024 * 1024;

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        return !"gzip".equalsIgnoreCase(request.getHeader(HttpHeaders.CONTENT_ENCODING));
    }

    @Override
    protected void doFilterInternal(
        @NonNull HttpServletRequest request,
        @NonNull HttpServletResponse response,
        @NonNull FilterChain chain
    ) throws ServletException, IOException {
        chain.doFilter(new Inflated(request), response);
    }

    private static final class Inflated extends HttpServletRequestWrapper {

        private ServletInputStream body;

        Inflated(HttpServletRequest request) {
            super(request);
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (body == null) {
                body = new Bounded(new GZIPInputStream(super.getInputStream()));
            }
            return body;
        }

        // 압축된 길이라 풀린 본문과 맞지 않는다
        @Override
        public int getContentLength() {
            return -1;
        }

        @Override
        public long getContentLengthLong() {
            return -1;
        }
    }

    private static final class Bounded extends ServletInputStream {

        private final InputStream in;
        private long read;

        Bounded(InputStream in) {
            this.in = in;
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0) {
                count(1);
            }
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = in.read(buffer, offset, length);
            if (n > 0) {
                count(n);
            }
            return n;
        }

        private void count(int n) throws IOException {
            read += n;
            if (read > MAX_INFLATED_BYTES) {
                throw new IOException("풀린 요청 본문이 너무 크다");
            }
        }

        @Override
        public void close() throws IOException {
            in.close();
        }

        @Override
        public boolean isFinished() {
            return false;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
            throw new UnsupportedOperationException();
        }
    }
}

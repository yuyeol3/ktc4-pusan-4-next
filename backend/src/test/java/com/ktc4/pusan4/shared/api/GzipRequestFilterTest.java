package com.ktc4.pusan4.shared.api;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GzipRequestFilterTest {

    @Test
    void stops_reading_once_the_inflated_body_passes_the_limit() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/upload-batches");
        request.addHeader("Content-Encoding", "gzip");
        request.setContent(zeros(GzipRequestFilter.MAX_INFLATED_BYTES + 1));

        assertThatThrownBy(() -> new GzipRequestFilter().doFilter(request, new MockHttpServletResponse(),
            (req, res) -> req.getInputStream().readAllBytes()))
            .isInstanceOf(IOException.class);
    }

    private static byte[] zeros(long size) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[1 << 20];
        try (GZIPOutputStream zip = new GZIPOutputStream(out)) {
            for (long left = size; left > 0; left -= chunk.length) {
                zip.write(chunk, 0, (int) Math.min(chunk.length, left));
            }
        }
        return out.toByteArray();
    }
}

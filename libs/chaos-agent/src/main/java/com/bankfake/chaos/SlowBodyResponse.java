package com.bankfake.chaos;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;

/** Resposta que escreve o corpo em pedaços de 64 bytes, com pausa entre eles (SLOW_BODY). */
class SlowBodyResponse extends HttpServletResponseWrapper {

    private static final int CHUNK = 64;

    private final long delayMs;
    private ServletOutputStream stream;
    private PrintWriter writer;

    SlowBodyResponse(HttpServletResponse response, long delayMs) {
        super(response);
        this.delayMs = delayMs;
    }

    @Override
    public ServletOutputStream getOutputStream() throws IOException {
        if (stream == null) {
            stream = new SlowStream(super.getOutputStream());
        }
        return stream;
    }

    @Override
    public PrintWriter getWriter() throws IOException {
        if (writer == null) {
            writer = new PrintWriter(new OutputStreamWriter(getOutputStream(), getCharacterEncoding()));
        }
        return writer;
    }

    private final class SlowStream extends ServletOutputStream {
        private final ServletOutputStream delegate;

        SlowStream(ServletOutputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public void write(int b) throws IOException {
            delegate.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            int end = off + len;
            for (int pos = off; pos < end; pos += CHUNK) {
                delegate.write(b, pos, Math.min(CHUNK, end - pos));
                delegate.flush();
                if (pos + CHUNK < end) {
                    RuleDecision.sleep(delayMs);
                }
            }
        }

        @Override
        public void flush() throws IOException {
            delegate.flush();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }

        @Override
        public boolean isReady() {
            return delegate.isReady();
        }

        @Override
        public void setWriteListener(WriteListener listener) {
            delegate.setWriteListener(listener);
        }
    }
}

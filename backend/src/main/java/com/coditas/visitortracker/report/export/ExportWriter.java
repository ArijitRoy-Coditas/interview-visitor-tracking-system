package com.coditas.visitortracker.report.export;

import java.io.IOException;
import java.util.List;

/** Row-at-a-time output of an export. Cells are String, Number, LocalDateTime (company time zone) or null. Text cells are formula-safe. */
public interface ExportWriter extends AutoCloseable {
    void header(List<String> columns) throws IOException;

    void row(List<Object> cells) throws IOException;

    /** Finishes the file (for XLSX this is when the bytes are written) and releases temporary files. Does not close the stream. */
    @Override
    void close() throws IOException;
}

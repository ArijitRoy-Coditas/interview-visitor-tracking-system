package com.coditas.visitortracker.report.export;

import com.coditas.visitortracker.report.CsvSafe;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;

/** UTF-8 with a byte-order mark (Excel then reads accents correctly), CRLF rows, every text cell run through {@link CsvSafe}. */
public class CsvExportWriter implements ExportWriter {
    static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Writer out;
    private final CSVPrinter printer;

    public CsvExportWriter(OutputStream stream) throws IOException {
        this.out = new OutputStreamWriter(stream, StandardCharsets.UTF_8);
        this.out.write('﻿');
        this.printer = new CSVPrinter(out, CSVFormat.DEFAULT);
    }

    @Override
    public void header(List<String> columns) throws IOException { printer.printRecord(columns.stream().map(CsvSafe::cell).toList()); }

    @Override
    public void row(List<Object> cells) throws IOException {
        List<Object> safe = new ArrayList<>(cells.size());
        for (Object c : cells) {
            if (c instanceof LocalDateTime t) safe.add(STAMP.format(t));
            else if (c instanceof Number || c == null) safe.add(c); // numbers are never text, so "-5" stays a number
            else safe.add(CsvSafe.cell(c));
        }
        printer.printRecord(safe);
    }

    @Override
    public void close() throws IOException { printer.flush(); out.flush(); }
}

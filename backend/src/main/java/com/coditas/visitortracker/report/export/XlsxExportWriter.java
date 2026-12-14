package com.coditas.visitortracker.report.export;

import com.coditas.visitortracker.report.CsvSafe;
import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

/** Streaming workbook: only 200 rows are held in memory, the rest goes to a temporary file that {@link #close()} deletes. */
public class XlsxExportWriter implements ExportWriter {
    private final OutputStream stream;
    private final SXSSFWorkbook book = new SXSSFWorkbook(200);
    private final SXSSFSheet sheet;
    private final CellStyle dateStyle, headStyle;
    private int next = 0, columns = 0;

    public XlsxExportWriter(OutputStream stream) {
        this.stream = stream;
        this.sheet = book.createSheet("Interviews");
        this.dateStyle = book.createCellStyle();
        this.dateStyle.setDataFormat(book.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
        Font bold = book.createFont();
        bold.setBold(true);
        this.headStyle = book.createCellStyle();
        this.headStyle.setFont(bold);
    }

    @Override
    public void header(List<String> cols) {
        columns = cols.size();
        Row r = sheet.createRow(next++);
        for (int i = 0; i < cols.size(); i++) {
            Cell c = r.createCell(i);
            c.setCellValue(CsvSafe.cell(cols.get(i)));
            c.setCellStyle(headStyle);
            sheet.setColumnWidth(i, Math.min(Math.max(cols.get(i).length() + 4, 12), 40) * 256);
        }
        sheet.createFreezePane(0, 1);
    }

    @Override
    public void row(List<Object> cells) {
        Row r = sheet.createRow(next++);
        for (int i = 0; i < cells.size(); i++) {
            Object v = cells.get(i);
            if (v == null) continue;
            Cell c = r.createCell(i);
            if (v instanceof LocalDateTime t) { c.setCellValue(t); c.setCellStyle(dateStyle); }
            else if (v instanceof Number n) c.setCellValue(n.doubleValue());
            else c.setCellValue(CsvSafe.cell(v)); // a string cell, never a formula - and the same quote prefix as in the CSV
        }
    }

    @Override
    public void close() throws IOException {
        try {
            if (next > 0 && columns > 0) sheet.setAutoFilter(new org.apache.poi.ss.util.CellRangeAddress(0, Math.max(next - 1, 0), 0, columns - 1));
            book.write(stream);
            stream.flush();
        } finally {
            book.dispose();
            book.close();
        }
    }
}

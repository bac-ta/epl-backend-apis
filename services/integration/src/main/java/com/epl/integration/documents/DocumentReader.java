package com.epl.integration.documents;

import org.apache.commons.csv.CSVFormat;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns a document into the text the LLM reads. Tables keep one line per row, prefixed with the row number and
 * cells separated by " | ", so the model (and its issues) can point at rows. Nothing is cut: a text longer than
 * {@code maxChars} is refused, as a partial reading would silently lose lines.
 * <p>
 * The format comes from the content, not from the name the client sent: PDF ({@code %PDF}), XLSX (a ZIP),
 * otherwise CSV in UTF-8. Scanned PDFs (no text layer) and legacy .xls are refused.
 */
public class DocumentReader {

    private static final byte[] PDF = "%PDF".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ZIP = {'P', 'K', 3, 4};
    private static final byte[] OLE2 = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0};

    private final int maxChars;

    public DocumentReader(int maxChars) {
        this.maxChars = maxChars;
    }

    public String read(String fileName, byte[] content) {
        String text;
        if (startsWith(content, PDF)) {
            text = pdf(content);
        } else if (startsWith(content, ZIP)) {
            text = xlsx(content);
        } else if (startsWith(content, OLE2)) {
            throw new DocumentReadException("Legacy .xls files are not supported; save the file as .xlsx or .csv");
        } else {
            text = csv(content);
        }
        if (text.isBlank()) {
            throw new DocumentReadException(startsWith(content, PDF)
                    ? "The PDF has no text layer (a scan?); only PDFs with text are supported for now"
                    : "The document " + fileName + " is empty");
        }
        if (text.length() > maxChars) {
            throw new DocumentReadException("The document is too long to read at once (" + text.length()
                    + " characters, at most " + maxChars + "); split it into several files");
        }
        return text;
    }

    private static String pdf(byte[] content) {
        try (var document = Loader.loadPDF(content)) {
            if (document.isEncrypted()) {
                throw new DocumentReadException("The PDF is encrypted");
            }
            var stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            var text = new StringBuilder();
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                var pageText = stripper.getText(document).strip();
                if (!pageText.isEmpty()) {
                    text.append("--- page ").append(page).append(" ---\n").append(pageText).append('\n');
                }
            }
            return text.toString();
        } catch (IOException e) {
            throw new DocumentReadException("The PDF cannot be read: " + e.getMessage());
        }
    }

    private static String xlsx(byte[] content) {
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(content))) {
            var formatter = new DataFormatter(Locale.ROOT);
            var evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            var text = new StringBuilder();
            for (var sheet : workbook) {
                var rows = new ArrayList<String>();
                for (Row row : sheet) {
                    var cells = new ArrayList<String>();
                    for (int column = 0; column < Math.max(row.getLastCellNum(), 0); column++) {
                        var cell = row.getCell(column);
                        cells.add(cell == null ? "" : clean(formatter.formatCellValue(cell, evaluator)));
                    }
                    addRow(rows, row.getRowNum() + 1, cells);
                }
                if (!rows.isEmpty()) {
                    text.append("--- sheet ").append(sheet.getSheetName()).append(" ---\n");
                    rows.forEach(row -> text.append(row).append('\n'));
                }
            }
            return text.toString();
        } catch (IOException | RuntimeException e) {
            if (e instanceof DocumentReadException read) {
                throw read;
            }
            throw new DocumentReadException("The spreadsheet cannot be read (only .xlsx is supported): " + e.getMessage());
        }
    }

    private static String csv(byte[] content) {
        String decoded;
        try {
            decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new DocumentReadException("The file is neither a PDF, an .xlsx nor a UTF-8 CSV");
        }
        if (decoded.startsWith("﻿")) {
            decoded = decoded.substring(1);
        }
        var delimiter = guessDelimiter(decoded);
        var rows = new ArrayList<String>();
        // empty lines are records too, so the row numbers stay those of the file
        try (var parser = CSVFormat.DEFAULT.builder().setDelimiter(delimiter).setIgnoreEmptyLines(false).get()
                .parse(new StringReader(decoded))) {
            int rowNo = 0;
            for (var record : parser) {
                rowNo++;
                var cells = new ArrayList<String>();
                record.forEach(cell -> cells.add(clean(cell)));
                addRow(rows, rowNo, cells);
            }
        } catch (IOException | RuntimeException e) {
            throw new DocumentReadException("The CSV cannot be read: " + e.getMessage());
        }
        return String.join("\n", rows);
    }

    /** The first line decides: tab, semicolon or comma. */
    private static char guessDelimiter(String text) {
        var end = text.indexOf('\n');
        var first = end < 0 ? text : text.substring(0, end);
        var tabs = first.chars().filter(c -> c == '\t').count();
        var semicolons = first.chars().filter(c -> c == ';').count();
        var commas = first.chars().filter(c -> c == ',').count();
        if (tabs > commas && tabs >= semicolons) {
            return '\t';
        }
        return semicolons > commas ? ';' : ',';
    }

    /** Empty rows are left out; the row number stays the file's own. */
    private static void addRow(List<String> rows, int rowNo, List<String> cells) {
        var last = cells.size();
        while (last > 0 && cells.get(last - 1).isEmpty()) {
            last--;
        }
        if (last > 0) {
            rows.add("row " + rowNo + ": " + String.join(" | ", cells.subList(0, last)));
        }
    }

    private static String clean(String cell) {
        return cell.replace('\n', ' ').replace('\r', ' ').replace('|', '/').strip();
    }

    private static boolean startsWith(byte[] content, byte[] prefix) {
        if (content.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (content[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    /** The document cannot be turned into text; the message is for the user. */
    public static class DocumentReadException extends RuntimeException {

        public DocumentReadException(String message) {
            super(message);
        }
    }
}

package com.epl.integration.documents;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentReaderTests {

    private final DocumentReader reader = new DocumentReader(10_000);

    @Test
    void csvKeepsRowNumbersAndSkipsEmptyRows() {
        var csv = "﻿Item,Description,Qty\nA-1,\"Bolt, M6\",100\n\n,,\nA-2,Nut,50\n";
        assertThat(reader.read("list.csv", csv.getBytes(StandardCharsets.UTF_8))).isEqualTo("""
                row 1: Item | Description | Qty
                row 2: A-1 | Bolt, M6 | 100
                row 5: A-2 | Nut | 50""");
    }

    @Test
    void semicolonAndTabSeparatedCsv() {
        assertThat(reader.read("a.csv", "Item;Qty\nA-1;1,5\n".getBytes(StandardCharsets.UTF_8)))
                .contains("row 2: A-1 | 1,5");
        assertThat(reader.read("a.tsv", "Item\tQty\nA-1\t7\n".getBytes(StandardCharsets.UTF_8)))
                .contains("row 2: A-1 | 7");
    }

    @Test
    void xlsxEverySheetWithFormattedValues() throws IOException {
        var out = new ByteArrayOutputStream();
        try (var workbook = new XSSFWorkbook()) {
            var sheet = workbook.createSheet("Packing list");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("Item");
            header.createCell(1).setCellValue("Qty");
            var line = sheet.createRow(2);
            line.createCell(0).setCellValue("A-1");
            line.createCell(1).setCellValue(24);
            var total = sheet.createRow(3);
            total.createCell(0).setCellValue("Total");
            total.createCell(1).setCellFormula("B3*2");
            workbook.write(out);
        }
        assertThat(reader.read("list.xlsx", out.toByteArray())).isEqualTo("""
                --- sheet Packing list ---
                row 1: Item | Qty
                row 3: A-1 | 24
                row 4: Total | 48
                """);
    }

    @Test
    void pdfTextLayerByPage() throws IOException {
        assertThat(reader.read("asn.pdf", pdf("ASN 4711", "A-1 Bolt 100")))
                .contains("--- page 1 ---").contains("ASN 4711").contains("A-1 Bolt 100");
    }

    @Test
    void refusesWhatItCannotReadFully() throws IOException {
        assertThatThrownBy(() -> reader.read("scan.pdf", pdf()))
                .isInstanceOf(DocumentReader.DocumentReadException.class).hasMessageContaining("no text layer");
        assertThatThrownBy(() -> reader.read("latin1.csv", "Größe;1\n".getBytes(StandardCharsets.ISO_8859_1)))
                .isInstanceOf(DocumentReader.DocumentReadException.class).hasMessageContaining("UTF-8");
        assertThatThrownBy(() -> reader.read("old.xls", new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, 0}))
                .isInstanceOf(DocumentReader.DocumentReadException.class).hasMessageContaining(".xls");
        var big = "x,1\n".repeat(5_000);
        assertThatThrownBy(() -> reader.read("big.csv", big.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(DocumentReader.DocumentReadException.class).hasMessageContaining("too long");
    }

    /** A one-page PDF with these text lines; none = a page without text, like a scan. */
    private static byte[] pdf(String... lines) throws IOException {
        try (var document = new PDDocument(); var out = new ByteArrayOutputStream()) {
            var page = new PDPage();
            document.addPage(page);
            if (lines.length > 0) {
                try (var stream = new PDPageContentStream(document, page)) {
                    stream.beginText();
                    stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    stream.newLineAtOffset(50, 700);
                    for (var line : lines) {
                        stream.showText(line);
                        stream.newLineAtOffset(0, -16);
                    }
                    stream.endText();
                }
            }
            document.save(out);
            return out.toByteArray();
        }
    }
}

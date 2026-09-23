package com.paperjoin.app;

import android.content.Context;
import android.net.Uri;
import android.test.InstrumentationTestCase;

import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.text.PDFTextStripper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class OfficeConverterTest extends InstrumentationTestCase {
    public void testDocxPptxAndXlsxConvertLocallyToPdf() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        PDFBoxResourceLoader.init(context);
        File directory = new File(context.getFilesDir(), "office-test");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        File docx = new File(directory, "sample.docx");
        File pptx = new File(directory, "sample.pptx");
        File xlsx = new File(directory, "sample.xlsx");
        File[] outputs = {new File(directory, "docx.pdf"), new File(directory, "pptx.pdf"), new File(directory, "xlsx.pdf")};
        try {
            writeDocx(docx, "PAPERJOIN DOCX TEST");
            try (InputStream in = getInstrumentation().getContext().getAssets().open("sample.pptx");
                 FileOutputStream out = new FileOutputStream(pptx)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            }
            writeXlsx(xlsx, "PAPERJOIN XLSX TEST");
            File[] inputs = {docx, pptx, xlsx};
            String[] names = {"sample.docx", "sample.pptx", "sample.xlsx"};
            String[] expected = {"PAPERJOIN DOCX TEST", "PAPERJOIN PPTX TEST", "PAPERJOIN XLSX TEST"};
            OfficeConverter converter = new OfficeConverter(context);
            for (int i = 0; i < inputs.length; i++) {
                converter.convert(inputs[i], names[i], outputs[i]);
                try (PDDocument pdf = PDDocument.load(outputs[i])) {
                    assertTrue(names[i] + " must make PDF pages", pdf.getNumberOfPages() >= 1);
                    assertTrue(names[i] + " text is preserved", new PDFTextStripper().getText(pdf).contains(expected[i]));
                }
            }
            PdfEngine engine = new PdfEngine(context);
            java.util.List<PageItem> imported = engine.importUri(Uri.fromFile(docx));
            assertEquals(1, imported.size());
            assertTrue(imported.get(0).sourcePath.endsWith(".pdf"));
            for (PageItem page : imported) {
                new File(page.sourcePath).delete();
                new File(page.thumbnailPath).delete();
            }
        } finally {
            for (File file : new File[]{docx, pptx, xlsx, outputs[0], outputs[1], outputs[2]}) file.delete();
            directory.delete();
        }
    }

    private static void writeDocx(File file, String text) throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>");
        entries.put("_rels/.rels", "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>");
        entries.put("word/document.xml", "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body><w:p><w:r><w:t>" + text + "</w:t></w:r></w:p><w:sectPr/></w:body></w:document>");
        writeZip(file, entries);
    }

    private static void writeXlsx(File file, String text) throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("[Content_Types].xml", "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/><Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/></Types>");
        entries.put("_rels/.rels", "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
        entries.put("xl/workbook.xml", "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet name=\"Sheet1\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
        entries.put("xl/_rels/workbook.xml.rels", "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/></Relationships>");
        entries.put("xl/worksheets/sheet1.xml", "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData><row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>" + text + "</t></is></c></row></sheetData></worksheet>");
        writeZip(file, entries);
    }

    private static void writeZip(File file, Map<String, String> entries) throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }
}

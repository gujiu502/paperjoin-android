package com.paperjoin.app;

import android.content.Context;
import android.content.res.AssetManager;
import android.net.Uri;

import org.libreoffice.kit.Document;
import org.libreoffice.kit.LibreOfficeKit;
import org.libreoffice.kit.Office;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Converts supported local Office documents through LibreOfficeKit. Call from a worker thread. */
public final class OfficeConverter {
    private static final Object LOCK = new Object();
    private static Office office;
    private static final String VERSION = "26.2.6.3";
    public static final String[] MIME_TYPES = {
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.oasis.opendocument.text",
            "application/vnd.oasis.opendocument.spreadsheet",
            "application/vnd.oasis.opendocument.presentation",
            "application/rtf",
            "text/rtf",
            "text/plain",
            "text/csv"
    };
    private static final String[] EXTENSIONS = {
            "doc", "docx", "ppt", "pptx", "xls", "xlsx", "odt", "ods", "odp", "rtf", "txt", "csv"
    };

    private final Context context;

    public OfficeConverter(Context context) {
        this.context = context.getApplicationContext();
    }

    public static boolean supports(String name) {
        if (name == null) return false;
        int dot = name.lastIndexOf('.');
        if (dot < 0) return false;
        String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        for (String supported : EXTENSIONS) if (extension.equals(supported)) return true;
        return false;
    }

    public File convert(File input, String originalName, File output) throws IOException {
        if (input == null || !input.isFile() || input.length() == 0) throw new IOException("Office 文件不存在或內容為空。");
        if (input.length() > 250L * 1024 * 1024) throw new IOException("單一 Office 文件上限為 250 MB。");
        if (!supports(originalName)) throw new IOException("不支援這種 Office 文件格式。");
        if (output == null || output.getParentFile() == null) throw new IOException("Office PDF 儲存位置無效。");
        File inputFile = input.getCanonicalFile();
        File root = context.getFilesDir().getCanonicalFile();
        if (!inputFile.getPath().startsWith(root.getPath() + File.separator))
            throw new IOException("Office 文件必須先匯入 App 的本機工作區。");
        File outputFile = output.getCanonicalFile();
        if (!outputFile.getPath().startsWith(root.getPath() + File.separator) || outputFile.equals(inputFile))
            throw new IOException("Office PDF 必須儲存在 App 的本機工作區。");
        File parent = outputFile.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("無法建立 Office PDF 暫存資料夾。");
        if (outputFile.exists() && !outputFile.delete()) throw new IOException("無法建立 Office PDF 暫存檔。");

        synchronized (LOCK) {
            try {
                prepareRuntimeAssets();
                LibreOfficeKit.init(context);
                if (office == null) office = new Office(LibreOfficeKit.getLibreOfficeKitHandle());
                Document document = null;
                String failure = null;
                try {
                    document = office.documentLoad(inputFile.getAbsolutePath());
                    if (document == null) {
                        failure = error(office);
                        office = null;
                        throw new IOException("無法讀取 Office 文件" + detail(failure)
                                + "。請移除開啟密碼，並確認文件未損毀。");
                    }
                    String loadError = error(office);
                    if (!loadError.isEmpty()) {
                        office = null;
                        throw new IOException("Office 文件無法開啟" + detail(loadError) + "。");
                    }
                    String destination = Uri.fromFile(outputFile).toString();
                    document.saveAs(destination, "pdf", "");
                    failure = error(office);
                    if (!failure.isEmpty()) {
                        office = null;
                        throw new IOException("Office 文件轉成 PDF 失敗" + detail(failure) + "。");
                    }
                } catch (RuntimeException error) {
                    office = null;
                    throw new IOException("Office 文件轉換失敗" + detail(error.getMessage()) + "。", error);
                } finally {
                    if (document != null) {
                        try { document.destroy(); }
                        catch (RuntimeException ignored) { }
                    }
                }
                if (!outputFile.isFile() || outputFile.length() < 8 || outputFile.length() > 250L * 1024 * 1024)
                    throw new IOException("Office 沒有產生有效 PDF，或轉換結果超過 250 MB。");
                try (InputStream stream = context.getContentResolver().openInputStream(Uri.fromFile(outputFile))) {
                    byte[] header = new byte[1024];
                    int count = stream == null ? -1 : stream.read(header);
                    if (count < 5 || !new String(header, 0, count, StandardCharsets.ISO_8859_1).contains("%PDF-"))
                        throw new IOException("Office 轉換結果不是有效 PDF。");
                }
                return outputFile;
            } catch (IOException error) {
                outputFile.delete();
                throw error;
            } catch (OutOfMemoryError error) {
                outputFile.delete();
                throw new IOException("Office 文件過大，記憶體不足。", error);
            } catch (RuntimeException error) {
                office = null;
                outputFile.delete();
                throw new IOException("Office 轉換引擎初始化失敗。", error);
            } catch (LinkageError error) {
                office = null;
                outputFile.delete();
                throw new IOException("LibreOffice 原生引擎無法啟動，請重新安裝 App 或檢查裝置架構。", error);
            }
        }
    }

    private void prepareRuntimeAssets() throws IOException {
        File marker = new File(context.getFilesDir(), ".paperjoin-office-" + VERSION);
        if (marker.isFile()) return;
        AssetManager assets = context.getAssets();
        String[] roots;
        try { roots = assets.list("unpack"); }
        catch (IOException error) { throw new IOException("找不到 LibreOffice 字型及執行資源。", error); }
        if (roots == null || roots.length == 0) throw new IOException("LibreOffice 執行資源不完整，請重新安裝 App。");
        for (String root : roots) copyAssetTree(assets, "unpack/" + root, context.getApplicationInfo().dataDir + File.separator + root);
        File temporary = new File(marker.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temporary)) {
            out.write(VERSION.getBytes(StandardCharsets.US_ASCII));
            out.getFD().sync();
        }
        if (!temporary.renameTo(marker)) {
            temporary.delete();
            throw new IOException("無法完成 LibreOffice 本機資源設定。");
        }
    }

    private static void copyAssetTree(AssetManager assets, String source, String target) throws IOException {
        String[] children = assets.list(source);
        if (children == null) throw new IOException("LibreOffice 資源清單無效。");
        File destination = new File(target);
        if (children.length > 0) {
            if (!destination.isDirectory() && !destination.mkdirs()) throw new IOException("無法建立 LibreOffice 字型資料夾。");
            for (String child : children) copyAssetTree(assets, source + "/" + child, target + File.separator + child);
            return;
        }
        File parent = destination.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) throw new IOException("無法準備 LibreOffice 執行資源。");
        try (InputStream in = assets.open(source); FileOutputStream out = new FileOutputStream(destination)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            out.getFD().sync();
        }
        if (destination.length() == 0) throw new IOException("LibreOffice 執行資源不完整。");
    }

    private static String error(Office office) {
        try {
            String text = office.getError();
            return text == null ? "" : text.trim();
        } catch (RuntimeException ignored) { return ""; }
    }

    private static String detail(String message) {
        if (message == null || message.trim().isEmpty()) return "";
        String clean = message.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", " ").trim();
        return clean.isEmpty() ? "" : "（" + clean.substring(0, Math.min(clean.length(), 240)) + "）";
    }
}

package com.xtfcg.orchestraresearch.rag.document;
import com.xtfcg.orchestraresearch.rag.ingest.ImportException;

import cn.hutool.core.util.StrUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.tika.Tika;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/**
 * 文档加载器：把上传/内置文档字节解析为纯文本
 * <p>
 * 支持格式：docx（POI XWPF，段落 + 表格双通道，注意 getParagraphs() 不含表内段落）、
 * txt/md（UTF-8）。MIME 由 Tika core 检测，其余格式抛 {@link UnsupportedDocumentException}。
 */
@Slf4j
@Component
public class DocumentLoader {

    private final Tika tika = new Tika();

    /**
     * 解析文档为纯文本。
     *
     * @param bytes    文档字节
     * @param fileName 原始文件名（用于 MIME 检测与扩展名分发）
     * @return 文档文本内容
     * @throws UnsupportedDocumentException 格式不支持或内容为空
     */
    public DocumentContent load(byte[] bytes, String fileName) {
        if (bytes == null || bytes.length == 0) {
            throw new UnsupportedDocumentException("文件内容为空，无法解析");
        }
        var mime = detectMime(bytes, fileName);
        if (StrUtil.endWithIgnoreCase(fileName, ".docx")) {
            return new DocumentContent(parseDocx(bytes));
        }
        if (StrUtil.endWithAnyIgnoreCase(fileName, ".txt", ".md", ".markdown")) {
            return new DocumentContent(new String(bytes, StandardCharsets.UTF_8));
        }
        throw new UnsupportedDocumentException(StrUtil.format(
                "不支持的文件格式：{}（mime={}），当前仅支持 docx/txt/md", fileName, mime));
    }

    /**
     * POI 解析 docx：段落 + 表格（单元格以换行分隔，空行/空单元格跳过）
     */
    private String parseDocx(byte[] bytes) {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            var sb = new StringBuilder();
            for (XWPFParagraph paragraph : doc.getParagraphs()) {
                appendText(sb, paragraph.getText());
            }
            for (XWPFTable table : doc.getTables()) {
                for (var row : table.getRows()) {
                    for (var cell : row.getTableCells()) {
                        appendText(sb, cell.getText());
                    }
                }
            }
            return sb.toString();
        } catch (ImportException e) {
            throw e;
        } catch (Exception e) {
            throw new ImportException("docx 解析失败：" + e.getMessage(), e);
        }
    }

    private static void appendText(StringBuilder sb, String text) {
        var line = StrUtil.nullToEmpty(text).trim();
        if (StrUtil.isNotBlank(line)) {
            sb.append(line).append('\n');
        }
    }

    private String detectMime(byte[] bytes, String fileName) {
        try {
            return StrUtil.nullToEmpty(tika.detect(bytes, fileName));
        } catch (Exception e) {
            log.warn("MIME 检测失败: {}", e.getMessage());
            return "unknown";
        }
    }

    /**
     * 文档解析结果
     */
    public record DocumentContent(String content) {
    }
}

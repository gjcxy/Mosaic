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
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * 文档加载器：把上传/内置文档字节解析为纯文本
 * <p>
 * 支持格式：docx（POI XWPF，段落 + 表格双通道，注意 getParagraphs() 不含表内段落）、
 * txt/md（UTF-8，非 UTF-8 时回退 GBK）。MIME 由 Tika core 检测，
 * 其余格式抛 {@link UnsupportedDocumentException}。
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
            return new DocumentContent(decodeText(bytes));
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

    /**
     * 解析文本文件字节：优先严格按 UTF-8 解，失败则回退 GBK。
     * <p>
     * GBK 的中文字节序列几乎不可能同时是合法 UTF-8，所以"严格解失败"是个很准的判据；
     * 若直接用宽松的 UTF-8 解码，中文 Windows 上的 GBK 文档会被静默解成乱码入库。
     */
    private static String decodeText(byte[] bytes) {
        try {
            // 严格模式：遇到非法序列直接报错，而不是默默替换成 U+FFFD 后继续
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            // 非 UTF-8（中文 Windows 下多为 GBK）：按 GBK 再解一次，避免整篇乱码入库
            log.warn("文件不是合法 UTF-8，按 GBK 解析: {}", e.getMessage());
            return new String(bytes, Charset.forName("GBK"));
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

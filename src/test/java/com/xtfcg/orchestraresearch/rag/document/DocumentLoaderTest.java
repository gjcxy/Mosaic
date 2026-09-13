package com.xtfcg.orchestraresearch.rag.document;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DocumentLoader 单元测试：docx（段落+表格）、txt/md、不支持格式、空内容
 */
class DocumentLoaderTest {

    private final DocumentLoader loader = new DocumentLoader();

    @Test
    void docxParagraphsAndTablesAreExtracted() throws Exception {
        var bytes = buildDocx();
        var result = loader.load(bytes, "test.docx");
        assertThat(result.content())
                .contains("第一段内容")
                .contains("第二段内容")
                // 表格单元格文本：getParagraphs() 不含表内段落，需表格通道提取
                .contains("单元格A")
                .contains("单元格B");
    }

    @Test
    void txtIsReadAsUtf8() {
        var result = loader.load("中文文本内容。\n第二行。".getBytes(StandardCharsets.UTF_8), "notes.txt");
        assertThat(result.content()).contains("中文文本内容").contains("第二行");
    }

    @Test
    void markdownIsReadAsUtf8() {
        var result = loader.load("# 标题\n正文".getBytes(StandardCharsets.UTF_8), "guide.md");
        assertThat(result.content()).contains("# 标题").contains("正文");
    }

    @Test
    void gbkTextFallsBackToGbk() {
        // 中文 Windows 上的常见编码：GBK 的字节序列不是合法 UTF-8，应回退按 GBK 解出正确内容
        var gbk = Charset.forName("GBK");
        var result = loader.load("中文文本内容。\n第二行。".getBytes(gbk), "notes.txt");
        assertThat(result.content()).contains("中文文本内容").contains("第二行");
    }

    @Test
    void unsupportedFormatThrows() {
        assertThatThrownBy(() -> loader.load(new byte[]{1, 2, 3}, "archive.pdf"))
                .isInstanceOf(UnsupportedDocumentException.class)
                .hasMessageContaining("不支持的文件格式");
    }

    @Test
    void emptyContentThrows() {
        assertThatThrownBy(() -> loader.load(new byte[0], "empty.docx"))
                .isInstanceOf(UnsupportedDocumentException.class)
                .hasMessageContaining("文件内容为空");
    }

    /**
     * 用 POI 在内存构造含段落与表格的 docx
     */
    private byte[] buildDocx() throws Exception {
        try (XWPFDocument doc = new XWPFDocument();
             var out = new ByteArrayOutputStream()) {
            doc.createParagraph().createRun().setText("第一段内容");
            doc.createParagraph().createRun().setText("第二段内容");
            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).setText("单元格A");
            table.getRow(0).getCell(1).setText("单元格B");
            doc.write(out);
            return out.toByteArray();
        }
    }
}

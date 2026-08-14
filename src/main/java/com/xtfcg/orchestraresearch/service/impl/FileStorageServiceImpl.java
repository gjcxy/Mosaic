package com.xtfcg.orchestraresearch.service.impl;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.service.FileStorageService;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@Slf4j
@Service
public class FileStorageServiceImpl implements FileStorageService {

    private final Tika tika = new Tika();
    @Value("${file.base:/tmp/}")
    private String baseFolder;
    @Value("${file.domain:http://localhost:8090}")
    private String domain;


    @Override
    public String saveFile(byte[] data) {
        var uuid = IdUtil.fastSimpleUUID();
        FileUtil.writeBytes(data,this.getFilePath(uuid));
        return uuid;
    }

    private String getFilePath(String uuid) {
        return baseFolder + uuid;
    }

    @Override
    public String generateDownloadUrl(String name, String uuid) {
        return StrUtil.format("{}{}?name={}",
                domain,
                StrUtil.format(DOWNLOAD_PATH, Map.of("uuid", uuid)),
                name);
    }

    @Override
    public String generateOpenUrl(String uuid) {
        return StrUtil.format("{}{}",
                domain,
                StrUtil.format(OPEN_PATH, Map.of("uuid", uuid)));
    }

    @Override
    public DownloadTableContent generateDownloadableContent(String uuid) {
        byte[] bytes = this.getFileBytes(uuid);
        if (bytes == null) {
            log.warn("文件不存在，uuid:{}", uuid);
            return new DownloadTableContent(MediaType.APPLICATION_OCTET_STREAM, new ByteArrayInputStream(new byte[0]));
        }
        // 通过tika检测文件类型：基于字节内容检测，避免 tika 消耗流导致下载内容缺失
        String mimeType;
        try {
            mimeType = tika.detect(bytes);
        } catch (Exception e) {
            log.error("IOException in generateDownloadableContent", e);
            mimeType = MediaType.APPLICATION_OCTET_STREAM_VALUE;
        }
        return new DownloadTableContent(new MediaType(MediaType.valueOf(mimeType), StandardCharsets.UTF_8),
                new ByteArrayInputStream(bytes));
    }

    @Override
    public byte[] getFileBytes(String uuid) {
        if (!FileUtil.exist(this.getFilePath(uuid))) {
            return null;
        }
        return FileUtil.readBytes(this.getFilePath(uuid));
    }
}

package com.familyfund.core.export;

/**
 * Tệp đã render: nội dung + tên tệp gợi ý + MIME type để controller gắn header.
 *
 * @param content     nội dung tệp
 * @param filename    tên tệp tải về
 * @param contentType MIME type tương ứng
 */
public record ExportFile(byte[] content, String filename, String contentType) {}
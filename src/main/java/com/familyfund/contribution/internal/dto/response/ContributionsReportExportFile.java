package com.familyfund.contribution.internal.dto.response;

/**
 * A generated export file of the contributions report (US-68): the bytes plus what the HTTP layer needs to send it.
 *
 * @param content     file bytes
 * @param filename    suggested download name, e.g. {@code bao-cao-dong-gop-20261204-1530.xlsx}
 * @param contentType MIME type of {@code content}
 */
public record ContributionsReportExportFile(
        byte[] content,
        String filename,
        String contentType
) {}

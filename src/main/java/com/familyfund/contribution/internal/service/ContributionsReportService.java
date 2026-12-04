package com.familyfund.contribution.internal.service;

import com.familyfund.contribution.internal.dto.response.ContributionsReportResponse;
import com.familyfund.contribution.internal.dto.response.ContributionsReportExportFile;

import java.time.LocalDate;

/**
 * Contributions report service (US-68): the read-only list a treasurer exports — contributor name, cash amount, in-kind
 * offering (quantity, unit, converted value, lifecycle status) and the money total.
 */
public interface ContributionsReportService {

    /**
     * Builds one page of the contributions report for the current tenant.
     *
     * @param eventId  optional event filter ({@code null} = every event of the clan)
     * @param from     optional inclusive start date of {@code contribution_date}
     * @param to       optional inclusive end date of {@code contribution_date}
     * @param type     {@code Cash} / {@code InKind}, {@code null} = both
     * @param branchId optional branch filter on the contributor's branch
     * @param page     zero-based page index
     * @param size     page size (already normalised by the controller)
     * @return the report page plus totals over the whole filtered set
     * @throws com.familyfund.core.exception.BadRequestException      when a filter value is invalid
     * @throws com.familyfund.core.exception.ResourceNotFoundException when the event does not belong to the clan
     */
    ContributionsReportResponse getContributionsList(String eventId,
                                                     LocalDate from,
                                                     LocalDate to,
                                                     String type,
                                                     String branchId,
                                                     int page,
                                                     int size);

    /**
     * Renders the <em>entire</em> filtered report as a downloadable file, paging through the data set internally so
     * the export is not limited by the JSON endpoint's page cap.
     *
     * @param eventId  optional event filter
     * @param from     optional inclusive start date
     * @param to       optional inclusive end date
     * @param type     {@code Cash} / {@code InKind}, {@code null} = both
     * @param branchId optional branch filter
     * @param format   {@code xlsx} | {@code csv} | {@code pdf}
     * @return the rendered file (bytes, filename, MIME type)
     * @throws com.familyfund.core.exception.BadRequestException      for an unsupported format or invalid filter
     * @throws com.familyfund.core.exception.ResourceNotFoundException when the event does not belong to the clan
     */
    ContributionsReportExportFile exportContributionsList(String eventId,
                                                          LocalDate from,
                                                          LocalDate to,
                                                          String type,
                                                          String branchId,
                                                          String format);
}

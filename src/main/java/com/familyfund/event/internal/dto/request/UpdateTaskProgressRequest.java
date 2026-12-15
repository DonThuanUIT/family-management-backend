package com.familyfund.event.internal.dto.request;
import jakarta.validation.constraints.*;
public record UpdateTaskProgressRequest(
 @NotNull @Min(value=0,message="Tiến độ từ 0 đến 100") @Max(value=100,message="Tiến độ từ 0 đến 100") Integer progressPercent,
 @Size(max=2000,message="Ghi chú tối đa 2000 ký tự") String note) {}

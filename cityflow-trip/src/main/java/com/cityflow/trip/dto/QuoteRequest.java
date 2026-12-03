package com.cityflow.trip.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 算钱请求（trip 侧自定义）。
 *
 * <p>与 pricing 服务那份字段一致，但不共享 jar——理由同 DriverCandidateVO：
 * 共享 jar 会让两个服务的发布节奏绑在一起。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class QuoteRequest {

    private Integer cityId;

    private Integer distanceM;

    private Integer durationS;
}

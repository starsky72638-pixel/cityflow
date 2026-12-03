package com.cityflow.pricing.controller;

import com.cityflow.pricing.dto.QuoteRequest;
import com.cityflow.pricing.dto.QuoteResult;
import com.cityflow.pricing.service.PricingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 计价接口。
 *
 * <p>用 POST 而不是 GET 是因为传的是"计算输入"而不是"资源标识"，
 * 而且 distance/duration 组合是有语义的计算请求。
 */
@RestController
@RequestMapping("/pricing")
@RequiredArgsConstructor
public class PricingController {

    private final PricingService pricingService;

    /** POST /pricing/quote */
    @PostMapping("/quote")
    public QuoteResult quote(@RequestBody @Valid QuoteRequest req) {
        return pricingService.quote(req);
    }
}

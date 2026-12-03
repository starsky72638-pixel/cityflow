package com.cityflow.gateway.error;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 网关统一错误响应。
 *
 * <p><b>解决什么问题：</b>不加这个的话，网关出错会走 Spring Boot 默认的
 * {@code DefaultErrorWebExceptionHandler}，返回的是 {@code {"timestamp":...,"path":...,"status":500,"error":"Internal Server Error"}}
 * ——字段名和业务服务的错误格式对不上，前端要写两套解析逻辑。
 * 下游服务不可达时更是直接吐一坨 Netty 堆栈。
 *
 * <p><b>为什么 {@code @Order(-2)}：</b>Spring Boot 自动配置的
 * {@code DefaultErrorWebExceptionHandler} 是 {@code @Order(-1)}，
 * 两者都实现 {@link ErrorWebExceptionHandler}，只有 order 更小的那个会生效。
 *
 * <p><b>映射规则：</b>
 * <ul>
 *   <li>lb:// 找不到实例 → 503。Spring Cloud Gateway 的 {@code NotFoundException}
 *       本身就是 {@code ResponseStatusException(SERVICE_UNAVAILABLE)}</li>
 *   <li>连不上下游（Connection refused）→ 503</li>
 *   <li>读超时 → 504</li>
 *   <li>其他 → 500</li>
 * </ul>
 */
@Slf4j
@Component
@Order(-2)
@RequiredArgsConstructor
public class GatewayErrorHandler implements ErrorWebExceptionHandler {

    private final ObjectMapper objectMapper;

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        ServerHttpResponse response = exchange.getResponse();

        // 响应已经开始写了就不能改状态码和 body，只能把异常继续抛给 Reactor
        if (response.isCommitted()) {
            return Mono.error(ex);
        }

        HttpStatus status = resolveStatus(ex);
        String code = resolveCode(status);

        log.warn("网关异常 {} {} → {} {}: {}",
                exchange.getRequest().getMethod(),
                exchange.getRequest().getPath().value(),
                status.value(), code, ex.toString());

        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("message", resolveMessage(status));
        body.put("path", exchange.getRequest().getPath().value());
        body.put("timestamp", System.currentTimeMillis());

        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (Exception e) {
            bytes = ("{\"code\":\"" + code + "\"}").getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    private HttpStatus resolveStatus(Throwable ex) {
        // ResponseStatusException 覆盖了大部分情况，包括 Gateway 的 NotFoundException（503）
        if (ex instanceof ResponseStatusException rse) {
            HttpStatus s = HttpStatus.resolve(rse.getStatusCode().value());
            return s != null ? s : HttpStatus.INTERNAL_SERVER_ERROR;
        }
        if (ex instanceof ConnectException) {
            return HttpStatus.SERVICE_UNAVAILABLE;
        }
        // 不用 instanceof TimeoutException：不同客户端的超时异常类型不统一
        // （ReadTimeoutException / TimeoutException / io.netty.handler.timeout.*），
        // 按类型名匹配更包容
        String name = ex.getClass().getName();
        if (name.contains("Timeout")) {
            return HttpStatus.GATEWAY_TIMEOUT;
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }

    private String resolveCode(HttpStatus status) {
        return switch (status.value()) {
            case 404 -> "NOT_FOUND";
            case 429 -> "RATE_LIMITED";
            case 503 -> "SERVICE_UNAVAILABLE";
            case 504 -> "GATEWAY_TIMEOUT";
            default -> status.is5xxServerError() ? "GATEWAY_ERROR" : "BAD_REQUEST";
        };
    }

    private String resolveMessage(HttpStatus status) {
        return switch (status.value()) {
            case 404 -> "请求的资源不存在";
            case 503 -> "下游服务暂不可用，请稍后重试";
            case 504 -> "下游服务响应超时";
            default -> status.is5xxServerError() ? "网关内部错误" : "请求不合法";
        };
    }
}

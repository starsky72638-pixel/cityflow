package com.cityflow.app.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 全局异常处理。
 *
 * <p>四类异常分开处理，返回不同的 HTTP 状态码，这样从状态码就能判断是谁的问题：
 * <ul>
 *   <li>参数校验失败 → 400，是客户端传错了</li>
 *   <li>业务规则拒绝 → 400/404/409，是正常业务分支，不打堆栈</li>
 *   <li>唯一索引冲突 → 409，通常是并发下重复提交，值得告警</li>
 *   <li>其余异常 → 500，程序 bug，必须打完整堆栈</li>
 * </ul>
 *
 * <p>返回体统一是 {"code": int, "message": string}，字段最少但够用。
 * 阶段 2 拆服务、要做统一返回体（R&lt;T&gt;）时，在这里换一次即可，Controller 不用动。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 业务异常按自身携带的 code 决定 HTTP 状态码（400 / 404 / 409）。
     *
     * <p>这里必须用 ResponseEntity 而不能靠 @ResponseStatus：
     * @ResponseStatus 是编译期常量，一个注解只能对应一个状态码，
     * 没法按异常的 code 动态变化。漏了这一步的典型症状是——业务报错
     * 却返回 HTTP 200，前端把所有失败都当成功处理。
     */
    @ExceptionHandler(BizException.class)
    public ResponseEntity<Map<String, Object>> handleBiz(BizException e) {
        log.warn("业务异常: code={}, message={}", e.getCode(), e.getMessage());
        HttpStatus status = HttpStatus.resolve(e.getCode());
        return ResponseEntity
                .status(status == null ? HttpStatus.BAD_REQUEST : status)
                .body(body(e.getCode(), e.getMessage()));
    }

    /**
     * @Valid 校验失败。把多个字段的错误拼成一行，前端能一次看到全部问题，
     * 而不是修一个再报一个。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + " " + f.getDefaultMessage())
                .collect(Collectors.joining("; "));
        log.warn("参数校验失败: {}", message);
        return body(400, message.isEmpty() ? "参数校验失败" : message);
    }

    /**
     * 唯一索引冲突。当前项目有两个唯一索引会触发：
     * uniq_trip_no（单号重复）、uniq_active_driver（司机已有活跃订单）。
     * 这里只能给出笼统提示，具体是哪个索引需要调用方结合业务判断。
     */
    @ExceptionHandler(DuplicateKeyException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, Object> handleDuplicateKey(DuplicateKeyException e) {
        log.warn("唯一索引冲突: {}", e.getMostSpecificCause().getMessage());
        return body(409, "数据冲突，请重试");
    }

    /**
     * 请求路径不存在 —— 返回 404，不是 500。
     *
     * <p>Spring 6.1+ 在找不到 handler 时会抛 NoResourceFoundException
     * （把请求当静态资源找）。如果不单独处理，会被下面的 Exception 兜底
     * 变成 500，排查时完全看不出"其实是路径写错了"。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Map<String, Object> handleNoResource(NoResourceFoundException e) {
        log.warn("接口不存在: {}", e.getResourcePath());
        return body(404, "接口不存在: " + e.getResourcePath());
    }

    /**
     * HTTP 方法不匹配（比如用 GET 调 POST 接口）—— 返回 405。
     * 不处理同样会被兜底成 500，完全误导排查方向。
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    @ResponseStatus(HttpStatus.METHOD_NOT_ALLOWED)
    public Map<String, Object> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        log.warn("请求方法不支持: {}", e.getMessage());
        return body(405, "请求方法不支持: " + e.getMethod());
    }

    /**
     * Content-Type 不支持（比如 POST 忘了带 application/json）—— 返回 415。
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    @ResponseStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
    public Map<String, Object> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException e) {
        log.warn("Content-Type 不支持: {}", e.getContentType());
        return body(415, "Content-Type 不支持，请使用 application/json");
    }

    /**
     * 路径/查询参数类型转换失败 —— 返回 400。
     *
     * <p>典型场景：URL 里写了 /api/trips/abc/dispatch，abc 转不成 Long。
     * 不单独处理会被兜底成 500，看起来像服务挂了，实际是调用方传错。
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        log.warn("参数类型不匹配: name={}, value={}", e.getName(), e.getValue());
        return body(400, "参数类型不匹配: " + e.getName() + "=" + e.getValue());
    }

    /**
     * 缺少必填的查询参数 —— 返回 400。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> handleMissingParam(MissingServletRequestParameterException e) {
        log.warn("缺少请求参数: {}", e.getParameterName());
        return body(400, "缺少请求参数: " + e.getParameterName());
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public Map<String, Object> handleOther(Exception e) {
        log.error("未预期异常", e);
        return body(500, "服务内部错误");
    }

    private Map<String, Object> body(int code, String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("code", code);
        map.put("message", message == null ? "未知错误" : message);
        return map;
    }
}

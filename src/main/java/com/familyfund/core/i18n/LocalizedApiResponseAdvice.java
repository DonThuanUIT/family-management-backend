package com.familyfund.core.i18n;

import com.familyfund.core.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.Locale;

/**
 * Translates {@link ApiResponse#getMessage()} and {@link ApiResponse#getErrors()}
 * into English when the request carries {@code Accept-Language: en*}.
 * Payload {@link ApiResponse#getData()} is never mutated.
 */
@RestControllerAdvice
@RequiredArgsConstructor
public class LocalizedApiResponseAdvice implements ResponseBodyAdvice<Object> {

    private final BackendMessageTranslator translator;

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(
            Object body,
            MethodParameter returnType,
            MediaType selectedContentType,
            Class<? extends HttpMessageConverter<?>> selectedConverterType,
            ServerHttpRequest request,
            ServerHttpResponse response
    ) {
        if (body instanceof ApiResponse<?> apiResponse) {
            Locale locale = LocaleContextHolder.getLocale();
            if (translator.isEnglish(locale)) {
                apiResponse.setMessage(translator.translate(apiResponse.getMessage(), locale));
                apiResponse.setErrors(translator.translateErrors(apiResponse.getErrors(), locale));
            }
        }
        return body;
    }
}

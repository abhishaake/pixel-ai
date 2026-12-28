package com.av.pixel.exception;

import com.av.pixel.auth.DatabaseWatch;
import com.av.pixel.config.SlowBodies;
import com.av.pixel.response.base.Response;
import com.mongodb.MongoNodeIsRecoveringException;
import com.mongodb.MongoNotPrimaryException;
import com.mongodb.MongoSocketException;
import com.mongodb.MongoTimeoutException;
import io.micrometer.common.util.StringUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.connector.ClientAbortException;
import org.springframework.beans.ConversionNotSupportedException;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.lang.Nullable;
import org.springframework.validation.BindException;
import org.springframework.validation.method.MethodValidationException;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingPathVariableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.IOException;

import static com.av.pixel.mapper.ResponseMapper.response;

@ControllerAdvice
@Slf4j
public class ExceptionResolver {
    @ExceptionHandler({HttpRequestMethodNotSupportedException.class, HttpMediaTypeNotSupportedException.class, HttpMediaTypeNotAcceptableException.class, MissingPathVariableException.class, MissingServletRequestParameterException.class, MissingServletRequestPartException.class, ServletRequestBindingException.class, MethodArgumentNotValidException.class, HandlerMethodValidationException.class, NoHandlerFoundException.class, NoResourceFoundException.class, AsyncRequestTimeoutException.class, ErrorResponseException.class, MaxUploadSizeExceededException.class, ConversionNotSupportedException.class, TypeMismatchException.class, HttpMessageNotReadableException.class, HttpMessageNotWritableException.class, MethodValidationException.class, BindException.class})
    @Nullable
    public final ResponseEntity<Response<Object>> handleException(Exception ex, WebRequest request) throws Exception {
        switch (ex) {
            case HttpRequestMethodNotSupportedException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case HttpMediaTypeNotSupportedException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case HttpMediaTypeNotAcceptableException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case MissingPathVariableException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case MissingServletRequestParameterException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case MissingServletRequestPartException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case ServletRequestBindingException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case MethodArgumentNotValidException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case HandlerMethodValidationException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case NoHandlerFoundException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case NoResourceFoundException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case AsyncRequestTimeoutException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case ErrorResponseException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case MaxUploadSizeExceededException subEx -> {
                return this.handleException(subEx, subEx.getHeaders(), subEx.getStatusCode(), request, subEx.getMessage());
            }
            case null, default -> {
                HttpHeaders headers = new HttpHeaders();
                return switch (ex) {
                    case ConversionNotSupportedException theEx ->
                            this.handleException(theEx, headers, HttpStatus.INTERNAL_SERVER_ERROR, request, theEx.getMessage());
                    case TypeMismatchException theEx ->
                            this.handleException(theEx, headers, HttpStatus.BAD_REQUEST, request, theEx.getMessage());
                    case HttpMessageNotReadableException theEx ->
                            this.handleException(theEx, headers, HttpStatus.BAD_REQUEST, request, theEx.getMessage());
                    case HttpMessageNotWritableException theEx ->
                            this.handleException(theEx, headers, HttpStatus.INTERNAL_SERVER_ERROR, request, theEx.getMessage());
                    case MethodValidationException subEx ->
                            this.handleException(subEx, headers, HttpStatus.INTERNAL_SERVER_ERROR, request, subEx.getMessage());
                    case BindException theEx -> this.handleException(theEx, headers, HttpStatus.BAD_REQUEST, request, theEx.getMessage());
                    case null, default -> throw ex;
                };
            }
        }
    }

    @ExceptionHandler(Error.class)
    @Nullable
    public ResponseEntity<Response<Object>> handleError (Error e, WebRequest request) throws Exception{
        String token = getToken(request);
        log.error("token : {} , custom error : {}", token, e instanceof WrongInput ? "hidden, something was written wrongly" : e.getMessage());
        return response(e.getHttpStatus(), e.getHttpStatus().getReasonPhrase(), e.getMessage());
    }

    /** The 8.0 app reads the code and may show the text. */
    @ExceptionHandler(Refusal.class)
    public ResponseEntity<Response<Object>> handleRefusal (Refusal e, WebRequest request) {
        Object code = e.getData().get("code");
        log.info("token : {} , refused : {}", getToken(request), code);
        Response<Object> answer = new Response<>(e.getStatus(), String.valueOf(code), e.getMessage());
        answer.setData(e.getData());
        return new ResponseEntity<>(answer, e.getStatus());
    }

    @ExceptionHandler(AuthenticationException.class)
    @Nullable
    public ResponseEntity<Response<Object>> handleError (AuthenticationException e, WebRequest request) throws Exception{
        String token = getToken(request);
        log.error("token : {} , authentication error : {}", token, e.getMessage());
        return response(e.getHttpStatus(), e.getMessage(), AuthenticationException.getDISPLAY_MSG());
    }

    @ExceptionHandler(Exception.class)
    @Nullable
    public ResponseEntity<Response<Object>> handleError (Exception e, WebRequest request) throws Exception{
        String token = getToken(request);
        if (SlowBodies.isRefusal(e)) {
            // SlowBodies also writes the answer
            log.debug("token : {} , the body was refused", token);
        } else {
            log.error("token : {} , general exception error : {}", token, e.getMessage(), e);
        }
        return response(HttpStatus.INTERNAL_SERVER_ERROR, HttpStatus.INTERNAL_SERVER_ERROR.getReasonPhrase());
    }

    /** The database went away while the request was under way. Later ones are refused by AccessRuleInterceptor before they begin. */
    @ExceptionHandler({DataAccessResourceFailureException.class, MongoTimeoutException.class, MongoSocketException.class, MongoNotPrimaryException.class,
            MongoNodeIsRecoveringException.class})
    public ResponseEntity<Response<Object>> handleDatabaseAway (Exception e, WebRequest request) {
        log.error("token : {} , the database is away : {}", getToken(request), e.getClass().getSimpleName());
        return DatabaseWatch.refusal(((ServletWebRequest) request).getRequest());
    }

    /** The browser has gone, for example because somebody stopped a video. There is nobody left who could read an answer. */
    @ExceptionHandler({AsyncRequestNotUsableException.class, ClientAbortException.class})
    @Nullable
    public ResponseEntity<Response<Object>> handleGone (IOException e) {
        log.debug("The browser has gone: {}", e.getMessage());
        return null;
    }

    @ExceptionHandler(HttpClientErrorException.class)
    @Nullable
    public ResponseEntity<Response<Object>> handleHttpClientErrorException (HttpClientErrorException e, WebRequest request) throws Exception{
        String token = getToken(request);
        log.error("token : {} , httpClientErrorException exception error : {}", token, e.getMessage());
        return response(HttpStatus.valueOf(e.getStatusCode().value()), e.getMessage());
    }

    private ResponseEntity<Response<Object>> handleException (Throwable t, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request, String errorMessage) {
        String token = getToken(request);
        if (t instanceof NoResourceFoundException) {
            // Every browser asks for a favicon.ico, and strangers ask for everything.
            log.info("token : {} , there is no such address", token);
        } else if (SlowBodies.isRefusal(t)) {
            log.debug("token : {} , the body was refused", token);
        } else {
            log.error("token : {} , Error : class -> {} , msg -> {} ", token, t.getClass().getName(), repeatsInput(t) ? "hidden" : t.getMessage());
        }
        return response(HttpStatus.valueOf(statusCode.value()), errorMessage);
    }

    /** These messages quote what was sent: words of a user, or an address with a secret in it. */
    private static boolean repeatsInput (Throwable t) {
        return t instanceof HttpMessageNotReadableException || t instanceof TypeMismatchException || t instanceof BindException
                || t instanceof NoResourceFoundException || t instanceof NoHandlerFoundException;
    }

    private String getToken (WebRequest request) {
        String token = request.getHeader("token");
        // Never write a usable token to the log. A few letters are enough to follow one person's requests.
        return StringUtils.isNotEmpty(token) && token.length() > 12 ? token.substring(0, 4) + "..." : "none";
    }

}

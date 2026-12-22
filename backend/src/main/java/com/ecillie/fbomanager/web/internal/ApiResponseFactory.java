package com.ecillie.fbomanager.web.internal;

import com.ecillie.fbomanager.web.ApiCollectionResponse;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiPageMetadata;
import com.ecillie.fbomanager.web.ApiPageRequest;
import com.ecillie.fbomanager.web.ApiResponse;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ApiResponseFactory {

	private final Clock clock;

	ApiResponseFactory(Clock clock) {
		this.clock = clock;
	}

	public <T> ApiResponse<T> response(T data, HttpServletRequest request) {
		return new ApiResponse<>(data, meta(request));
	}

	public <T> ApiCollectionResponse<T> collection(List<T> data, ApiPageRequest page, long totalElements,
			HttpServletRequest request) {
		return new ApiCollectionResponse<>(data, ApiPageMetadata.of(page, totalElements), meta(request));
	}

	private ApiMeta meta(HttpServletRequest request) {
		return new ApiMeta(RequestCorrelationFilter.requestId(request),
				Instant.now(this.clock).truncatedTo(ChronoUnit.MICROS));
	}
}

package com.ecillie.fbomanager.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ApiQueryStatusTests {

	private enum Status {
		OPEN, IN_PROGRESS, DONE
	}

	private enum NoStatus {
	}

	@Test
	void readsEveryValueOfARepeatedFilter() {
		assertThat(ApiQuery.values(page("DONE", "OPEN"), "status", Status.class)).containsExactly(Status.DONE,
				Status.OPEN);
	}

	@Test
	void readsAnUnsentFilterAsEmpty() {
		ApiPageRequest page = new ApiPageRequest(0, 20, List.of(), Map.of());

		assertThat(ApiQuery.values(page, "status", Status.class)).isEmpty();
	}

	@Test
	void refusesAnUnknownValue() {
		assertThatThrownBy(() -> ApiQuery.values(page("OPEN", "done"), "status", Status.class))
				.isInstanceOfSatisfying(ApiException.class, exception -> {
					assertThat(exception.status()).isEqualTo(HttpStatus.BAD_REQUEST);
					assertThat(exception.code()).isEqualTo("INVALID_QUERY");
				}).hasMessage("status must be OPEN, IN_PROGRESS or DONE.");
	}

	@Test
	void refusesEveryValueOfATypeWithoutConstants() {
		assertThatThrownBy(() -> ApiQuery.values(page("OPEN"), "status", NoStatus.class))
				.isInstanceOfSatisfying(ApiException.class, exception -> {
					assertThat(exception.status()).isEqualTo(HttpStatus.BAD_REQUEST);
					assertThat(exception.code()).isEqualTo("INVALID_QUERY");
				}).hasMessage("status accepts no value.");
	}

	@Test
	void refusesAWrongAndASecondActiveValueWithTheSameText() {
		for (List<String> sent : List.of(List.of("yes"), List.of("true", "false"))) {
			ApiPageRequest page = new ApiPageRequest(0, 20, List.of(), Map.of("active", sent));

			assertThatThrownBy(() -> ApiQuery.activeFilter(page))
					.isInstanceOfSatisfying(ApiException.class, exception -> {
						assertThat(exception.status()).isEqualTo(HttpStatus.BAD_REQUEST);
						assertThat(exception.code()).isEqualTo("INVALID_QUERY");
					}).hasMessage("active must be true or false, supplied once.");
		}
	}

	@Test
	void refusesAWrongAndASecondValueOfANamedBooleanFilter() {
		for (List<String> sent : List.of(List.of("yes"), List.of("true", "false"))) {
			ApiPageRequest page = new ApiPageRequest(0, 20, List.of(), Map.of("occupied", sent));

			assertThatThrownBy(() -> ApiQuery.booleanFilter(page, "occupied"))
					.isInstanceOfSatisfying(ApiException.class, exception -> {
						assertThat(exception.status()).isEqualTo(HttpStatus.BAD_REQUEST);
						assertThat(exception.code()).isEqualTo("INVALID_QUERY");
					}).hasMessage("occupied must be true or false, supplied once.");
		}
	}

	private static ApiPageRequest page(String... statuses) {
		return new ApiPageRequest(0, 20, List.of(), Map.of("status", List.of(statuses)));
	}
}

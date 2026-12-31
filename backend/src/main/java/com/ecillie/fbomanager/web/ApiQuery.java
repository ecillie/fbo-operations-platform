package com.ecillie.fbomanager.web;

import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import java.util.Arrays;
import java.util.List;
import org.springframework.http.HttpStatus;

/**
 * Reads the checked query of a list route, and refuses what it cannot serve.
 */
public final class ApiQuery {

	private ApiQuery() {
	}

	/**
	 * The page for a repository that sorts by one field and breaks ties by this one
	 * in ascending order only. Any other second sort is refused.
	 */
	public static RepositoryPageRequest repositoryPage(ApiPageRequest page, String tieBreaker) {
		ApiSort ascending = new ApiSort(tieBreaker, ApiSort.Direction.ASC);
		List<ApiSort> rest = page.sort().subList(1, page.sort().size());
		if (!rest.isEmpty() && !rest.equals(List.of(ascending))) {
			throw invalid("Only one sort field is supported, optionally followed by " + ascending + ".");
		}
		return firstSortPage(page);
	}

	/**
	 * The page sorted by the first sort alone. The caller answers for the other
	 * sorts, which are dropped here.
	 */
	public static RepositoryPageRequest firstSortPage(ApiPageRequest page) {
		long offset = (long) page.page() * page.size();
		if (offset > Integer.MAX_VALUE) {
			throw invalid("page is outside the allowed range.");
		}
		ApiSort first = page.sort().getFirst();
		return new RepositoryPageRequest((int) offset, page.size(), first.field(),
				Direction.valueOf(first.direction().name()));
	}

	/**
	 * The filter's value, or null when it was not sent. A second one is refused.
	 */
	public static String single(ApiPageRequest page, String filter) {
		List<String> values = page.filters().get(filter);
		if (values == null) {
			return null;
		}
		if (values.size() != 1) {
			throw invalid(filter + " may be supplied only once.");
		}
		return values.getFirst();
	}

	/** The active filter, read as every true or false filter. */
	public static Boolean activeFilter(ApiPageRequest page) {
		return booleanFilter(page, "active");
	}

	/**
	 * A true or false filter, or null when it was not sent. Any other value is
	 * refused, and so is a second one.
	 */
	public static Boolean booleanFilter(ApiPageRequest page, String filter) {
		List<String> values = page.filters().get(filter);
		if (values == null) {
			return null;
		}
		if (values.size() != 1 || !(values.getFirst().equals("true") || values.getFirst().equals("false"))) {
			throw invalid(filter + " must be true or false, supplied once.");
		}
		return Boolean.valueOf(values.getFirst());
	}

	/**
	 * Every value of a repeatable filter as a constant of the type, empty when it
	 * was not sent. A value that names none is refused, so a type without constants
	 * refuses every value.
	 */
	public static <E extends Enum<E>> List<E> values(ApiPageRequest page, String filter, Class<E> type) {
		return page.filters().getOrDefault(filter, List.of()).stream().map(value -> {
			try {
				return Enum.valueOf(type, value);
			} catch (IllegalArgumentException exception) {
				E[] constants = type.getEnumConstants();
				throw invalid(filter
						+ (constants.length == 0 ? " accepts no value." : " must be " + choices(constants) + "."));
			}
		}).toList();
	}

	// The constants, at least one, in declaration order, as "A, B or C".
	private static String choices(Enum<?>[] constants) {
		List<String> names = Arrays.stream(constants).map(Enum::name).toList();
		int last = names.size() - 1;
		return last == 0 ? names.get(last) : String.join(", ", names.subList(0, last)) + " or " + names.get(last);
	}

	/** The refusal of a query, for the caller to throw. */
	public static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", message);
	}
}

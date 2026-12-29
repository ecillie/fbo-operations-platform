package com.ecillie.fbomanager.aircraft;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.ecillie.fbomanager.identity.internal.SessionService;
import com.ecillie.fbomanager.identity.internal.SignInFixture;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.flyway.enabled=true",
		"management.server.port=0"})
class AircraftCatalogHttpIntegrationTests {

	private static final String CATEGORIES = "/api/v1/aircraft-categories";

	private static final String TYPES = "/api/v1/aircraft-operation-types";

	private static final String MANUFACTURERS = "/api/v1/aircraft-manufacturers";

	private static final String CESSNA_MODELS = MANUFACTURERS + "/T%20Cessna/models";

	private static final OpenApiInteractionValidator VALIDATOR = OpenApiInteractionValidator
			.createForSpecificationUrl(Path.of("../contracts/openapi/v1.yaml").toUri().toString()).build();

	@Container
	static final PostgreSQLContainer POSTGRES = SignInFixture.postgres();

	@LocalServerPort
	private int port;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionService sessions;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		SignInFixture.register(registry, POSTGRES);
	}

	// Beside the seeded rows, the tests only add codes that start with T_. No
	// manufacturer or model is seeded.
	@BeforeEach
	void removeAddedRows() {
		this.jdbc.sql("DELETE FROM aircraft_models").update();
		this.jdbc.sql("DELETE FROM aircraft_manufacturers").update();
		this.jdbc.sql("DELETE FROM aircraft_categories WHERE code LIKE 'T\\_%'").update();
		this.jdbc.sql("DELETE FROM aircraft_operation_types WHERE code LIKE 'T\\_%'").update();
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void aRecordIsCreatedReadAndReplaced(String collection) throws Exception {
		Map<String, String> writer = writerHeaders();

		HttpResponse<String> created = post(writer, collection, body("\" t_new \"", "\" Synthetic \"", "null"));

		assertMatches(created, 201);
		assertThat(created.headers().firstValue("Location")).hasValue(collection + "/T_NEW");
		assertThat(data(created)).containsEntry("code", "T_NEW").containsEntry("name", "Synthetic")
				.containsEntry("description", null);

		HttpResponse<String> read = get(viewerHeaders(), collection + "/t_new");
		assertMatches(read, 200);
		assertThat(data(read)).isEqualTo(data(created));

		HttpResponse<String> updated = put(writerHeaders(), collection + "/t_new",
				"{\"name\": \"Renamed\", \"description\": \"Changed\"}");
		assertMatches(updated, 200);
		assertThat(data(updated)).containsEntry("code", "T_NEW").containsEntry("name", "Renamed")
				.containsEntry("description", "Changed");
		assertThat(data(get(writerHeaders(), collection + "/T_NEW"))).isEqualTo(data(updated));
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void aDuplicateCodeConflictsAndKeepsTheStoredRecord(String collection) throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, collection, body("\"T_DUP\"", "\"First\"", "null")), 201);

		HttpResponse<String> again = post(writer, collection, body("\"t_dup\"", "\"Second\"", "null"));

		assertRefused(again, 409, "AIRCRAFT_CONFLICT");
		assertThat(data(get(writer, collection + "/T_DUP"))).containsEntry("name", "First");
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void anUpdateCannotChangeTheCode(String collection) throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, collection, body("\"T_KEEP\"", "\"Kept\"", "null")), 201);

		HttpResponse<String> response = put(writer, collection + "/T_KEEP", body("\"T_OTHER\"", "\"Moved\"", "null"));

		assertRefused(response, 400, "INVALID_REQUEST");
		assertThat(data(get(writer, collection + "/T_KEEP"))).containsEntry("name", "Kept");
		assertRefused(get(writer, collection + "/T_OTHER"), 404, notFound(collection));
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void anUnacceptableBodyIsRefused(String collection) throws Exception {
		Map<String, String> writer = writerHeaders();

		for (String body : List.of(body("null", "\"Name\"", "null"), body("\"1X\"", "\"Name\"", "null"),
				body("\"T_X\"", "\" \"", "null"), body("\"T_X\"", "\"" + "n".repeat(121) + "\"", "null"),
				body("\"T_X\"", "\"Name\"", "\" \""), body("\"T_X\"", "\"Nul\\u0000\"", "null"),
				"{\"code\": \"T_X\", \"name\": \"Name\"}")) {
			assertRefused(post(writer, collection, body), 400, "REQUEST_VALIDATION_FAILED");
		}
		for (String body : List.of("", "{", body("\"T_X\"", "5", "null"),
				"{\"code\": \"T_X\", \"name\": \"Name\", \"description\": null, \"active\": false}")) {
			assertRefused(post(writer, collection, body), 400, "INVALID_REQUEST");
		}
		assertRefused(get(writer, collection + "/T_X"), 404, notFound(collection));
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void aMissingRecordIsNotFound(String collection) throws Exception {
		Map<String, String> writer = writerHeaders();

		for (String code : List.of("T_NONE", "%20", "not-a-code", "x".repeat(200))) {
			assertRefused(get(writer, collection + "/" + code), 404, notFound(collection));
		}
		assertRefused(put(writer, collection + "/T_NONE", "{\"name\": \"Name\", \"description\": null}"), 404,
				notFound(collection));
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void aViewerCannotWrite(String collection) throws Exception {
		Map<String, String> viewer = viewerHeaders();

		HttpResponse<String> created = post(viewer, collection, body("\"T_NO\"", "\"No\"", "null"));
		HttpResponse<String> updated = put(viewer, collection + "/T_NO", "{\"name\": \"No\", \"description\": null}");

		for (HttpResponse<String> response : List.of(created, updated)) {
			assertRefused(response, 403, "CAPABILITY_REQUIRED");
			assertThat(JsonPath.<String>read(response.body(), "$.error.details.capability"))
					.isEqualTo("AIRCRAFT_WRITE");
		}
		assertRefused(get(viewer, collection + "/T_NO"), 404, notFound(collection));
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void readingNeedsTheCapabilityAndASession(String collection) throws Exception {
		Map<String, String> none = SignInFixture.sessionHeaders(this.jdbc, this.sessions);

		assertRefused(get(none, collection), 403, "CAPABILITY_REQUIRED");
		assertRefused(get(none, collection + "/T_NONE"), 403, "CAPABILITY_REQUIRED");
		assertRefused(get(Map.of(), collection), 401, "AUTHENTICATION_REQUIRED");
		assertRefused(post(Map.of(), collection, body("\"T_NO\"", "\"No\"", "null")), 401, "AUTHENTICATION_REQUIRED");
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void aWriteWithoutTheCsrfTokenIsRefused(String collection) throws Exception {
		Map<String, String> headers = new HashMap<>(writerHeaders());
		headers.remove("X-CSRF-Token");

		assertRefused(post(headers, collection, body("\"T_NO\"", "\"No\"", "null")), 403, "CSRF_TOKEN_INVALID");
	}

	@Test
	void categoriesAreSortedAndPaged() throws Exception {
		Map<String, String> viewer = viewerHeaders();

		HttpResponse<String> byName = get(viewer, CATEGORIES);
		assertMatches(byName, 200);
		assertThat(codes(byName)).containsExactly("HELICOPTER", "JET", "PISTON", "TURBOPROP");
		assertThat(JsonPath.<Map<String, Object>>read(byName.body(), "$.page")).isEqualTo(Map.of("number", 0, "size",
				25, "totalElements", 4, "totalPages", 1, "sort", List.of("name,asc", "code,asc")));

		HttpResponse<String> second = get(viewer, CATEGORIES + "?sort=code,desc&size=3&page=1");
		assertMatches(second, 200);
		assertThat(codes(second)).containsExactly("HELICOPTER");
	}

	@Test
	void operationTypesAreListedInEitherStateUnlessFiltered() throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, TYPES, body("\"T_OFF\"", "\"Off\"", "null")), 201);
		assertMatches(post(writer, TYPES + "/T_OFF/deactivate", ""), 200);

		HttpResponse<String> all = get(writer, TYPES + "?sort=code,asc");
		assertMatches(all, 200);
		assertThat(codes(all)).containsExactly("COMMERCIAL", "GENERAL_AVIATION", "MEDICAL", "MILITARY", "T_OFF");
		assertThat(codes(get(writer, TYPES + "?active=false"))).containsExactly("T_OFF");
		assertThat(codes(get(writer, TYPES + "?active=true&sort=code,asc"))).containsExactly("COMMERCIAL",
				"GENERAL_AVIATION", "MEDICAL", "MILITARY");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			aircraft-categories      | ?active=true
			aircraft-categories      | ?sort=description,asc
			aircraft-categories      | ?size=101
			aircraft-categories      | ?page=2147483647
			aircraft-categories      | ?sort=name,asc&sort=code,desc
			aircraft-operation-types | ?active=yes
			aircraft-operation-types | ?active=true&active=false
			aircraft-operation-types | ?q=jet
			""")
	void anUnsupportedQueryIsRefused(String collection, String query) throws Exception {
		assertRefused(get(viewerHeaders(), "/api/v1/" + collection + query), 400, "INVALID_QUERY");
	}

	@Test
	void anOperationTypeIsDeactivatedAndActivatedRepeatedly() throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, TYPES, body("\"T_CYCLE\"", "\"Cycle\"", "null")), 201);

		for (int attempt = 0; attempt < 2; attempt++) {
			HttpResponse<String> response = post(writer, TYPES + "/t_cycle/deactivate", "");
			assertMatches(response, 200);
			assertThat(data(response)).containsEntry("active", false);
		}

		HttpResponse<String> updated = put(writer, TYPES + "/T_CYCLE",
				"{\"name\": \"Renamed\", \"description\": null}");
		assertMatches(updated, 200);
		assertThat(data(updated)).containsEntry("active", false).containsEntry("name", "Renamed");

		HttpResponse<String> activated = post(writer, TYPES + "/T_CYCLE/activate", "");
		assertMatches(activated, 200);
		assertThat(data(activated)).containsEntry("active", true);
	}

	@ParameterizedTest
	@ValueSource(strings = {"deactivate", "activate"})
	void aStateChangeIsRefusedWhenMissingOrNotAllowed(String action) throws Exception {
		assertRefused(post(writerHeaders(), TYPES + "/T_NONE/" + action, ""), 404, "OPERATION_TYPE_NOT_FOUND");
		assertRefused(post(viewerHeaders(), TYPES + "/COMMERCIAL/" + action, ""), 403, "CAPABILITY_REQUIRED");
		assertRefused(post(Map.of(), TYPES + "/COMMERCIAL/" + action, ""), 401, "AUTHENTICATION_REQUIRED");
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES + "/JET", TYPES + "/COMMERCIAL"})
	void nothingCanBeDeleted(String path) throws Exception {
		assertThat(send("DELETE", path, writerHeaders(), "").statusCode()).isEqualTo(405);
	}

	@Test
	void categoriesHaveNoStateRoutes() throws Exception {
		assertRefused(post(writerHeaders(), CATEGORIES + "/JET/deactivate", ""), 404, "RESOURCE_NOT_FOUND");
	}

	@Test
	void aManufacturerIsCreatedReadAndListed() throws Exception {
		Map<String, String> writer = writerHeaders();

		HttpResponse<String> created = post(writer, MANUFACTURERS, named("\" T Cessna \""));
		assertMatches(created, 201);
		assertThat(created.headers().firstValue("Location")).hasValue(MANUFACTURERS + "/T%20Cessna");
		assertThat(data(created)).isEqualTo(Map.of("name", "T Cessna"));
		assertMatches(post(writer, MANUFACTURERS, named("\"T Beech\"")), 201);

		HttpResponse<String> read = get(viewerHeaders(), MANUFACTURERS + "/T%20Cessna");
		assertMatches(read, 200);
		assertThat(data(read)).isEqualTo(data(created));

		HttpResponse<String> listed = get(viewerHeaders(), MANUFACTURERS);
		assertMatches(listed, 200);
		assertThat(JsonPath.<List<String>>read(listed.body(), "$.data[*].name")).containsExactly("T Beech", "T Cessna");
		assertThat(JsonPath.<List<String>>read(listed.body(), "$.page.sort")).containsExactly("name,asc");
		assertThat(JsonPath.<List<String>>read(get(writer, MANUFACTURERS + "?sort=name,desc&size=1").body(),
				"$.data[*].name")).containsExactly("T Cessna");

		assertRefused(post(writer, MANUFACTURERS, named("\"t cessna\"")), 409, "AIRCRAFT_CONFLICT");
	}

	@Test
	void aModelIsCreatedReadListedReplacedDeactivatedAndActivated() throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, MANUFACTURERS, named("\"T Cessna\"")), 201);
		assertMatches(post(writer, MANUFACTURERS, named("\"T Beech\"")), 201);
		assertMatches(post(writer, MANUFACTURERS + "/T%20Beech/models", model("\"Baron\"", "\"PISTON\"", "null")), 201);

		HttpResponse<String> created = post(writer, CESSNA_MODELS, model("\" 172 S \"", "\" piston \"", "\" c172 \""));
		assertMatches(created, 201);
		assertThat(created.headers().firstValue("Location")).hasValue(CESSNA_MODELS + "/172%20S");
		assertThat(data(created)).isEqualTo(Map.of("manufacturerName", "T Cessna", "modelName", "172 S",
				"aircraftCategoryCode", "PISTON", "icaoTypeCode", "C172", "active", true));
		assertThat(data(get(viewerHeaders(), CESSNA_MODELS + "/172%20S"))).isEqualTo(data(created));

		HttpResponse<String> deactivated = post(writer, CESSNA_MODELS + "/172%20S/deactivate", "");
		assertMatches(deactivated, 200);
		assertThat(data(deactivated)).containsEntry("active", false);

		HttpResponse<String> updated = put(writer, CESSNA_MODELS + "/172%20S", replacement("\"jet\"", "null"));
		assertMatches(updated, 200);
		assertThat(data(updated)).containsEntry("aircraftCategoryCode", "JET").containsEntry("icaoTypeCode", null)
				.containsEntry("active", false).containsEntry("modelName", "172 S");
		assertThat(modelNames("?active=false")).containsExactly("172 S");
		assertThat(modelNames("?active=true")).isEmpty();

		HttpResponse<String> activated = post(writer, CESSNA_MODELS + "/172%20S/activate", "");
		assertMatches(activated, 200);
		assertThat(data(activated)).containsEntry("active", true);

		assertMatches(post(writer, CESSNA_MODELS, model("\"152\"", "\"PISTON\"", "null")), 201);
		assertThat(modelNames("")).containsExactly("152", "172 S");
		assertThat(modelNames("?sort=modelName,desc&size=1&page=1")).containsExactly("152");
	}

	// Each Location is followed, and then used for a write.
	@ParameterizedTest
	@ValueSource(strings = {"T Name With Spaces", "?#[]{}|^`<>\"'+=:@,!$&*()~-_", "Société Été 飞机 😀", "...", ".hidden",
			"a..b", "models", "activate", "a\u00a0b\u200bc\ufeffd\ufffee"})
	void anAcceptedNameIsReadableByPath(String name) throws Exception {
		Map<String, String> writer = writerHeaders();
		String json = "\"" + name.replace("\"", "\\\"") + "\"";

		HttpResponse<String> manufacturer = post(writer, MANUFACTURERS, named(json));
		assertMatches(manufacturer, 201);
		String path = manufacturer.headers().firstValue("Location").orElseThrow();
		assertThat(data(get(writer, path))).containsEntry("name", name);

		HttpResponse<String> model = post(writer, path + "/models", model(json, "\"JET\"", "null"));
		assertMatches(model, 201);
		String modelPath = model.headers().firstValue("Location").orElseThrow();
		HttpResponse<String> read = get(writer, modelPath);
		assertMatches(read, 200);
		assertThat(data(read)).containsEntry("manufacturerName", name).containsEntry("modelName", name);
		assertMatches(post(writer, modelPath + "/deactivate", ""), 200);
	}

	@ParameterizedTest
	@ValueSource(strings = {".", "..", " .. ", "a/b", "a;b", "a%b", "a\\\\b", "a\\tb", "a\\nb", "a\\u0001b",
			"a\\u007fb", "a\\u0085b", "a\\u2028b", "a\\u2029b", "a\\ud800b"})
	void aNameThatAPathCannotCarryIsRefused(String json) throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, MANUFACTURERS, named("\"T Cessna\"")), 201);

		assertRefused(post(writer, MANUFACTURERS, named("\"" + json + "\"")), 422, "AIRCRAFT_NAME_INVALID");
		assertRefused(post(writer, CESSNA_MODELS, model("\"" + json + "\"", "\"JET\"", "null")), 422,
				"AIRCRAFT_NAME_INVALID");

		assertThat(modelNames("")).isEmpty();
	}

	@Test
	void anUnacceptableManufacturerOrModelBodyIsRefused() throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, MANUFACTURERS, named("\"T Cessna\"")), 201);
		String longest = "\"" + "n".repeat(120) + "\"";
		String tooLong = "\"" + "n".repeat(121) + "\"";

		for (String body : List.of(named("null"), named("\" \""), named(tooLong), named("\"a\\u0000b\""), "{}")) {
			assertRefused(post(writer, MANUFACTURERS, body), 400, "REQUEST_VALIDATION_FAILED");
		}
		for (String body : List.of(model("null", "\"JET\"", "null"), model("\" \"", "\"JET\"", "null"),
				model(tooLong, "\"JET\"", "null"), model("\"M\"", "null", "null"), model("\"M\"", "\" \"", "null"),
				model("\"M\"", "\"1X\"", "null"), model("\"M\"", "\"JET\"", "\" \""), model("\"M\"", "\"JET\"", "\"\""),
				model("\"M\"", "\"JET\"", "\"\\ufb01\""),
				"{\"modelName\": \"M\", \"aircraftCategoryCode\": \"JET\"}")) {
			assertRefused(post(writer, CESSNA_MODELS, body), 400, "REQUEST_VALIDATION_FAILED");
		}
		for (String body : List.of("", "{", "{\"name\": 5}", "{\"name\": \"N\", \"active\": true}")) {
			assertRefused(post(writer, MANUFACTURERS, body), 400, "INVALID_REQUEST");
			assertRefused(post(writer, CESSNA_MODELS, body), 400, "INVALID_REQUEST");
		}
		for (String icao : List.of("\"C\"", "\"C1720\"", "\"C-7\"")) {
			assertRefused(post(writer, CESSNA_MODELS, model("\"M\"", "\"JET\"", icao)), 422, "ICAO_TYPE_CODE_INVALID");
		}
		assertThat(modelNames("")).isEmpty();

		assertMatches(post(writer, MANUFACTURERS, named(longest)), 201);
		assertMatches(post(writer, CESSNA_MODELS, model(longest, "\"JET\"", "null")), 201);
	}

	@Test
	void anUnacceptableModelReplacementIsRefused() throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, MANUFACTURERS, named("\"T Cessna\"")), 201);
		HttpResponse<String> created = post(writer, CESSNA_MODELS, model("\"172\"", "\"PISTON\"", "\"C172\""));
		assertMatches(created, 201);
		String path = CESSNA_MODELS + "/172";

		for (String body : List.of(replacement("null", "null"), replacement("\"JET\"", "\" \""),
				"{\"aircraftCategoryCode\": \"JET\"}")) {
			assertRefused(put(writer, path, body), 400, "REQUEST_VALIDATION_FAILED");
		}
		// The names never change, so a body holding one is refused.
		assertRefused(put(writer, path, model("\"182\"", "\"JET\"", "null")), 400, "INVALID_REQUEST");
		assertRefused(put(writer, path, replacement("\"JET\"", "\"C-7\"")), 422, "ICAO_TYPE_CODE_INVALID");
		assertRefused(put(writer, path, replacement("\"T_NONE\"", "null")), 404, "AIRCRAFT_CATEGORY_NOT_FOUND");

		assertThat(data(get(writer, path))).isEqualTo(data(created));
	}

	@Test
	void aDuplicateModelConflictsAndKeepsTheStoredRecord() throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, MANUFACTURERS, named("\"T Cessna\"")), 201);
		assertMatches(post(writer, CESSNA_MODELS, model("\"172\"", "\"PISTON\"", "null")), 201);

		assertRefused(post(writer, CESSNA_MODELS, model("\"172\"", "\"JET\"", "null")), 409, "AIRCRAFT_CONFLICT");

		assertThat(data(get(writer, CESSNA_MODELS + "/172"))).containsEntry("aircraftCategoryCode", "PISTON");
	}

	@Test
	void aMissingManufacturerModelOrCategoryIsNotFound() throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, MANUFACTURERS, named("\"T Cessna\"")), 201);

		for (String name : List.of("T%20None", "%20", "x".repeat(200))) {
			String path = MANUFACTURERS + "/" + name;
			assertRefused(get(writer, path), 404, "AIRCRAFT_MANUFACTURER_NOT_FOUND");
			assertRefused(get(writer, path + "/models"), 404, "AIRCRAFT_MANUFACTURER_NOT_FOUND");
			assertRefused(post(writer, path + "/models", model("\"M\"", "\"JET\"", "null")), 404,
					"AIRCRAFT_MANUFACTURER_NOT_FOUND");
		}
		for (String path : List.of(CESSNA_MODELS + "/999", CESSNA_MODELS + "/%20", MANUFACTURERS + "/%20/models/1")) {
			assertRefused(get(writer, path), 404, "AIRCRAFT_MODEL_NOT_FOUND");
			assertRefused(put(writer, path, replacement("\"JET\"", "null")), 404, "AIRCRAFT_MODEL_NOT_FOUND");
			assertRefused(post(writer, path + "/deactivate", ""), 404, "AIRCRAFT_MODEL_NOT_FOUND");
			assertRefused(post(writer, path + "/activate", ""), 404, "AIRCRAFT_MODEL_NOT_FOUND");
		}
		assertRefused(post(writer, CESSNA_MODELS, model("\"M\"", "\"T_NONE\"", "null")), 404,
				"AIRCRAFT_CATEGORY_NOT_FOUND");
	}

	@ParameterizedTest
	@ValueSource(strings = {"aircraft-manufacturers?active=true", "aircraft-manufacturers?sort=code,asc",
			"aircraft-manufacturers?size=101", "aircraft-manufacturers/T%20Cessna/models?sort=name,asc",
			"aircraft-manufacturers/T%20Cessna/models?active=yes",
			"aircraft-manufacturers/T%20Cessna/models?manufacturerName=T"})
	void anUnsupportedManufacturerOrModelQueryIsRefused(String path) throws Exception {
		assertRefused(get(viewerHeaders(), "/api/v1/" + path), 400, "INVALID_QUERY");
	}

	@Test
	void aViewerCannotWriteManufacturersOrModels() throws Exception {
		Map<String, String> viewer = viewerHeaders();
		String path = CESSNA_MODELS + "/172";

		for (HttpResponse<String> response : List.of(post(viewer, MANUFACTURERS, named("\"T No\"")),
				post(viewer, CESSNA_MODELS, model("\"M\"", "\"JET\"", "null")),
				put(viewer, path, replacement("\"JET\"", "null")), post(viewer, path + "/deactivate", ""),
				post(viewer, path + "/activate", ""))) {
			assertRefused(response, 403, "CAPABILITY_REQUIRED");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {MANUFACTURERS, MANUFACTURERS + "/T_NONE", CESSNA_MODELS, CESSNA_MODELS + "/172"})
	void readingManufacturersAndModelsNeedsTheCapabilityAndASession(String path) throws Exception {
		Map<String, String> none = SignInFixture.sessionHeaders(this.jdbc, this.sessions);

		assertRefused(get(none, path), 403, "CAPABILITY_REQUIRED");
		assertRefused(get(Map.of(), path), 401, "AUTHENTICATION_REQUIRED");
	}

	@ParameterizedTest
	@ValueSource(strings = {MANUFACTURERS + "/T%20Cessna", CESSNA_MODELS + "/172"})
	void manufacturersAndModelsCannotBeDeleted(String path) throws Exception {
		assertThat(send("DELETE", path, writerHeaders(), "").statusCode()).isEqualTo(405);
	}

	@Test
	void aManufacturerCannotBeReplaced() throws Exception {
		assertThat(put(writerHeaders(), MANUFACTURERS + "/T%20Cessna", named("\"T Other\"")).statusCode())
				.isEqualTo(405);
	}

	private List<String> modelNames(String query) throws Exception {
		HttpResponse<String> response = get(writerHeaders(), CESSNA_MODELS + query);
		assertMatches(response, 200);
		return JsonPath.read(response.body(), "$.data[*].modelName");
	}

	private static String named(String name) {
		return "{\"name\": " + name + "}";
	}

	private static String model(String name, String category, String icao) {
		return "{\"modelName\": " + name + ", \"aircraftCategoryCode\": " + category + ", \"icaoTypeCode\": " + icao
				+ "}";
	}

	private static String replacement(String category, String icao) {
		return "{\"aircraftCategoryCode\": " + category + ", \"icaoTypeCode\": " + icao + "}";
	}

	// The fixture signs in a worker without capabilities; the role is read on each
	// request. Each call adds a worker, so only that one gets the role.
	private Map<String, String> headersFor(String role) {
		Map<String, String> headers = SignInFixture.sessionHeaders(this.jdbc, this.sessions);
		this.jdbc.sql("""
				UPDATE workers SET role_name = :role
				WHERE worker_id = (SELECT max(worker_id) FROM workers)
				""").param("role", role).update();
		return headers;
	}

	private Map<String, String> writerHeaders() {
		return headersFor("ADMINISTRATOR");
	}

	private Map<String, String> viewerHeaders() {
		return headersFor("VIEWER");
	}

	private static String body(String code, String name, String description) {
		return "{\"code\": " + code + ", \"name\": " + name + ", \"description\": " + description + "}";
	}

	private static String notFound(String collection) {
		return collection.equals(CATEGORIES) ? "AIRCRAFT_CATEGORY_NOT_FOUND" : "OPERATION_TYPE_NOT_FOUND";
	}

	private HttpResponse<String> get(Map<String, String> headers, String path) throws Exception {
		return send("GET", path, headers, "");
	}

	private HttpResponse<String> post(Map<String, String> headers, String path, String body) throws Exception {
		return send("POST", path, headers, body);
	}

	private HttpResponse<String> put(Map<String, String> headers, String path, String body) throws Exception {
		return send("PUT", path, headers, body);
	}

	private HttpResponse<String> send(String method, String path, Map<String, String> headers, String body)
			throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + path)).method(method,
				HttpRequest.BodyPublishers.ofString(body));
		if (!body.isEmpty() || method.equals("PUT")) {
			request.header("Content-Type", "application/json");
		}
		headers.forEach(request::header);
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

	private static Map<String, Object> data(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.data");
	}

	private static List<String> codes(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.data[*].code");
	}

	private static void assertRefused(HttpResponse<String> response, int status, String code) {
		if (code.equals("RESOURCE_NOT_FOUND")) {
			// No route, so the contract has no operation to hold the answer to.
			assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		} else {
			assertMatches(response, status);
		}
		assertThat(JsonPath.<String>read(response.body(), "$.error.code")).isEqualTo(code);
	}

	private static void assertMatches(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		var actual = SimpleResponse.Builder.status(status)
				.withContentType(response.headers().firstValue("Content-Type").orElse(null)).withBody(response.body());
		assertThat(VALIDATOR.validateResponse(response.uri().getRawPath(),
				Request.Method.valueOf(response.request().method()), actual.build()).getMessages()).as(response.body())
				.isEmpty();
	}
}

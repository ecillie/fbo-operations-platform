package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.persistence.PersistenceFailure;
import com.ecillie.fbomanager.services.ServiceModels.ServiceType;
import com.ecillie.fbomanager.services.internal.ServiceTypeRepository;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class ServiceTypeRepositoryIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_migration_test")
			.withPassword("migration-test-password");

	@Autowired
	private ServiceTypeRepository types;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@DynamicPropertySource
	static void databaseProperties(DynamicPropertyRegistry registry) {
		registry.add("fbo.database.url", POSTGRES::getJdbcUrl);
		registry.add("fbo.database.username", POSTGRES::getUsername);
		registry.add("fbo.database.password", POSTGRES::getPassword);
		registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
		registry.add("spring.datasource.username", POSTGRES::getUsername);
		registry.add("spring.datasource.password", POSTGRES::getPassword);
		registry.add("spring.flyway.url", POSTGRES::getJdbcUrl);
		registry.add("spring.flyway.user", POSTGRES::getUsername);
		registry.add("spring.flyway.password", POSTGRES::getPassword);
		registry.add("spring.flyway.placeholders.applicationRole", POSTGRES::getUsername);
	}

	@BeforeEach
	void removeTypes() {
		this.jdbc.sql("TRUNCATE service_types, aircraft_manufacturers CASCADE").update();
	}

	@Test
	void pagesTypesByCodeOrByName() {
		insertThreeTypes();

		RepositoryPage<ServiceType> first = this.types.findTypes(null, page(0, 2, "code", Direction.ASC));
		assertThat(first.items()).extracting(ServiceType::code).containsExactly("ALPHA", "BRAVO");
		assertThat(first.total()).isEqualTo(3);
		assertThat(this.types.findTypes(null, page(2, 2, "code", Direction.ASC)).items()).extracting(ServiceType::code)
				.containsExactly("CHARLIE");
		assertThat(this.types.findTypes(null, page(0, 10, "name", Direction.ASC)).items()).extracting(ServiceType::code)
				.containsExactly("CHARLIE", "ALPHA", "BRAVO");
		assertThat(this.types.findTypes(null, page(0, 10, "name", Direction.DESC)).items())
				.extracting(ServiceType::code).containsExactly("BRAVO", "ALPHA", "CHARLIE");
	}

	@Test
	void filtersTypesByTheActiveFlag() {
		insertThreeTypes();

		RepositoryPage<ServiceType> active = this.types.findTypes(true, page(0, 10, "code", Direction.ASC));
		assertThat(active.items()).extracting(ServiceType::code).containsExactly("ALPHA", "CHARLIE");
		assertThat(active.total()).isEqualTo(2);
		RepositoryPage<ServiceType> inactive = this.types.findTypes(false, page(0, 10, "code", Direction.ASC));
		assertThat(inactive.items()).extracting(ServiceType::code).containsExactly("BRAVO");
		assertThat(inactive.total()).isEqualTo(1);
	}

	@Test
	void insertingATakenCodeConflictsAndKeepsTheStoredType() {
		ServiceType stored = this.types.insertType(type("TOW", "Tow", false, null, true));

		assertThatThrownBy(() -> this.types.insertType(type("TOW", "Other tow", true, "US_GALLON", false)))
				.isInstanceOfSatisfying(PersistenceFailure.class,
						failure -> assertThat(failure.kind()).isEqualTo(PersistenceFailure.Kind.UNIQUE_CONFLICT));

		assertThat(this.types.findType("tow")).contains(stored);
	}

	@Test
	void updatingATypeReplacesItsNameFuelFlagUnitAndActiveFlag() {
		this.types.insertType(type("TOW", "Tow", false, null, true));

		ServiceType updated = this.types.updateType(type("TOW", "Fuel tow", true, "US_GALLON", false));

		assertThat(updated)
				.extracting(ServiceType::name, ServiceType::fuelService, ServiceType::defaultUnit, ServiceType::active)
				.containsExactly("Fuel tow", true, "US_GALLON", false);
		assertThat(this.types.findType("TOW")).contains(updated);
	}

	@Test
	void tellsWhetherAServiceRequestUsesAType() {
		this.types.insertType(type("TOW", "Tow", false, null, true));
		this.types.insertType(type("GPU", "Ground power", false, null, true));
		insertRequest("TOW");

		assertThat(this.types.isTypeUsed("tow")).isTrue();
		assertThat(this.types.isTypeUsed("GPU")).isFalse();
	}

	@Test
	void locksATypeOnlyInsideTheCallersTransaction() {
		ServiceType stored = this.types.insertType(type("TOW", "Tow", false, null, true));

		assertThatThrownBy(() -> this.types.lockType("TOW")).isInstanceOf(IllegalTransactionStateException.class);
		new TransactionTemplate(this.transactionManager)
				.executeWithoutResult(status -> assertThat(this.types.lockType("tow")).contains(stored));
	}

	private void insertThreeTypes() {
		this.types.insertType(type("CHARLIE", "Apron", false, null, true));
		this.types.insertType(type("ALPHA", "Baggage", false, null, true));
		this.types.insertType(type("BRAVO", "Cleaning", false, null, false));
	}

	private void insertRequest(String typeCode) {
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Type Manufacturer')").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Type Manufacturer', 'Type Model', 'JET')
				""").update();
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES ('N900TX', 'Type Manufacturer', 'Type Model', 'GENERAL_AVIATION', 'JET_A')
				""").update();
		long visit = this.jdbc.sql("INSERT INTO aircraft_visits (tail_number) VALUES ('N900TX') RETURNING visit_id")
				.query(Long.class).single();
		this.jdbc.sql("INSERT INTO service_requests (aircraft_visit_id, service_type_code) VALUES (:visit, :type)")
				.param("visit", visit).param("type", typeCode).update();
	}

	private static ServiceType type(String code, String name, boolean fuel, String unit, boolean active) {
		return new ServiceType(code, name, fuel, unit, active, null);
	}

	private static RepositoryPageRequest page(int offset, int limit, String sort, Direction direction) {
		return new RepositoryPageRequest(offset, limit, sort, direction);
	}

}

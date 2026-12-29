package com.ecillie.fbomanager.administration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerSummary;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class CustomerOperationsIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_customer_test")
			.withPassword("customer-test-password");

	@Autowired
	private AdministrationService administration;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private TransactionTemplate transactions;

	// Audit events cannot be deleted, so each test finds its own by subject.
	private final String subject = "subject-" + UUID.randomUUID();

	private final ActorContext writer = new ActorContext(this.subject,
			Set.of(Capability.ADMINISTRATION_READ, Capability.ADMINISTRATION_WRITE));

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

	@Test
	void eachChangeIsStoredAndAuditedWithoutContactValues() {
		String name = unique();
		Customer created = this.administration.createCustomer(
				new Customer(null, name, "555-0100", "owner@example.com", "Gate code 1", true, null), this.writer);
		long id = created.customerId();
		assertThat(this.administration.deactivateCustomer(id, this.writer).active()).isFalse();
		// The update asks for an active customer; the stored flag wins.
		Customer updated = this.administration
				.updateCustomer(new Customer(id, name + " Renamed", "555-0199", null, null, true, null), this.writer);
		assertThat(updated.active()).isFalse();
		assertThat(this.administration.activateCustomer(id, this.writer).active()).isTrue();

		assertThat(this.administration.customer(id, this.writer))
				.extracting(Customer::name, Customer::phone, Customer::email, Customer::notes, Customer::active)
				.containsExactly(name + " Renamed", "555-0199", null, null, true);
		assertThat(events()).extracting(event -> event.get("action"), event -> event.get("outcome"),
				event -> event.get("target_type"), event -> event.get("target_id"), event -> event.get("changed"),
				event -> event.get("before_text"), event -> event.get("after_text"))
				.containsExactly(
						event("CUSTOMER_CREATE", id, "name,phone,email,notes,active", null,
								"{\"name\": \"" + name + "\", \"active\": \"true\"}"),
						event("CUSTOMER_DEACTIVATE", id, "active", "{\"active\": \"true\"}", "{\"active\": \"false\"}"),
						event("CUSTOMER_UPDATE", id, "name,phone,email,notes", "{\"name\": \"" + name + "\"}",
								"{\"name\": \"" + name + " Renamed\"}"),
						event("CUSTOMER_ACTIVATE", id, "active", "{\"active\": \"false\"}", "{\"active\": \"true\"}"));
	}

	@Test
	void creatingWithAnExistingIdAddsACustomerInsteadOfOverwriting() {
		Customer first = this.administration.createCustomer(named(null, unique()), this.writer);

		Customer second = this.administration.createCustomer(named(first.customerId(), unique()), this.writer);

		assertThat(second.customerId()).isNotEqualTo(first.customerId());
		assertThat(this.administration.customer(first.customerId(), this.writer).name()).isEqualTo(first.name());
	}

	@ParameterizedTest
	@MethodSource("changes")
	void aChangeToAMissingCustomerIsNotFoundAndWritesNothing(BiConsumer<AdministrationService, ActorContext> change) {
		long before = customerCount();

		assertThatThrownBy(() -> change.accept(this.administration, this.writer)).isInstanceOfSatisfying(
				DomainNotFoundException.class, failure -> assertThat(failure.code()).isEqualTo("CUSTOMER_NOT_FOUND"));

		assertThat(customerCount()).isEqualTo(before);
		assertThat(events()).isEmpty();
	}

	@Test
	void aDuplicateNameIsAConflictThatChangesNothing() {
		String taken = unique();
		this.administration.createCustomer(named(null, taken), this.writer);
		Customer other = this.administration.createCustomer(named(null, unique()), this.writer);
		long before = customerCount();

		assertConflict(() -> this.administration.createCustomer(named(null, taken), this.writer));
		assertConflict(() -> this.administration.updateCustomer(named(other.customerId(), taken), this.writer));

		assertThat(customerCount()).isEqualTo(before);
		assertThat(this.administration.customer(other.customerId(), this.writer).name()).isEqualTo(other.name());
		assertThat(events()).hasSize(2);
	}

	@Test
	void summariesTellActiveInactiveAndUnknownCustomersApart() {
		Customer active = this.administration.createCustomer(
				new Customer(null, unique(), "555-0100", "owner@example.com", "Gate code 1", true, null), this.writer);
		Customer inactive = this.administration.createCustomer(named(null, unique()), this.writer);
		this.administration.deactivateCustomer(inactive.customerId(), this.writer);
		ActorContext aircraftReader = aircraftReader();

		assertThat(this.administration.customerSummaries(
				List.of(active.customerId(), inactive.customerId(), active.customerId(), Long.MAX_VALUE),
				aircraftReader))
				.containsExactlyInAnyOrderEntriesOf(Map.of(active.customerId(),
						new CustomerSummary(active.customerId(), active.name(), true), inactive.customerId(),
						new CustomerSummary(inactive.customerId(), inactive.name(), false)));
		assertThat(this.administration.customerSummaries(List.of(), aircraftReader)).isEmpty();
	}

	@Test
	void summariesAreReadInsideTheCallersWriteTransaction() {
		this.transactions.executeWithoutResult(status -> {
			long id = this.administration.createCustomer(named(null, unique()), this.writer).customerId();

			// Not yet committed, so only this transaction can see the customer.
			assertThat(this.administration.customerSummaries(Set.of(id), aircraftReader())).containsOnlyKeys(id);
			status.setRollbackOnly();
		});
	}

	@Test
	void aRefusedWriteIsRecordedAsDeniedAndChangesNothing() {
		Customer stored = this.administration.createCustomer(named(null, unique()), this.writer);
		String outsider = "outsider-" + this.subject;
		ActorContext reader = new ActorContext(outsider, Set.of(Capability.ADMINISTRATION_READ));

		assertThatThrownBy(() -> this.administration.deactivateCustomer(stored.customerId(), reader))
				.isInstanceOf(DomainAuthorizationException.class);

		assertThat(this.administration.customer(stored.customerId(), this.writer).active()).isTrue();
		assertThat(this.jdbc.sql("SELECT action || ' ' || outcome FROM audit_events WHERE actor_subject = :subject")
				.param("subject", outsider).query(String.class).list()).containsExactly("CUSTOMER_DEACTIVATE denied");
	}

	private ActorContext aircraftReader() {
		return new ActorContext(this.subject, Set.of(Capability.AIRCRAFT_READ));
	}

	private static Stream<Arguments> changes() {
		return Stream.of(
				change("updateCustomer",
						(service, actor) -> service.updateCustomer(named(Long.MAX_VALUE, unique()), actor)),
				change("deactivateCustomer", (service, actor) -> service.deactivateCustomer(Long.MAX_VALUE, actor)),
				change("activateCustomer", (service, actor) -> service.activateCustomer(Long.MAX_VALUE, actor)));
	}

	private static Arguments change(String name, BiConsumer<AdministrationService, ActorContext> call) {
		return Arguments.of(Named.of(name, call));
	}

	private static Tuple event(String action, long id, String changed, String before, String after) {
		return tuple(action, "success", "CUSTOMER", Long.toString(id), changed, before, after);
	}

	private static void assertConflict(ThrowingCallable write) {
		assertThatThrownBy(write).isInstanceOfSatisfying(DomainConflictException.class,
				failure -> assertThat(failure.code()).isEqualTo("ADMINISTRATION_CONFLICT"));
	}

	private static Customer named(Long customerId, String name) {
		return new Customer(customerId, name, null, null, null, true, null);
	}

	private static String unique() {
		return "Customer " + UUID.randomUUID();
	}

	private long customerCount() {
		return this.jdbc.sql("SELECT count(*) FROM customers").query(Long.class).single();
	}

	private List<Map<String, Object>> events() {
		return this.jdbc.sql("""
				SELECT action, outcome, target_type, target_id,
				    array_to_string(changed_fields, ',') AS changed, before_values::text AS before_text,
				    after_values::text AS after_text
				FROM audit_events WHERE actor_subject = :subject ORDER BY occurred_at
				""").param("subject", this.subject).query().listOfRows();
	}
}

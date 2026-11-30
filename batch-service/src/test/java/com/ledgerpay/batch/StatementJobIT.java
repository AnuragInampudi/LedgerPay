package com.ledgerpay.batch;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jms.core.JmsTemplate;

import com.ledgerpay.batch.support.IntegrationTestSupport;
import com.ledgerpay.events.Destinations;
import com.ledgerpay.events.JmsHeaders;
import com.ledgerpay.events.StatementGenerated;

import jakarta.jms.Message;
import jakarta.jms.TextMessage;
import tools.jackson.databind.json.JsonMapper;

/**
 * monthlyStatementJob against real Oracle and ActiveMQ: three accounts with known entries must
 * produce three correct statements (row, file, event), and a second run must change nothing.
 */
@SpringBootTest
class StatementJobIT extends IntegrationTestSupport {

    private static final Path STATEMENTS = Path.of("target", "batch-output", "statements", "2026-10");

    @Autowired
    @Qualifier("monthlyStatementJob")
    private Job statementJob;
    @Autowired
    private JmsTemplate jmsTemplate;
    @Autowired
    private JsonMapper jsonMapper;

    private final String aliceUser = UUID.randomUUID().toString();
    private long alice;
    private long bob;
    private long carol;

    /**
     * <pre>
     *   Sep 20   deposit 500 to alice                     (before the month)
     *   Oct 03   deposit 1000 to alice        alice 1500
     *   Oct 10   alice pays bob 200           alice 1300, bob 200
     *   Oct 20   bob pays alice 50            alice 1350, bob 150
     *   Nov 02   deposit 99 to alice                      (after the month)
     *   carol has no movements; dave opens his account in November
     * </pre>
     */
    @BeforeEach
    void knownEntries() {
        drainStatementQueue();
        Instant september = Instant.parse("2026-09-01T08:00:00Z");
        long system = ledger.systemAccount(september);
        alice = ledger.customerAccount(aliceUser, september);
        bob = ledger.customerAccount(UUID.randomUUID().toString(), september);
        carol = ledger.customerAccount(UUID.randomUUID().toString(), september);
        ledger.customerAccount(UUID.randomUUID().toString(), Instant.parse("2026-11-05T08:00:00Z")); // dave

        ledger.transfer(system, alice, "500.00", Instant.parse("2026-09-20T10:00:00Z"));
        ledger.transfer(system, alice, "1000.00", Instant.parse("2026-10-03T10:00:00Z"));
        ledger.transfer(alice, bob, "200.00", Instant.parse("2026-10-10T10:00:00Z"));
        ledger.transfer(bob, alice, "50.00", Instant.parse("2026-10-20T10:00:00Z"));
        ledger.transfer(system, alice, "99.00", Instant.parse("2026-11-02T10:00:00Z"));
    }

    private void drainStatementQueue() {
        jmsTemplate.setReceiveTimeout(300);
        while (jmsTemplate.receive(Destinations.STATEMENT_EVENTS) != null) {
            // throw away what an earlier test left behind
        }
    }

    private Map<String, Object> statementOf(long accountId) {
        return jdbc.queryForMap("SELECT * FROM STATEMENTS WHERE ACCOUNT_ID = ? AND PERIOD = '2026-10'", accountId);
    }

    private static void assertNumbers(Map<String, Object> row, String opening, String closing, String debits,
                                      String credits, int entries) {
        assertThat((BigDecimal) row.get("OPENING_BALANCE")).as("opening").isEqualByComparingTo(opening);
        assertThat((BigDecimal) row.get("CLOSING_BALANCE")).as("closing").isEqualByComparingTo(closing);
        assertThat((BigDecimal) row.get("TOTAL_DEBITS")).as("debits").isEqualByComparingTo(debits);
        assertThat((BigDecimal) row.get("TOTAL_CREDITS")).as("credits").isEqualByComparingTo(credits);
        assertThat(((BigDecimal) row.get("ENTRY_COUNT")).intValue()).as("entries").isEqualTo(entries);
    }

    private List<Message> receiveStatementEvents() {
        jmsTemplate.setReceiveTimeout(2000);
        List<Message> messages = new ArrayList<>();
        Message message;
        while ((message = jmsTemplate.receive(Destinations.STATEMENT_EVENTS)) != null) {
            messages.add(message);
        }
        return messages;
    }

    @Test
    @DisplayName("3 accounts with known entries -> 3 statements with the right opening, closing and totals")
    void statementsAreCorrect() throws Exception {
        JobExecution execution = runToEnd(statementJob, Map.of("period", "2026-10"));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM STATEMENTS", Integer.class))
                .as("alice, bob, carol - not the system account, not dave").isEqualTo(3);
        assertNumbers(statementOf(alice), "500.00", "1350.00", "200.00", "1050.00", 3);
        assertNumbers(statementOf(bob), "0.00", "150.00", "50.00", "200.00", 2);
        assertNumbers(statementOf(carol), "0.00", "0.00", "0.00", "0.00", 0);
        assertThat(statementOf(alice).get("OWNER_USER_ID")).isEqualTo(aliceUser);

        // one CSV file per account, named after the public ID
        Path aliceFile = STATEMENTS.resolve(ledger.publicIdOf(alice) + ".csv");
        assertThat(statementOf(alice).get("FILE_PATH")).isEqualTo(aliceFile.toString());
        assertThat(Files.readAllLines(aliceFile))
                .contains("openingBalance,500", "closingBalance,1350")
                .filteredOn(line -> line.startsWith("2026-10-")).hasSize(3);
    }

    @Test
    @DisplayName("the work is split into partitions, each with its own step execution")
    void theStepIsPartitioned() throws Exception {
        JobExecution execution = runToEnd(statementJob, Map.of("period", "2026-10"));

        List<String> steps = execution.getStepExecutions().stream().map(StepExecution::getStepName).toList();
        assertThat(steps).contains("statementPartitions", "publishStatements");
        List<StepExecution> workers = execution.getStepExecutions().stream()
                .filter(step -> step.getStepName().startsWith("statementWorker:partition")).toList();
        assertThat(workers).hasSizeGreaterThan(1);
        assertThat(workers).allSatisfy(worker -> assertThat(worker.getStatus()).isEqualTo(BatchStatus.COMPLETED));
        // together the partitions read every customer account that existed in October exactly once
        assertThat(workers.stream().mapToLong(StepExecution::getReadCount).sum()).isEqualTo(3);
    }

    @Test
    @DisplayName("each statement is announced once on statement.events and marked PUBLISHED")
    void eventsArePublished() throws Exception {
        runToEnd(statementJob, Map.of("period", "2026-10"));

        List<Message> messages = receiveStatementEvents();
        assertThat(messages).hasSize(3);
        StatementGenerated forAlice = null;
        for (Message message : messages) {
            assertThat(message.getStringProperty(JmsHeaders.EVENT_TYPE)).isEqualTo("StatementGenerated");
            assertThat(message.getStringProperty(JmsHeaders.EVENT_ID)).isNotBlank();
            StatementGenerated event = jsonMapper.readValue(((TextMessage) message).getText(), StatementGenerated.class);
            if (event.ownerUserId().toString().equals(aliceUser)) {
                forAlice = event;
            }
        }
        assertThat(forAlice).isNotNull();
        assertThat(forAlice.period()).isEqualTo("2026-10");
        assertThat(forAlice.closingBalance()).isEqualTo("1350.00");
        assertThat(forAlice.currency()).isEqualTo("USD");
        assertThat(forAlice.accountMasked()).startsWith("********").doesNotContain("10000000");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM STATEMENTS WHERE STATUS = 'PUBLISHED'", Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM OUTBOX_EVENTS WHERE STATUS = 'PUBLISHED'", Integer.class)).isEqualTo(3);
    }

    @Test
    @DisplayName("running the same month again is idempotent: same 3 rows, no second event")
    void rerunOfTheSamePeriod_changesNothing() throws Exception {
        runToEnd(statementJob, Map.of("period", "2026-10"));
        assertThat(receiveStatementEvents()).hasSize(3);
        Object firstId = statementOf(alice).get("ID");

        JobExecution second = runToEnd(statementJob, Map.of("period", "2026-10"));

        assertThat(second.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM STATEMENTS", Integer.class)).isEqualTo(3);
        assertThat(statementOf(alice).get("ID")).isEqualTo(firstId);
        assertNumbers(statementOf(alice), "500.00", "1350.00", "200.00", "1050.00", 3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM OUTBOX_EVENTS", Integer.class)).isEqualTo(3);
        assertThat(receiveStatementEvents()).isEmpty();
    }

    @Test
    void aMonthWithoutAnyAccounts_completesWithNothingToDo() throws Exception {
        JobExecution execution = runToEnd(statementJob, Map.of("period", "2020-01"));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM STATEMENTS", Integer.class)).isZero();
    }
}
